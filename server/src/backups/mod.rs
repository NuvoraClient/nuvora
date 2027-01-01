mod envelope;
mod export;
mod family;
pub(crate) mod personal;
mod restore;
mod stage;
mod validate;

use crate::{
    Shared,
    accounts::audit,
    api::*,
    auth::{access, admin},
};
use axum::{
    Json,
    extract::{FromRequest, Path as Param, Request, State},
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use chrono::{DateTime, Utc};
use futures_util::TryStreamExt;
use regex::Regex;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    fs::{self, File},
    path::{Path, PathBuf},
    sync::{Arc, LazyLock},
    time::Duration,
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    sync::{Mutex, OwnedSemaphorePermit, Semaphore},
};
use uuid::Uuid;

const INLINE_LIMIT: usize = 128 * 1024 * 1024;
const TOO_LARGE: Error = Error(413, "Backup exceeds the configured archive limit");
const CHUNK: u64 = 8 << 20;
fn space(folder: &Path, required: u64) -> ApiResult<()> {
    let stats = rustix::fs::statvfs(folder).map_err(|_| INTERNAL)?;
    if stats.f_bavail.saturating_mul(stats.f_frsize) < required.saturating_add(64 << 20) {
        return Err(Error(507, "Free space on the backup volume and retry"));
    }
    Ok(())
}
const UNKNOWN: Error = Error(404, "Unknown backup");
const BAD: Error = Error(400, "Invalid backup");
const AGAIN: Error = Error(409, "Preview the backup again");
const BUSY: Error = Error(409, "Automatic backup in progress");
const PARTS: [&str; 4] = ["settings", "lists", "providers", "activity"];
// Old schedules and callers used Library for connection configuration too.
fn normalize(v: &mut Value) {
    if let Some(parts) = v["sections"].as_array_mut()
        && parts.iter().any(|s| s == "library")
    {
        parts.retain(|s| s != "library");
        if !parts.iter().any(|s| s == "providers") {
            parts.push(json!("providers"));
        }
    }
}
static NAME: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^(auto|manual|recovery)-[0-9]{13}-[0-9a-f-]{36}\.nuvora$").unwrap()
});
impl From<std::io::Error> for Error {
    fn from(_: std::io::Error) -> Self {
        INTERNAL
    }
}
fn text(v: &Value) -> &str {
    v.as_str().unwrap_or_default()
}
fn array(v: &Value) -> &[Value] {
    v.as_array().map_or(&[], Vec::as_slice)
}
fn has(v: &Value, part: &str) -> bool {
    array(&v["sections"]).iter().any(|k| k == part)
}
fn now() -> i64 {
    Utc::now().timestamp_millis()
}
fn keys(v: &Value, fields: &str) -> bool {
    v.as_object()
        .is_some_and(|o| o.keys().all(|k| fields.split_whitespace().any(|s| s == k)))
}
fn sections(v: &Value) -> bool {
    let parts = array(&v["sections"]);
    (1..=5).contains(&parts.len()) && parts.iter().all(|k| PARTS.contains(&text(k)))
}
fn password(v: &Value) -> bool {
    (12..=256).contains(&text(&v["password"]).encode_utf16().count())
}
fn config(v: &Value) -> bool {
    sections(v) && v["secrets"].is_boolean() && password(v)
}
struct Upload {
    file: tempfile::TempPath,
    access: String,
    expires: i64,
    _permit: OwnedSemaphorePermit,
}
impl Upload {
    fn available(&self, session: &str, time: i64) -> bool {
        self.access == session && self.expires > time
    }
}
pub struct Storage {
    limit: u64,
    folder: PathBuf,
    uploads: Mutex<HashMap<String, Upload>>,
    slots: Arc<Semaphore>,
    running: Mutex<()>,
    jobs: Arc<Semaphore>,
}
impl Storage {
    pub fn new(folder: PathBuf) -> anyhow::Result<Self> {
        let mut dir = fs::DirBuilder::new();
        #[cfg(unix)]
        std::os::unix::fs::DirBuilderExt::mode(&mut dir, 0o700);
        if !folder.exists() {
            dir.create(&folder)?;
        }
        anyhow::ensure!(
            folder.symlink_metadata()?.is_dir(),
            "Invalid backup directory"
        );
        let stale = Regex::new(r"^(?:[0-9a-f-]{36}|\.tmp[A-Za-z0-9]+)\.(upload|partial)$")?;
        for file in fs::read_dir(&folder)? {
            let file = file?;
            if stale.is_match(&file.file_name().to_string_lossy()) && file.file_type()?.is_file() {
                fs::remove_file(file.path())?;
            }
        }
        let limit = std::env::var("NUVORA_BACKUP_LIMIT_MIB")
            .unwrap_or_else(|_| "8192".into())
            .parse::<u64>()?;
        anyhow::ensure!(
            (1..=65536).contains(&limit),
            "NUVORA_BACKUP_LIMIT_MIB must be 1–65536"
        );
        Ok(Self {
            limit: limit << 20,
            folder,
            uploads: Mutex::default(),
            slots: Arc::new(Semaphore::new(8)),
            running: Mutex::default(),
            jobs: Arc::new(Semaphore::new(1)),
        })
    }
    fn files(&self) -> ApiResult<Vec<String>> {
        let mut names = vec![];
        for entry in fs::read_dir(&self.folder)? {
            let entry = entry?;
            let name = entry.file_name().to_string_lossy().into_owned();
            if NAME.is_match(&name) && entry.file_type()?.is_file() {
                names.push(name);
            }
        }
        names.sort_by(|a, b| b.split('-').nth(1).cmp(&a.split('-').nth(1)));
        Ok(names)
    }
    fn open(&self, name: &str) -> ApiResult<File> {
        if !NAME.is_match(name) {
            return Err(UNKNOWN);
        }
        let mut opts = File::options();
        opts.read(true);
        #[cfg(unix)]
        std::os::unix::fs::OpenOptionsExt::custom_flags(
            &mut opts,
            rustix::fs::OFlags::NOFOLLOW.bits() as i32,
        );
        let f = opts.open(self.folder.join(name)).map_err(|_| UNKNOWN)?;
        if !f.metadata()?.is_file() {
            return Err(UNKNOWN);
        }
        Ok(f)
    }
    fn plan(&self) -> ApiResult<Value> {
        match fs::read(self.folder.join("schedule.json")) {
            Ok(bytes) => {
                let mut v: Value = serde_json::from_slice(&bytes).map_err(|_| INTERNAL)?;
                if v.is_object() {
                    normalize(&mut v);
                }
                Ok(v)
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Value::Null),
            Err(_) => Err(INTERNAL),
        }
    }
    fn save(&self, v: &Value) -> ApiResult<()> {
        let file = tempfile::Builder::new()
            .suffix(".partial")
            .tempfile_in(&self.folder)?;
        serde_json::to_writer(&file, v).map_err(|_| INTERNAL)?;
        file.as_file().sync_all()?;
        file.persist(self.folder.join("schedule.json"))
            .map_err(|_| INTERNAL)?;
        Ok(())
    }
}
pub fn register(r: &mut Routes) {
    r.add("/api/backups", "get", get(list));
    r.add("/api/backups", "post", post(create));
    r.add("/api/backups/schedule", "put", put(change));
    r.add("/api/backups/{name}", "delete", delete(remove));
    r.add("/api/backups/{name}", "get", get(download));
    r.add("/api/backups/uploads", "post", post(upload));
    r.add("/api/backups/uploads/{id}", "delete", delete(discard));
    r.add(
        "/api/backups/preview",
        "post",
        post(inspect).layer(axum::extract::DefaultBodyLimit::max(
            INLINE_LIMIT + 1024 * 1024,
        )),
    );
    r.add(
        "/api/backups/restore",
        "post",
        post(inspect).layer(axum::extract::DefaultBodyLimit::max(
            INLINE_LIMIT + 1024 * 1024,
        )),
    );
}
async fn list(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let mut p = app.backups.plan()?;
    if crate::connections::unsupported(&p, crate::connections::schedule_version(&h)) {
        p = Value::Null;
    }
    if let Some(o) = p.as_object_mut() {
        o.retain(|k, _| {
            matches!(
                k.as_str(),
                "days" | "last" | "schedule" | "keep" | "failed" | "sections" | "secrets"
            )
        });
    }
    let progress=sqlx::query_scalar::<_,Value>("SELECT json_build_object('unmatched',(SELECT count(*) FROM recovery_pending),'queued',count(*) FILTER(WHERE state IN ('queued','running','retry')),'failed',count(*) FILTER(WHERE state='failed')) FROM catalog_jobs WHERE connection IS NOT NULL AND NOT requested").fetch_one(&app.db).await?;
    Ok(
        Json(json!({"progress":progress,"files":app.backups.files()?,"schedule":p,"archiveLimit":app.backups.limit}))
            .into_response(),
    )
}
async fn create(State(app): State<Shared>, h: HeaderMap, Body(mut v): Body<Value>) -> ApiResult {
    normalize(&mut v);
    let actor = admin(&app, &h).await?;
    if !config(&v)
        || !keys(&v, "password sections secrets username")
        || v.get("username")
            .is_some_and(|s| !(1..=48).contains(&text(s).encode_utf16().count()))
    {
        return Err(Error(
            400,
            "Select backup contents and a passphrase of at least 12 characters",
        ));
    }
    let _job = app.backups.jobs.acquire().await.map_err(|_| INTERNAL)?;
    let key = envelope::fresh(text(&v["password"])).await?;
    let name = export::make(&app, "manual", &v, key, Some(actor)).await?;
    Ok(Json(json!({"name":name})).into_response())
}
async fn remove(State(app): State<Shared>, h: HeaderMap, Param(name): Param<String>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let _guard = app.backups.running.try_lock().map_err(|_| BUSY)?;
    app.backups.open(&name)?;
    fs::remove_file(app.backups.folder.join(name))?;
    audit(
        &mut *app.db.acquire().await?,
        actor,
        "backup_removed",
        actor,
        None,
    )
    .await?;
    Ok(Json(json!({"removed":true})).into_response())
}
async fn download(
    State(app): State<Shared>,
    h: HeaderMap,
    Param(name): Param<String>,
    uri: axum::http::Uri,
) -> ApiResult {
    admin(&app, &h).await?;
    let mut file = tokio::fs::File::from_std(app.backups.open(&name)?);
    let len = file.metadata().await?.len();
    if uri.query() == Some("download=1") {
        let stream = async_stream::try_stream! {
            let mut buf=vec![0;65536];
            loop {
                let n = file.read(&mut buf).await?;
                if n==0 { break; }
                yield axum::body::Bytes::copy_from_slice(&buf[..n]);
            }
        };
        return Ok((
            [
                ("content-type", "application/octet-stream".to_owned()),
                (
                    "content-disposition",
                    format!("attachment; filename=\"{name}\""),
                ),
                ("content-length", len.to_string()),
            ],
            body(stream),
        )
            .into_response());
    }
    if len > INLINE_LIMIT as u64 {
        return Err(Error(413, "Use the attachment download for this backup"));
    }
    let stream = async_stream::try_stream! {
        yield axum::body::Bytes::from_static(b"{\"file\":\"");
        let mut buf=vec![0;65536];
        loop{
            let n=file.read(&mut buf).await?;
            if n==0{break}
            let s=serde_json::to_string(&String::from_utf8_lossy(&buf[..n])).map_err(std::io::Error::other)?;
            yield axum::body::Bytes::copy_from_slice(&s.as_bytes()[1..s.len()-1]);
        }
        yield axum::body::Bytes::from_static(b"\"}");
    };
    fn body(
        s: impl futures_util::Stream<Item = std::io::Result<axum::body::Bytes>> + Send + 'static,
    ) -> axum::body::Body {
        axum::body::Body::from_stream(s)
    }
    Ok(([("content-type", "application/json")], body(stream)).into_response())
}
async fn automatic(app: &Shared, p: &mut Value) -> ApiResult<()> {
    let bytes = zeroize::Zeroizing::new(
        STANDARD
            .decode(app.vault.open(text(&p["wrapped"]))?)
            .map_err(|_| INTERNAL)?,
    );
    let key = envelope::Material::new(bytes.as_slice().try_into().map_err(|_| INTERNAL)?);
    let _job = app.backups.jobs.acquire().await.map_err(|_| INTERNAL)?;
    export::make(app, "auto", p, key, None).await?;
    p["last"] = json!(now());
    p["failed"] = json!(false);
    p.as_object_mut().ok_or(INTERNAL)?.remove("retryAfter");
    app.backups.save(p)?;
    let keep = p["keep"]
        .as_u64()
        .filter(|n| (1..=90).contains(n))
        .ok_or(INTERNAL)?;
    for name in app
        .backups
        .files()?
        .into_iter()
        .filter(|s| s.starts_with("auto-"))
        .skip(keep as usize)
    {
        fs::remove_file(app.backups.folder.join(name))?;
    }
    Ok(())
}
async fn due(app: &Shared) -> ApiResult<()> {
    let mut p = app.backups.plan()?;
    if p.is_null() || p["retryAfter"].as_i64().is_some_and(|t| t > now()) {
        return Ok(());
    }
    let last = p["last"].as_i64().ok_or(INTERNAL)?;
    if last > 0 {
        let next = if let Some(plan) = p.get("schedule") {
            if !(plan["cron"].is_string() || plan["rules"].is_array())
                || !nuvora_core::sync::schedule(plan)
            {
                return Err(INTERNAL);
            }
            crate::connections::after(
                Some(plan),
                DateTime::from_timestamp_millis(last).ok_or(INTERNAL)?,
            )?
            .ok_or(INTERNAL)?
            .timestamp_millis()
        } else {
            last.saturating_add(p["days"].as_i64().ok_or(INTERNAL)?.saturating_mul(86400000))
        };
        if next > now() {
            return Ok(());
        }
    }
    if automatic(app, &mut p).await.is_err() {
        tracing::error!(event = "backup_failed");
        p["failed"] = json!(true);
        p["retryAfter"] = json!(now() + 3600000);
        app.backups.save(&p)?;
    }
    Ok(())
}
pub async fn schedule(app: Shared) {
    loop {
        app.backups
            .uploads
            .lock()
            .await
            .retain(|_, v| v.expires > now());
        if let Ok(_guard) = app.backups.running.try_lock()
            && due(&app).await.is_err()
        {
            tracing::error!(event = "backup_failed");
        }
        tokio::time::sleep(Duration::from_secs(60)).await;
    }
}
async fn change(State(app): State<Shared>, h: HeaderMap, Body(mut v): Body<Value>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let _guard = app.backups.running.try_lock().map_err(|_| BUSY)?;
    if crate::connections::unsupported(
        &app.backups.plan()?,
        crate::connections::schedule_version(&h),
    ) {
        return Err(Error(
            409,
            "Update the Dashboard to edit this backup schedule",
        ));
    }
    if v == json!({"enabled":false}) {
        app.backups.save(&Value::Null)?;
    } else {
        normalize(&mut v);
        if !config(&v)
            || !keys(&v, "days keep schedule password sections secrets")
            || !matches!(v["days"].as_i64(), Some(1..=30))
            || !matches!(v["keep"].as_i64(), Some(1..=90))
            || v.get("schedule").is_some_and(|s| {
                !(s["cron"].is_string() || s["rules"].is_array())
                    || !nuvora_core::sync::schedule(s)
                    || crate::connections::due(Some(s)).is_err()
            })
        {
            return Err(Error(400, "Check backup schedule and password"));
        }
        let key = envelope::fresh(text(&v["password"])).await?;
        v.as_object_mut().unwrap().remove("password");
        v["wrapped"] = json!(app.vault.seal(&STANDARD.encode(&key[..]))?);
        v["last"] = json!(0);
        v["failed"] = json!(false);
        app.backups.save(&v)?;
        due(&app).await?;
    }
    audit(
        &mut *app.db.acquire().await?,
        actor,
        "backup_schedule",
        actor,
        None,
    )
    .await?;
    Ok(Json(json!({"saved":true})).into_response())
}

