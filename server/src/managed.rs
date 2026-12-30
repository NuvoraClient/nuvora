pub(crate) mod manifest;
pub(crate) mod snapshot;
use crate::{
    Shared,
    api::*,
    auth::{admin, scoped},
    connections::{decrypt, due},
    ingest::Batch,
    playlists::{self, Publication, Target},
    security::token,
};
use axum::{
    Json,
    extract::{MatchedPath, Path, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::post,
};
use futures_util::StreamExt;
use manifest::{Changes, Manifest};
use nuvora_providers::{feeds, transport::Provider};
use serde_json::{Value, json};
use sqlx::Row;
use std::time::Duration;
use tokio::time::timeout;

const UNAVAILABLE: Error = Error(404, "Connection unavailable");
const FAILED: Error = Error(
    502,
    "Refresh failed. Check credentials, endpoint and network access.",
);
const CHECK: Error = Error(
    502,
    "Provider check failed. Check the address, credentials and server network access.",
);
pub fn register(r: &mut Routes) {
    r.add("/api/metadata/{imdb}", "get", axum::routing::get(metadata));
    r.add(
        "/api/playlists/{id}/shows/{ref}/episodes",
        "post",
        post(episodes),
    );
    for base in ["/api/connections", "/api/admin/connections"] {
        for action in ["test", "refresh"] {
            r.add(&format!("{base}/{{id}}/{action}"), "post", post(run));
        }
    }
}
pub struct Service {
    pub identity: String,
    pub id: i32,
    pub revision: i32,
    pub label: String,
    pub parts: i32,
    pub kind: String,
    pub endpoint: Value,
    pub lan: bool,
}
async fn run(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Path(id): Path<i32>,
) -> ApiResult {
    let test = path.as_str().ends_with("/test");
    if path.as_str().starts_with("/api/admin/") {
        admin(&app, &h).await?;
    } else {
        let (profile, user) = scoped(&app, &h).await?;
        if !test && user["canImport"] != true {
            return Err(UNAVAILABLE);
        }
        let sql = if test {
            "SELECT 1 FROM profile_connections WHERE connection=$1 AND profile=$2"
        } else {
            "SELECT 1 FROM connections WHERE id=$1 AND owner=$2"
        };
        sqlx::query(sql)
            .bind(id)
            .bind(profile)
            .fetch_optional(&app.db)
            .await?
            .ok_or(UNAVAILABLE)?;
    }
    if id < 1 {
        return Err(Error(400, "Invalid connection"));
    }
    execute(app, id, test, true).await
}
pub async fn schedule(app: Shared) {
    let mut tick = tokio::time::interval(Duration::from_secs(60));
    tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    loop {
        tick.tick().await;
        let jobs = sqlx::query_scalar::<_, i32>(include_str!("sql/refresh-jobs.sql"))
            .fetch_all(&app.db)
            .await;
        match jobs {
            Ok(ids) => {
                for id in ids {
                    if let Err(e) = execute(app.clone(), id, false, false).await {
                        tracing::warn!(event = "refresh_failed", status = e.0);
                    }
                }
            }
            Err(_) => tracing::warn!(event = "schedule_failed"),
        }
    }
}
async fn execute(app: Shared, id: i32, test: bool, force: bool) -> ApiResult {
    let row = if test {
        sqlx::query("SELECT * FROM connections WHERE id=$1")
            .bind(id)
            .fetch_optional(&app.db)
            .await?
            .ok_or(UNAVAILABLE)?
    } else {
        sqlx::query("UPDATE connections SET lease=now()+interval '30 minutes',last_error=NULL WHERE id=$1 AND mode<>'direct' AND kind NOT IN ('addon','metadata','tvdb','imdb','omdb','fanart') AND (lease IS NULL OR lease<now() OR ($2 AND last_error IS NOT NULL)) RETURNING *,
            (hours>0 AND COALESCE(refresh_due,refreshed+hours*interval '1 hour','-infinity')<=now()) AS playlist_due,
            (guide_hours>0 AND COALESCE(guide_due,guided+guide_hours*interval '1 hour','-infinity')<=now()) AS guide_needed")
            .bind(id).bind(force).fetch_optional(&app.db).await?.ok_or(Error(409,"This connection is busy or uses device browsing"))?
    };
    let service = Service {
        identity: row
            .try_get::<uuid::Uuid, _>("identity")?
            .simple()
            .to_string(),
        id,
        revision: row.try_get("revision")?,
        label: row.try_get("label")?,
        kind: row.try_get("kind")?,
        parts: row.try_get("parts")?,
        lan: row.try_get("lan")?,
        endpoint: decrypt(&app, row.try_get("secret")?)?,
    };
    if test {
        timeout(Duration::from_secs(20), verify(&service))
            .await
            .map_err(|_| CHECK)??;
        return Ok(Json(json!({"reachable":true})).into_response());
    }
    let playlist = force || row.try_get("playlist_due")?;
    let guide = force || row.try_get("guide_needed")?;
    let next = due(row
        .try_get::<Option<Value>, _>("refresh_schedule")?
        .as_ref())?;
    let guided = due(row.try_get::<Option<Value>, _>("guide_schedule")?.as_ref())?;
    let mut targets = vec![];
    let mut guides = vec![];
    let result = timeout(
        Duration::from_secs(600),
        refresh(&app, &service, &mut targets, &mut guides, playlist, guide),
    )
    .await
    .unwrap_or(Err(FAILED));
    let uploads: Vec<_> = targets.iter().map(|t| t.upload.clone()).collect();
    sqlx::query("DELETE FROM playlist_uploads WHERE token=ANY($1::text[])")
        .bind(&uploads)
        .execute(&app.db)
        .await?;
    let catalog_ok = result.is_ok();
    let result = match result {
        Ok(()) if !guides.is_empty() && service.parts & 1 != 0 => {
            let provider = service.provider();
            match feeds::feed_url(&provider, true) {
                Ok(Some(url)) => crate::guide::managed(&app, id, &guides, &provider, &url).await,
                Ok(None) => Ok(()),
                Err(_) => Err(FAILED),
            }
        }
        other => other,
    };
    let failure = result.as_ref().err().map(|e| {
        if catalog_ok && e.1 == "Incomplete or invalid guide" {
            "The XMLTV guide is empty or malformed."
        } else if catalog_ok && e.1 == "No matching guide entries" {
            "No guide entries matched the imported channels."
        } else if (catalog_ok || service.kind == "xtream") && matches!(e.0, 422 | 502) {
            e.1
        } else {
            "Refresh failed"
        }
    });
    sqlx::query("UPDATE connections SET lease=CASE WHEN $3::text IS NULL THEN NULL ELSE now()+interval '5 minutes' END,last_error=$3,
        refreshed=CASE WHEN $4 THEN now() ELSE refreshed END,refresh_due=CASE WHEN $4 THEN $5 ELSE refresh_due END,
        guided=CASE WHEN $6 THEN now() ELSE guided END,guide_due=CASE WHEN $6 THEN $7 ELSE guide_due END WHERE id=$1 AND revision=$2")
        .bind(id).bind(service.revision).bind(failure).bind(catalog_ok&&playlist).bind(next).bind(result.is_ok()&&guide).bind(guided).execute(&app.db).await?;
    result?;
    Ok(Json(json!({"ok":true})).into_response())
}
impl Service {
    pub fn provider(&self) -> Provider {
        Provider {
            media: None,
            kind: self.kind.clone(),
            endpoint: self.endpoint.clone(),
            lan: self.lan,
        }
    }
}
async fn verify(service: &Service) -> ApiResult<()> {
    feeds::verify(&service.provider())
        .await
        .map_err(|err| upstream_error(service, &err, CHECK))
}
async fn refresh(
    app: &Shared,
    service: &Service,
    targets: &mut Vec<Target>,
    guides: &mut Vec<i32>,
    playlist: bool,
    guide: bool,
) -> ApiResult<()> {
    let rows=sqlx::query_as::<_,(i32,Option<i32>,Option<i32>,Option<Vec<String>>,Option<i32>,Option<Vec<i32>>)>("SELECT x.profile,p.id,p.revision,p.catalog_digest,p.refresh_revision,p.refresh_counts FROM profile_connections x LEFT JOIN playlists p ON x.connection=p.connection AND p.owner=x.profile WHERE x.connection=$1 ORDER BY x.profile")
        .bind(service.id).fetch_all(&app.db).await?;
    if rows.is_empty() {
        return Err(Error(409, "Assign a profile first"));
    }
    for (owner, id, revision, catalog, stamp, counts) in rows {
        if guide || id.is_none() {
            guides.push(owner);
        }
        if !playlist && id.is_some() {
            continue;
        }
        let upload = token();
        sqlx::query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)")
            .bind(owner)
            .bind(&upload)
            .execute(&app.db)
            .await?;
        targets.push(Target {
            counts: counts.unwrap_or_default(),
            comparable: stamp == Some(service.revision)
                && catalog.as_ref().is_some_and(|a| a.len() == 3),
            owner,
            id,
            revision,
            upload,
            catalog,
        });
    }
    if targets.is_empty() {
        return Ok(());
    }
    let h = HeaderMap::new();
    let mut snapshot = if service.kind == "xtream" {
        Some(snapshot::Snapshot::new(app, service.revision)?)
    } else {
        None
    };
    let mut manifests = Vec::new();
    if snapshot.is_some() {
        for _ in targets.iter() {
            manifests.push(Manifest::new(app)?);
        }
    }
    let mut batches = targets
        .iter()
        .map(|target| {
            Batch::managed(
                app,
                &h,
                target.owner,
                &target.upload,
                service.parts as u8,
                service.id,
                &service.kind,
            )
        })
        .collect::<Vec<_>>();
    let provider = service.provider();
    let mut stream = feeds::files(&provider, service.parts as u8, &service.identity)
        .await
        .map_err(|_| FAILED)?;
    let mut received = false;
    while let Some(row) = stream.next().await {
        let mut row = row.map_err(|err| upstream_error(service, &err, FAILED))?;
        received = true;
        if let Some(feed) = &mut snapshot {
            feed.record(app, &mut row, service, targets, &mut manifests)
                .await?;
            continue;
        }
        for batch in &mut batches {
            batch.push(row.clone()).await?;
        }
    }
    let stamp = snapshot.as_ref().map(snapshot::Snapshot::digest);
    let xtream = stamp.as_ref().is_some_and(|s| s.len() == 3);
    let mut changes = vec![];
    for (index, target) in targets.iter().enumerate() {
        let changed = snapshot::changed(target.catalog.as_deref(), stamp.as_deref());
        changes.push(if xtream {
            manifests[index].compare(app, target, changed).await?
        } else {
            Changes {
                full: changed,
                ..Default::default()
            }
        });
    }
    // Publication can skip the staging tables for a brand new, unambiguous
    // feed. Assigned profiles still commit independently and recheck grants.
    if xtream && received && targets.iter().all(|t| t.id.is_none()) && manifests[0].unique().await?
    {
        let feed = snapshot.as_mut().ok_or(INTERNAL)?;
        for (index, target) in targets.iter().enumerate() {
            let mut tx = app.db.begin().await?;
            let (id, enabled) = playlists::initial(
                &mut tx,
                service,
                target.owner,
                stamp.as_deref().ok_or(INTERNAL)?,
                &feed.groups,
            )
            .await?;
            let mut batch = Batch::managed(
                app,
                &h,
                target.owner,
                &target.upload,
                service.parts as u8,
                service.id,
                "xtream",
            )
            .stage_on(&mut tx)
            .initial(id, enabled, service.revision);
            feed.replay(
                app,
                std::slice::from_mut(&mut batch),
                &changes[index..=index],
                service,
                std::slice::from_ref(target),
            )
            .await?;
            let rows = batch.finish().await?;
            if rows == 0 {
                return Err(FAILED);
            }
            playlists::finish_initial(&mut tx, id, target.owner, rows).await?;
            manifests[index]
                .publish(&mut tx, id, service.revision, &changes[index])
                .await?;
            tx.commit().await?;
        }
        return Ok(());
    }
    if let Some(feed) = &mut snapshot {
        feed.replay(app, &mut batches, &changes, service, targets)
            .await?;
    }
    for (batch, changed) in batches.into_iter().zip(&changes) {
        if batch.finish().await? == 0
            && (!received || changed.full == snapshot::ALL)
            && !nuvora_providers::cloud::kind(&service.kind)
        {
            return Err(Error(422, "No titles found for the selected content types"));
        }
    }
    for (index, (target, change)) in targets.iter().zip(&changes).enumerate() {
        let mut tx = app.db.begin().await?;
        let groups = snapshot.as_ref().filter(|_| xtream).map(|s| &s.groups);
        let id = playlists::managed(
            &mut tx,
            service,
            target,
            Publication::Refresh(stamp.as_deref(), change, groups),
        )
        .await?;
        if xtream {
            manifests[index]
                .publish(&mut tx, id, service.revision, change)
                .await?;
        } else if target.comparable {
            sqlx::query("DELETE FROM refresh_buckets WHERE playlist=$1")
                .bind(id)
                .execute(&mut *tx)
                .await?;
            sqlx::query(
                "UPDATE playlists SET refresh_revision=NULL,refresh_counts=NULL WHERE id=$1",
            )
            .bind(id)
            .execute(&mut *tx)
            .await?;
        }
        tx.commit().await?;
    }
    Ok(())
}
fn upstream_error(service: &Service, err: &anyhow::Error, other: Error) -> Error {
    crate::diagnostics::provider_error(err);
    if service.kind != "xtream" {
        return other;
    }
    if let Some(nuvora_providers::transport::Status(code)) = err.downcast_ref() {
        // Construct messages only from the bounded HTTP code, never provider text or URLs.
        use std::sync::OnceLock;
        static STATUS: [OnceLock<String>; 1000] = [const { OnceLock::new() }; 1000];
        let Some(entry) = STATUS.get(usize::from(*code)) else {
            return other;
        };
        let message = entry.get_or_init(|| {
            let help = if matches!(code, 401 | 403) {
                "Check the account and provider access rules."
            } else {
                "Check the server address and API availability."
            };
            format!("Xtream returned HTTP {code}. {help}")
        });
        return Error(502, message);
    }
    for message in [
        "The Xtream account has expired.",
        "Xtream rejected the login. Check the username and password.",
        "The Xtream account is not active. Check its status with the provider.",
    ] {
        if err.to_string() == message {
            return Error(502, message);
        }
    }
    match err.to_string().as_str() {
        "Provider catalog exceeds size limit" => Error(
            502,
            "An Xtream catalog exceeded the size limit. Reduce the selected content with your provider.",
        ),
        "Invalid Xtream catalog" => Error(
            502,
            "Xtream returned an invalid catalog. Check the selected content types.",
        ),
        "Invalid Xtream playlist" => Error(
            502,
            "This address returned neither an Xtream account nor an M3U playlist. Check the Xtream server address.",
        ),
        "Address unavailable" => Error(
            502,
            "The address is blocked. Check the connection’s server LAN permission and DNS.",
        ),
        _ => other,
    }
}
async fn episodes(
    State(app): State<Shared>,
    h: HeaderMap,
    Path((list, key)): Path<(i32, String)>,
) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    if list <= 0 || !(1..=15).contains(&key.len()) || !key.bytes().all(|b| b.is_ascii_digit()) {
        return Err(UNAVAILABLE);
    }
    // A cached episode never waits behind another show's provider request.
    let cached = sqlx::query_scalar(include_str!("sql/cached-episodes.sql"))
        .bind(list)
        .bind(owner)
        .bind(&key);
    if let Some(value) = crate::catalog::rows(&app, cached).await?.pop() {
        return Ok(Json(value).into_response());
    }
    timeout(Duration::from_secs(35), expand(&app, &h, owner, list, key))
        .await
        .map_err(|_| Error(504, "Source check timed out"))?
}

async fn expand(app: &Shared, h: &HeaderMap, owner: i32, list: i32, key: String) -> ApiResult {
    // Serialize concurrent cache misses without holding a database connection during the fetch.
    static LOCKS: [tokio::sync::Mutex<()>; 128] =
        [const { tokio::sync::Mutex::const_new(()) }; 128];
    let index =
        (list as usize ^ key.parse::<u64>().map_err(|_| UNAVAILABLE)? as usize) % LOCKS.len();
    let wait = app.lookups.expansion_wait();
    let _lock = LOCKS[index].lock().await;
    drop(wait);
    let row=crate::catalog::interactive(app,async |conn| {
        sqlx::query("SELECT p.revision AS version,c.*,(SELECT count(*)::int FROM playlist_items WHERE playlist=p.id AND series=t.series) AS cached,json_build_object('ref',t.ref,'title',t.title,'code',t.code,'category',t.category,'provider',t.provider) AS show FROM playlist_shows t JOIN playlists p ON t.playlist=p.id JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
        WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND x.enabled AND c.kind='xtream' AND c.mode<>'direct' AND t.ref=$3
        AND (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
        OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=t.code))")
        .bind(list).bind(owner).bind(&key).fetch_optional(conn).await?.ok_or(UNAVAILABLE)
    }).await?;
    let count: i32 = row.try_get("cached")?;
    if count > 0 {
        return Ok(Json(json!({"episodes":count})).into_response());
    }
    let service = Service {
        identity: row
            .try_get::<uuid::Uuid, _>("identity")?
            .simple()
            .to_string(),
        id: row.try_get("id")?,
        kind: "xtream".into(),
        revision: row.try_get("revision")?,
        label: row.try_get("label")?,
        parts: row.try_get("parts")?,
        lan: row.try_get("lan")?,
        endpoint: decrypt(app, row.try_get("secret")?)?,
    };
    let series = format!("xtream/{}/{key}", service.id);
    let bad = || Error(502, "Could not load episodes");
    let show: Value = row.try_get("show")?;
    let provider = app.lookups.provider();
    let rows = nuvora_providers::xtream::episodes(&service.provider(), &show, &series)
        .await
        .map_err(|_| bad())?;
    drop(provider);
    let count = rows.len();
    if count > 0 {
        let target = Target {
            counts: vec![],
            comparable: false,
            owner,
            id: Some(list),
            catalog: None,
            revision: Some(row.try_get("version")?),
            upload: token(),
        };
        // Stage and publish together. Interrupted or stale requests leave no
        // upload, memberships or partial episode set behind.
        crate::catalog::append(app, async |conn| {
            sqlx::query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)")
                .bind(owner)
                .bind(&target.upload)
                .execute(&mut *conn)
                .await?;
            let mut batch = Batch::managed(app, h, owner, &target.upload, 4, service.id, "xtream")
                .stage_on(conn);
            for row in rows {
                batch.push(row).await?;
            }
            batch.finish().await?;
            playlists::managed(conn, &service, &target, Publication::Expand(&key))
                .await
                .map(|_| ())
        })
        .await?;
    }
    Ok(Json(json!({"episodes":count})).into_response())
}

