use crate::{
    Shared,
    api::*,
    auth::{access, scoped},
    imports::timer,
    security::{digest, token},
};
use axum::{
    Json,
    extract::{MatchedPath, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::post,
};
use futures_util::StreamExt;
use nuvora_iptv::Playlist;
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use tokio::sync::mpsc;

pub fn register(r: &mut Routes) {
    r.add("/api/playlist", "post", post(quick));
    r.add("/api/playlist-uploads", "post", post(stage));
    r.add("/api/portal-uploads", "post", post(stage));
}
pub const RESTRICTED: Error = Error(403, "Playlist imports are restricted");
pub const BULK_ROWS: usize = 5_000;
const ANALYZE_MEDIA: &str = include_str!("sql/analyze-media.sql");

pub async fn analyze_catalog(db: &mut sqlx::PgConnection) -> ApiResult<()> {
    sqlx::query(ANALYZE_MEDIA).execute(&mut *db).await?;
    sqlx::query("ANALYZE playlist_items,playlist_shows")
        .execute(db)
        .await?;
    Ok(())
}
pub async fn owner(app: &Shared, h: &HeaderMap) -> ApiResult<i32> {
    let (owner, user) = scoped(app, h).await?;
    if user["canImport"] != true {
        return Err(RESTRICTED);
    }
    Ok(owner)
}
pub async fn lock(conn: &mut sqlx::PgConnection, owner: i32, h: &HeaderMap) -> ApiResult<()> {
    // Serialize publishers while allowing independent foreign-key checks.
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR NO KEY UPDATE")
        .bind(owner)
        .fetch_optional(&mut *conn)
        .await?
        .ok_or(RESTRICTED)?;
    // Recheck grants after waiting on another writer or a long upload.
    sqlx::query("SELECT 1 FROM sessions s JOIN profile_access x ON x.account=s.account AND x.profile=s.profile
        JOIN accounts a ON a.id=s.account WHERE s.digest=$1 AND s.profile=$2 AND x.sources AND NOT a.disabled AND s.expires>now()")
        .bind(access(h)).bind(owner).fetch_optional(conn).await?.ok_or(RESTRICTED)?;
    Ok(())
}
async fn quick(State(app): State<Shared>, h: HeaderMap, body: axum::body::Body) -> ApiResult {
    let (owner, user) = scoped(&app, &h).await?;
    if user["canImport"] != true {
        return Err(Error(
            403,
            "Playlist imports are managed by your administrator",
        ));
    }
    Ok(Json(
        Batch::new(&app, &h, owner, None, 15)
            .ingest(body, false)
            .await?,
    )
    .into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Parts {
    parts: Option<u8>,
}
async fn stage(
    State(app): State<Shared>,
    path: MatchedPath,
    h: HeaderMap,
    Query(q): Query<Parts>,
    body: axum::body::Body,
) -> ApiResult {
    let owner = owner(&app, &h).await?;
    let parts = q.parts.unwrap_or(15);
    if !(1..=15).contains(&parts) {
        return Err(INVALID);
    }
    let upload = token();
    sqlx::query("DELETE FROM playlist_uploads WHERE expires<=now()")
        .execute(&app.db)
        .await?;
    sqlx::query("INSERT INTO playlist_uploads(token,owner) VALUES($1,$2)")
        .bind(&upload)
        .bind(owner)
        .execute(&app.db)
        .await?;
    let result = Batch::new(&app, &h, owner, Some(&upload), parts)
        .ingest(body, path.as_str() == "/api/portal-uploads")
        .await;
    match result {
        Ok(mut stats) => {
            stats["upload"] = json!(upload);
            Ok(Json(stats).into_response())
        }
        Err(e) => {
            sqlx::query("DELETE FROM playlist_uploads WHERE token=$1")
                .bind(upload)
                .execute(&app.db)
                .await?;
            Err(e)
        }
    }
}
fn invalid_playlist(message: &'static str) -> Error {
    Error(422, message)
}
pub fn require_text(h: &HeaderMap) -> ApiResult<()> {
    if header(h, "content-type").and_then(|s| s.split(';').next()) != Some("text/plain") {
        return Err(Error(415, "Use text/plain"));
    }
    Ok(())
}
pub(crate) fn address(row: &Value) -> ApiResult<String> {
    let url = row["url"].as_str().ok_or(INTERNAL)?;
    Ok(match row.get("formats") {
        Some(formats) => json!({"url":url,"formats":formats}).to_string(),
        None => url.to_owned(),
    })
}
pub(crate) fn included(item: &Value, parts: u8) -> ApiResult<bool> {
    let bit = match item["kind"].as_str() {
        Some("live") => 1,
        Some("vod") => 2,
        Some("episode") => 4,
        Some("radio") => 8,
        _ => return Err(INTERNAL),
    };
    Ok(parts & bit != 0)
}
pub struct Batch<'a> {
    service: Option<(i32, &'a str)>,
    initial: Option<mpsc::Sender<Vec<Value>>>,
    transaction: Option<&'a mut sqlx::PgConnection>,
    app: &'a Shared,
    h: &'a HeaderMap,
    owner: i32,
    upload: Option<&'a str>,
    parts: u8,
    indices: HashMap<String, usize>,
    entries: Vec<Value>,
    processed: usize,
    written: u64,
    frame: Option<i32>,
    pending_frame: tokio::task::JoinSet<ApiResult<()>>,
    data: Vec<u8>,
}
impl<'a> Batch<'a> {
    pub(crate) fn new(
        app: &'a Shared,
        h: &'a HeaderMap,
        owner: i32,
        upload: Option<&'a str>,
        parts: u8,
    ) -> Self {
        Self {
            app,
            service: None,
            transaction: None,
            initial: None,
            h,
            owner,
            upload,
            parts,
            indices: HashMap::new(),
            entries: Vec::with_capacity(250),
            processed: 0,
            written: 0,
            frame: None,
            pending_frame: tokio::task::JoinSet::new(),
            data: Vec::new(),
        }
    }
    async fn ingest(mut self, body: axum::body::Body, portal: bool) -> ApiResult<Value> {
        require_text(self.h)?;
        if self.upload.is_some() && !portal {
            self.frame = Some(0);
        }
        let mut stream = body.into_data_stream();
        let mut size = 0;
        let mut hash = Sha256::new();
        hash.update([self.parts, portal as u8]);
        let mut pending = Vec::new();
        let mut parser = Playlist::new(portal, false);
        let mut raw = (self.parts == 15 && self.frame.is_some())
            .then(crate::playlists::delta::Comparison::default);
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|_| Error(400, "Upload interrupted"))?;
            size += chunk.len();
            if self.upload.is_some() {
                hash.update(&chunk);
            }
            if size > 512 * 1024 * 1024 {
                return Err(Error(413, "Playlist exceeds 512 MiB"));
            }
            for part in chunk.split_inclusive(|b| *b == b'\n') {
                let complete = part.ends_with(b"\n");
                if pending.len() + part.len() > 65537 {
                    return Err(invalid_playlist("Playlist line exceeds 16 KiB"));
                }
                pending.extend_from_slice(part);
                if complete {
                    pending.pop();
                    if let Some(map) = raw.as_mut() {
                        map.line(&pending, true);
                    }
                    if let Some(item) = parser.line(&pending).map_err(invalid_playlist)? {
                        let before = self.frame;
                        self.push(item).await?;
                        if self.frame != before
                            && let Some(map) = raw.as_mut()
                        {
                            map.close(self.processed);
                        }
                    }
                    pending.clear();
                }
            }
        }
        if !pending.is_empty()
            && let Some(map) = raw.as_mut()
        {
            map.line(&pending, false);
        }
        if let Some(item) = parser.line(&pending).map_err(invalid_playlist)? {
            self.push(item).await?
        }
        let skipped = parser.finish().map_err(invalid_playlist)?;
        self.flush().await?;
        self.await_frame().await?;
        if self.processed == 0 {
            return Err(invalid_playlist("No supported HTTP or HTTPS entries found"));
        }
        if let Some(upload) = self.upload {
            let comparison = if skipped == 0
                && let Some(raw) = raw
            {
                raw.seal(self.app, self.processed, self.frame)?
            } else {
                None
            };
            sqlx::query("UPDATE playlist_uploads SET upload_digest=$2,frames=$3,comparison=$4 WHERE token=$1")
                .bind(upload)
                .bind(hex::encode(hash.finalize()))
                .bind(self.frame).bind(comparison)
                .execute(&self.app.db)
                .await?;
        } else if self.written >= BULK_ROWS as u64 {
            let _bulk = self.app.imports.bulk().await;
            let _maintenance = timer(&self.app.imports.maintenance);
            sqlx::query(ANALYZE_MEDIA).execute(&self.app.db).await?;
            // Quick uploads reuse media text and never publish show rows.
            // Refresh the membership estimates without resampling all named
            // playlist title expressions for every successive upload.
            sqlx::query("ANALYZE playlist_items(playlist,media,kind,uses_media_text,usable)")
                .execute(&self.app.db)
                .await?;
        }
        Ok(json!({"skipped":skipped,"processed":self.processed}))
    }
    pub fn managed(
        app: &'a Shared,
        h: &'a HeaderMap,
        owner: i32,
        upload: &'a str,
        parts: u8,
        id: i32,
        kind: &'a str,
    ) -> Self {
        let mut batch = Self::new(app, h, owner, Some(upload), parts);
        batch.service = Some((id, kind));
        batch
    }
    pub fn initial(mut self, channel: mpsc::Sender<Vec<Value>>) -> Self {
        self.initial = Some(channel);
        self
    }
    pub fn stage_on(mut self, conn: &'a mut sqlx::PgConnection) -> Self {
        self.transaction = Some(conn);
        self
    }
    pub async fn finish(mut self) -> ApiResult<usize> {
        self.flush().await?;
        Ok(self.processed)
    }
    pub async fn push(&mut self, mut item: Value) -> ApiResult<()> {
        if !item["showRef"].is_null() && self.upload.is_none() {
            return Err(invalid_playlist("Use a named playlist"));
        }
        let _encode = timer(&self.app.imports.encode);
        if !included(&item, self.parts)? {
            return Ok(());
        }
        if self.frame.is_some() {
            serde_json::to_writer(&mut self.data, &item).map_err(|_| INTERNAL)?;
            self.data.push(b'\n');
            self.processed += 1;
            if self.processed.is_multiple_of(1024) || self.data.len() >= 512 * 1024 {
                self.flush().await?;
            }
            return Ok(());
        }
        let address = address(&item)?;
        let object = item.as_object_mut().ok_or(INTERNAL)?;
        let url = object.remove("url").ok_or(INTERNAL)?;
        object.remove("formats");
        let fp = if let Some((id, kind)) = self.service {
            item["contentRef"] = json!(hex::encode(source_key(
                kind,
                url.as_str().ok_or(INTERNAL)?,
                &item
            )));
            digest(&format!("{}|{id}|{address}", self.owner))
        } else {
            item["contentRef"] = json!(digest(&format!("personal|{address}")));
            digest(&format!("{}|{address}", self.owner))
        };
        if let Some(series) = item["series"].as_str() {
            item["series"] = json!(digest(&format!("{}|{series}", self.owner)))
        }
        if let Some(logo) = item["logo"].as_str() {
            let prefix = if self.service.is_some() {
                "managed-art"
            } else {
                "logo"
            };
            // Ciphertexts use random nonces. Compare a stable digest on refresh.
            let encrypted = self.app.vault.seal(&format!("{prefix}:{logo}"))?;
            item["artKey"] = json!(digest(&format!("{}|{prefix}:{logo}", self.owner)));
            item["logo"] = json!(encrypted)
        }
        item["address"] = json!(self.app.vault.seal(&address)?);
        item["fingerprint"] = json!(fp);
        if self.initial.is_some() {
            self.entries.push(item);
        } else {
            let key = if self.upload.is_some() {
                json!([
                    fp,
                    item["kind"],
                    item.get("categoryId").unwrap_or(&item["group"])
                ])
                .to_string()
            } else {
                fp
            };
            if let Some(i) = self.indices.get(&key) {
                self.entries[*i] = item
            } else {
                self.indices.insert(key, self.entries.len());
                self.entries.push(item);
            }
        }
        drop(_encode);
        if self.entries.len()
            >= if self.initial.is_some()
                || (self.upload.is_none()
                    && self.processed >= 250
                    && self.app.imports.spare(self.app))
            {
                INITIAL_ROWS
            } else {
                250
            }
        {
            self.flush().await?
        }
        Ok(())
    }
    async fn await_frame(&mut self) -> ApiResult<()> {
        if let Some(result) = self.pending_frame.join_next().await {
            result.map_err(|_| INTERNAL)??;
        }
        Ok(())
    }

    async fn flush(&mut self) -> ApiResult<()> {
        if let Some(n) = self.frame
            && !self.data.is_empty()
        {
            // Parse the next block while the preceding one is sealed and
            // staged. Dropping the request cancels the single outstanding task.
            self.await_frame().await?;
            let app = self.app.clone();
            let upload = self.upload.ok_or(INTERNAL)?.to_owned();
            let data = std::mem::take(&mut self.data);
            self.pending_frame.spawn(async move {
                let digest = Sha256::digest(&data);
                let sealed = app.vault.seal_bytes(data)?;
                app.imports.pace(&app).await;
                sqlx::query("INSERT INTO upload_frames VALUES($1,$2,$3,$4)")
                    .bind(upload)
                    .bind(n)
                    .bind(sealed)
                    .bind(digest.as_slice())
                    .execute(&app.db)
                    .await?;
                Ok(())
            });
            self.frame = Some(n + 1);
        }
        if self.entries.is_empty() {
            return Ok(());
        }
        let n = self.entries.len();
        if let Some(sender) = &self.initial {
            sender
                .send(std::mem::take(&mut self.entries))
                .await
                .map_err(|_| INTERNAL)?;
            // Wait for the consumer to take this vector before building
            // another one. At most one batch can accompany the SQL write.
            drop(sender.reserve().await.map_err(|_| INTERNAL)?);
        } else if let Some(upload) = self.upload {
            if self.transaction.is_none() && self.processed >= BULK_ROWS {
                self.app.imports.pace(self.app).await;
            }
            let _stage = timer(&self.app.imports.stage);
            let mut fingerprints = Vec::with_capacity(self.entries.len());
            let mut addresses = Vec::with_capacity(self.entries.len());
            let mut buckets = Vec::with_capacity(self.entries.len());
            for row in &mut self.entries {
                let mut take =
                    |field: &str| match row.as_object_mut().ok_or(INTERNAL)?.remove(field) {
                        Some(Value::String(s)) => Ok(s),
                        _ => Err(INTERNAL),
                    };
                fingerprints.push(take("fingerprint")?);
                addresses.push(take("address")?);
                let kind = row["kind"].as_str().ok_or(INTERNAL)?;
                buckets.push(match row["categoryId"].as_str() {
                    Some(code) => format!("{kind}:i:{code}"),
                    None => format!("{kind}:n:{}", row["group"].as_str().ok_or(INTERNAL)?),
                });
            }
            let query = sqlx::query(include_str!("sql/stage.sql"))
                .bind(upload)
                .bind(fingerprints)
                .bind(addresses)
                .bind(buckets)
                .bind(&self.entries);
            if let Some(conn) = self.transaction.as_deref_mut() {
                query.execute(conn).await?;
            } else {
                query.execute(&self.app.db).await?;
            }
        } else {
            let _bulk = self.app.imports.bulk().await;
            self.app.imports.pace(self.app).await;
            let _write = timer(&self.app.imports.publish);
            let mut tx = self.app.db.begin().await?;
            lock(&mut tx, self.owner, self.h).await?;
            let quick:i32=sqlx::query_scalar("INSERT INTO playlists(owner,name,quick) VALUES($1,'Imported files',true)
               ON CONFLICT(owner) WHERE quick DO UPDATE SET revision=playlists.revision+1 RETURNING id")
               .bind(self.owner).fetch_one(&mut *tx).await?;
            let keys = self
                .entries
                .iter()
                .filter_map(|r| r["fingerprint"].as_str())
                .collect::<Vec<_>>();
            sqlx::query("SELECT catalog_overlap($1,$2)")
                .bind(self.owner)
                .bind(keys)
                .execute(&mut *tx)
                .await?;
            let query = sqlx::query(include_str!("sql/quick.sql"))
                .bind(self.owner)
                .bind(quick);
            self.written += typed(query, &self.entries, false)?
                .execute(&mut *tx)
                .await?
                .rows_affected();
            crate::backups::personal::reconnect(&mut tx, self.owner).await?;
            drop(_write);
            let _commit = timer(&self.app.imports.commit);
            tx.commit().await?;
        }
        self.processed += n;
        self.indices.clear();
        self.entries.clear();
        Ok(())
    }
}

const INITIAL_ROWS: usize = 1000;
type Insert<'a> = sqlx::query::Query<'a, sqlx::Postgres, sqlx::postgres::PgArguments>;
fn typed<'a>(mut query: Insert<'a>, entries: &'a [Value], managed: bool) -> ApiResult<Insert<'a>> {
    for field in [
        "fingerprint",
        "address",
        "contentRef",
        "title",
        "kind",
        "group",
        "categoryId",
        "providerId",
        "logo",
        "artKey",
        "showRef",
        "modified",
        "archiveZone",
        "series",
    ] {
        if !managed && matches!(field, "categoryId" | "showRef" | "modified") {
            continue;
        }
        query = query.bind(
            entries
                .iter()
                .map(|v| v[field].as_str())
                .collect::<Vec<_>>(),
        );
    }
    for field in [
        "duration",
        "archiveDays",
        "season",
        "episode",
        "connections",
    ] {
        let values = entries
            .iter()
            .map(|v| v[field].as_i64().map(i32::try_from).transpose())
            .collect::<Result<Vec<_>, _>>()
            .map_err(|_| INVALID)?;
        query = query.bind(values);
    }
    Ok(query)
}

pub async fn initial_batches(
    app: &Shared,
    tx: &mut sqlx::PgConnection,
    service: Option<&crate::managed::Service>,
    owner: i32,
    id: i32,
    enabled: bool,
    mut channel: mpsc::Receiver<Vec<Value>>,
) -> ApiResult<()> {
    while let Some(rows) = channel.recv().await {
        app.imports.pace(app).await;
        let _write = timer(&app.imports.publish);
        let sql = sqlx::query(include_str!("sql/initial-library.sql"))
            .bind(owner)
            .bind(id)
            .bind(enabled)
            .bind(service.map(|s| s.id))
            .bind(service.map(|s| s.catalog_revision));
        typed(sql, &rows, true)?.execute(&mut *tx).await?;
    }
    Ok(())
}

pub(crate) fn source_key(provider: &str, link: &str, item: &Value) -> [u8; 32] {
    static CREDENTIALS: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
        regex::Regex::new(r"^/(live|movie|series)/[^/]+/[^/]+/").unwrap()
    });
    let resource = match url::Url::parse(link) {
        Ok(url) if url.host().is_some() => json!([
            url.origin().ascii_serialization(),
            CREDENTIALS.replace(url.path(), "/$1/")
        ]),
        _ => json!(link),
    };
    resource_key(provider, &resource, item)
}

pub(crate) fn resource_key(
    provider: &str,
    resource: impl serde::Serialize,
    item: &Value,
) -> [u8; 32] {
    use unicode_normalization::UnicodeNormalization;
    let raw = item["title"].as_str().unwrap_or_default();
    let title = if raw.is_ascii() {
        raw.trim().to_ascii_lowercase()
    } else {
        raw.nfc().collect::<String>().trim().to_lowercase()
    };
    let provider_id = if matches!(provider, "jellyfin" | "emby") {
        &json!("")
    } else {
        &item["providerId"]
    };
    // The tuple serializes exactly like the old array. Do not clone JSON
    // values, allocate a hex string or decode that string for binary COPY.
    let encoded = serde_json::to_vec(&(
        provider,
        resource,
        &item["kind"],
        provider_id,
        title,
        &item["season"],
        &item["episode"],
    ))
    .expect("JSON source key");
    Sha256::digest(encoded).into()
}