async fn upload(State(app): State<Shared>, req: Request) -> ApiResult {
    admin(&app, req.headers()).await?;
    if header(req.headers(), "content-type").and_then(|v| v.split(';').next()) != Some("text/plain")
    {
        return Err(Error(400, "Upload a .nuvora file"));
    }
    let permit = app
        .backups
        .slots
        .clone()
        .try_acquire_owned()
        .map_err(|_| Error(429, "Too many pending uploads"))?;
    let session = access(req.headers());
    let (file, path) = tempfile::Builder::new()
        .suffix(".upload")
        .tempfile_in(&app.backups.folder)?
        .into_parts();
    let mut file = tokio::fs::File::from_std(file);
    let expected = header(req.headers(), "content-length")
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(0);
    if expected > app.backups.limit {
        return Err(TOO_LARGE);
    }
    space(&app.backups.folder, expected)?;
    let mut bytes = 0u64;
    let mut stream = req.into_body().into_data_stream();
    while let Some(chunk) = stream.try_next().await.map_err(|_| BAD)? {
        let before = bytes;
        bytes = bytes.checked_add(chunk.len() as u64).ok_or(TOO_LARGE)?;
        if bytes > app.backups.limit {
            return Err(TOO_LARGE);
        }
        if before == 0 || before / CHUNK != bytes / CHUNK {
            space(&app.backups.folder, CHUNK + chunk.len() as u64)?;
        }
        file.write_all(&chunk).await?;
    }
    if bytes < 64 {
        return Err(BAD);
    }
    file.flush().await?;
    let id = Uuid::new_v4().to_string();
    app.backups.uploads.lock().await.insert(
        id.clone(),
        Upload {
            file: path,
            expires: now() + 900000,
            access: session,
            _permit: permit,
        },
    );
    Ok(Json(json!({"uploadId":id})).into_response())
}
async fn discard(State(app): State<Shared>, h: HeaderMap, Param(id): Param<String>) -> ApiResult {
    admin(&app, &h).await?;
    let mut uploads = app.backups.uploads.lock().await;
    if uploads.get(&id).is_some_and(|u| u.access == access(&h)) {
        uploads.remove(&id);
    }
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn source(
    app: &Shared,
    v: &mut Value,
    session: &str,
) -> ApiResult<(Box<dyn std::io::Read + Send>, u64)> {
    let unavailable = Error(404, "Backup unavailable. Select it again.");
    if ["name", "file", "uploadId"]
        .iter()
        .filter(|k| v.get(**k).is_some())
        .count()
        != 1
    {
        return Err(Error(400, "Select one backup"));
    }
    if let Value::String(file) = v["file"].take() {
        let len = file.len() as u64;
        return Ok((Box::new(std::io::Cursor::new(file)), len));
    }
    if let Some(name) = v["name"].as_str() {
        let file = app.backups.open(name).map_err(|_| unavailable)?;
        let len = file.metadata()?.len();
        return Ok((Box::new(file), len));
    }
    let uploads = app.backups.uploads.lock().await;
    let u = uploads
        .get(text(&v["uploadId"]))
        .filter(|u| u.available(session, now()))
        .ok_or(unavailable)?;
    let file = File::open(&u.file)?;
    let len = file.metadata()?.len();
    Ok((Box::new(file), len))
}
async fn inspect(State(app): State<Shared>, req: Request) -> ApiResult {
    let actor = admin(&app, req.headers()).await?;
    let session = access(req.headers());
    let apply = req.uri().path().ends_with("/restore");
    let job = app
        .backups
        .jobs
        .clone()
        .try_acquire_owned()
        .map_err(|_| Error(429, "Backup in progress"))?;
    let Body(mut v) = Body::<Value>::from_request(req, &app).await?;
    if apply {
        normalize(&mut v);
    }
    if !password(&v)
        || v.get("file")
            .is_some_and(|f| !(64..=INLINE_LIMIT).contains(&text(f).len()))
        || v.get("name")
            .is_some_and(|n| !n.is_string() || text(n).len() > 100)
        || v.get("uploadId")
            .is_some_and(|id| !nuvora_core::sync::uuid(text(id)))
        || if apply {
            !family::valid(&v)
        } else {
            !keys(&v, "password file name uploadId")
        }
    {
        return Err(if apply { AGAIN } else { BAD });
    }
    let (input, len) = source(&app, &mut v, &session).await?;
    if len > app.backups.limit {
        return Err(TOO_LARGE);
    }
    space(&app.backups.folder, len * 2)?;
    let folder = app.backups.folder.clone();
    let password = zeroize::Zeroizing::new(text(&v["password"]).to_owned());
    // A disconnected HTTP request must not release the permit while a
    // blocking validation pass is still consuming disk and memory.
    let (_job, parsed) =
        tokio::task::spawn_blocking(move || (job, envelope::read(input, &password, &folder, len)))
            .await
            .map_err(|_| INTERNAL)?;
    let mut archive = parsed.map_err(|_| {
        Error(
            400,
            "Check the passphrase, archive version and file integrity",
        )
    })?;
    normalize(&mut archive.data);
    let preview = family::review(&mut *app.db.acquire().await?, &session, &archive, false).await?;
    if !apply {
        return Ok(Json(preview).into_response());
    }
    let recovery = family::apply(&app, actor, &session, &v, archive, preview).await?;
    if let Some(id) = v["uploadId"].as_str() {
        app.backups.uploads.lock().await.remove(id);
    }
    Ok(Json(json!({"recovery":recovery})).into_response())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn insufficient_disk_space_is_reported_before_processing() {
        let dir = tempfile::tempdir().unwrap();
        assert_eq!(space(dir.path(), u64::MAX).unwrap_err().0, 507);
    }

    #[test]
    fn upload_expires_even_before_the_next_sweep() {
        let entry = Upload {
            file: tempfile::NamedTempFile::new().unwrap().into_temp_path(),
            access: "issuer".to_owned(),
            expires: 900000,
            _permit: Arc::new(Semaphore::new(1)).try_acquire_owned().unwrap(),
        };
        assert!(entry.available("issuer", 899999));
        assert!(!entry.available("other", 899999));
        assert!(!entry.available("issuer", 900000));
    }
    #[test]
    fn duplicate_keys_in_staged_records_are_rejected() {
        let temp = tempfile::tempdir().unwrap();
        let raw = r#"{"sections":["settings"],"kind":"server","secrets":false,"created":"","version":1,"accounts":[{"username":"family","locked_theme":null,"preferred_theme":null,"records":[{"name":"audio","data":"en","data":"es"}],"locks":[],"tables":{}}]}"#;
        assert!(stage::parse(raw.as_bytes(), temp.path(), String::new()).is_err());
        let valid = raw.replace(r#""data":"en","#, "");
        assert!(stage::parse(valid.as_bytes(), temp.path(), String::new()).is_ok());
    }
}