async fn metadata(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<String>,
    axum::extract::Query(q): axum::extract::Query<std::collections::HashMap<String, String>>,
) -> ApiResult {
    use nuvora_providers::details::{KINDS, enrich};
    let owner = scoped(&app, &h).await?.0;
    let kind = q.get("type").map(String::as_str);
    if !id
        .strip_prefix("tt")
        .is_some_and(|s| (7..=10).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit()))
        || !matches!(kind, None | Some("movie" | "series"))
    {
        return Err(crate::direct::MISSING);
    }
    let provider = q
        .get("provider")
        .map(|s| {
            s.parse::<i32>()
                .ok()
                .filter(|n| *n > 0 && s == &n.to_string())
                .ok_or(crate::direct::MISSING)
        })
        .transpose()?;
    let rows=sqlx::query_as::<_,(String,bool,String)>("SELECT DISTINCT ON (c.kind) c.kind,c.lan,c.secret FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.kind=ANY($2::text[]) AND ($3::int IS NULL OR c.id=$3) ORDER BY c.kind,c.id").bind(owner).bind(&KINDS[..]).bind(provider).fetch_all(&app.db).await?;
    let mut services = rows
        .into_iter()
        .map(|(kind, lan, cipher)| {
            Ok(Provider {
                kind,
                lan,
                endpoint: decrypt(&app, &cipher)?,
                media: None,
            })
        })
        .collect::<ApiResult<Vec<_>>>()?;
    services.sort_by_key(|p| KINDS.iter().position(|k| *k == p.kind));
    Ok(Json(enrich(&services, &id, kind).await).into_response())
}
