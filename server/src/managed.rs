pub(crate) mod compact;
pub(crate) mod indexing;
pub(crate) mod manifest;
mod progress;
pub(crate) mod rebuild;
mod replay;
pub(crate) mod shared;
pub(crate) mod snapshot;
pub(crate) mod stage;
pub(crate) mod storage;
pub(crate) mod upgrade;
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
use futures_util::TryStreamExt;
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
    r.add(
        "/api/admin/refresh-jobs",
        "get",
        axum::routing::get(progress::list),
    );
    r.add(
        "/api/admin/connections/{id}/refresh-job",
        "post",
        post(progress::submit),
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
    pub catalog_revision: i32,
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
    if test {
        execute(app, id, true, true).await
    } else {
        // A closed HTTP connection must not abandon a lease.
        tokio::spawn(upgrade::run(app, id, true))
            .await
            .map_err(|_| INTERNAL)?
    }
}
pub async fn schedule(app: Shared) {
    let mut tick = tokio::time::interval(Duration::from_secs(60));
    tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    loop {
        tick.tick().await;
        if stage::sweep(&app).await.is_err() || storage::cleanup(&app).await.is_err() {
            tracing::warn!(event = "catalog_cleanup_deferred");
        }
        if upgrade::pending(&app).await.is_err() {
            tracing::warn!(event = "catalog_upgrade_queue_failed");
        }
        let jobs = sqlx::query_scalar::<_, i32>(include_str!("sql/refresh-jobs.sql"))
            .fetch_all(&app.db)
            .await;
        match jobs {
            Ok(ids) => {
                for id in ids {
                    if let Err(e) = upgrade::run(app.clone(), id, false).await {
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
        catalog_revision: row
            .try_get::<Option<i32>, _>("catalog_revision")?
            .unwrap_or(row.try_get("revision")?),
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
    let mut targets = vec![];
    let mut guides = vec![];
    let started = std::time::Instant::now();
    let result = refresh(&app, &service, &mut targets, &mut guides, playlist, guide).await;
    if result.is_ok() && playlist {
        app.imports.usable.store(
            started.elapsed().as_millis() as u64,
            std::sync::atomic::Ordering::Relaxed,
        );
        app.imports.index_wake.notify_one();
    }
    let uploads: Vec<_> = targets.iter().map(|t| t.upload.clone()).collect();
    sqlx::query("DELETE FROM playlist_uploads WHERE token=ANY($1::text[])")
        .bind(&uploads)
        .execute(&app.db)
        .await?;
    let catalog_ok = result.is_ok();
    let result = match result {
        Ok(()) if !guides.is_empty() && service.parts & 1 != 0 => {
            progress::phase("Updating programme guide");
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
    // Skip occurrences missed during a long import. Anchor intervals at completion.
    let next = due(row
        .try_get::<Option<Value>, _>("refresh_schedule")?
        .as_ref())?;
    let guided = due(row.try_get::<Option<Value>, _>("guide_schedule")?.as_ref())?;
    sqlx::query("UPDATE connections SET refresh_finished=now(),lease=CASE WHEN $3::text IS NULL THEN NULL ELSE now()+interval '5 minutes' END,last_error=$3,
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
    if !playlist {
        let mut tx = app.db.begin().await?;
        storage::assign_profiles(app, &mut tx, service.id).await?;
        tx.commit().await?;
    }
    let current=sqlx::query_as::<_,(i32,i32)>("SELECT id,generation FROM playlists WHERE connection=$1 AND generation IS NOT NULL ORDER BY refresh_counts IS NULL,owner LIMIT 1").bind(service.id).fetch_optional(&app.db).await?;
    let rows=sqlx::query_as::<_,(i32,Option<i32>,Option<i32>,Option<Vec<String>>,Option<i32>,Option<Vec<i32>>,Option<String>,Option<i32>)>("SELECT x.profile,p.id,p.revision,p.catalog_digest,p.refresh_revision,p.refresh_counts,p.feed_validator,p.generation FROM profile_connections x LEFT JOIN playlists p ON x.connection=p.connection AND p.owner=x.profile WHERE x.connection=$1 ORDER BY x.profile")
        .bind(service.id).fetch_all(&app.db).await?;
    if rows.is_empty() {
        return Err(Error(409, "Assign a profile first"));
    }
    let adopt = service.parts & 6 != 0;
    let need_all = (current.is_some() || adopt) && rows.iter().any(|r| r.1.is_none());
    for (owner, id, revision, catalog, stamp, counts, validator, generation) in rows {
        if guide || id.is_none() {
            guides.push(owner);
        }
        if !playlist && !need_all && id.is_some() {
            continue;
        }
        let upload = token();
        sqlx::query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)")
            .bind(owner)
            .bind(&upload)
            .execute(&app.db)
            .await?;
        targets.push(Target {
            generation,
            validator,
            counts: counts.unwrap_or_default(),
            comparable: stamp == Some(service.catalog_revision)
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
    use crate::imports::timer;
    use std::sync::atomic::Ordering::Relaxed;

    let version = service.catalog_revision;
    let mixed = service.kind != "xtream";

    let compact = current.is_some() || adopt;
    progress::phase("Downloading catalog");
    let mut replay = false;
    let mut cached = None;
    let (mut feed, mut manifests, skipped, next_validator, patch) = loop {
        let provider = service.provider();
        let mut feed = snapshot::Snapshot::new(app, version, mixed)?;
        feed.compact = compact;
        feed.pipeline = compact && current.is_none();
        let mut manifests = targets
            .iter()
            .take(if compact { 1 } else { targets.len() })
            .map(|_| Manifest::new(app, compact))
            .collect::<ApiResult<Vec<_>>>()?;

        let validator = if !replay
            && (!compact || targets.iter().all(|t| t.generation.is_some()))
            && matches!(service.kind.as_str(), "m3u" | "xtream")
            && targets.iter().all(|t| {
                t.comparable
                    && t.validator == targets[0].validator
                    && t.catalog == targets[0].catalog
            }) {
            targets[0]
                .validator
                .as_ref()
                .and_then(|v| app.vault.open(v).ok())
        } else {
            None
        };
        let read = app
            .imports
            .reads
            .begin(service, validator.as_deref(), compact, replay)?;
        let ((skipped, next_validator), partial, retry, cache) =
            if let shared::Read::Join(receiver) = read {
                let download = timeout(Duration::from_secs(600), receiver)
                    .await
                    .map_err(|_| FAILED)?
                    .map_err(|_| FAILED)?;
                download
                    .replay(app, service, targets, &mut feed, &mut manifests)
                    .await?;
                (
                    (download.skipped, download.tag.clone()),
                    download.partial,
                    download.retry,
                    None,
                )
            } else {
                // The provider parser and the encrypted spool can use separate workers.
                // Dropping the set cancels outstanding reads on timeout or parse failure.
                let mut readers = tokio::task::JoinSet::new();
                let (send, mut receive) = tokio::sync::mpsc::channel(1);
                let parts = service.parts as u8;
                let identity = service.identity.clone();
                let prior = validator.clone();
                let metrics = app.clone();
                let download = progress::download();
                readers.spawn(feeds::DOWNLOAD.scope(
                    download,
                    timeout(
                        Duration::from_secs(600),
                        feeds::TRANSFER.scope(
                            app.imports.transfer.clone(),
                            nuvora_providers::transport::with_pool(async move {
                                let setup = timer(&metrics.imports.download);
                                let mut validation =
                                    nuvora_providers::xtream::Validation::new(prior.as_deref());
                                validation.compare_blocks = compact;
                                validation.restored = cached.take();
                                if compact && provider.kind == "xtream" && prior.is_some() {
                                    validation.cache =
                                        Some(Box::new(replay::Cache::new(metrics.clone())));
                                }
                                let tag = {
                                    let (stream, tag) = if provider.kind == "xtream" {
                                        let stream: feeds::Catalog<'_> =
                                            Box::pin(nuvora_providers::xtream::validated(
                                                &provider,
                                                parts,
                                                &mut validation,
                                            ));
                                        (Some(stream), None)
                                    } else if provider.kind == "m3u" {
                                        feeds::conditional(&provider, prior.as_deref()).await?
                                    } else {
                                        (
                                            Some(feeds::files(&provider, parts, &identity).await?),
                                            None,
                                        )
                                    };
                                    drop(setup);
                                    let Some(stream) = stream else {
                                        return anyhow::Ok(((true, tag), false, false, None));
                                    };
                                    let mut chunks = stream.try_chunks(512);
                                    loop {
                                        let permit = send
                                            .reserve()
                                            .await
                                            .map_err(|_| anyhow::anyhow!("Import cancelled"))?;
                                        let batch = {
                                            let _read = timer(&metrics.imports.download);
                                            chunks.try_next().await.map_err(|err| err.1)?
                                        };
                                        let Some(rows) = batch else { break };
                                        permit.send(rows);
                                    }
                                    tag
                                };
                                Ok(if provider.kind == "xtream" {
                                    metrics
                                        .imports
                                        .skipped_blocks
                                        .fetch_add(validation.skipped_blocks, Relaxed);
                                    metrics
                                        .imports
                                        .raw_bytes
                                        .fetch_add(validation.bytes, Relaxed);
                                    let (partial, retry) = (validation.partial, validation.replay);
                                    {
                                        let cache = validation.cache.take();
                                        (validation.finish(), partial, retry, cache)
                                    }
                                } else {
                                    ((false, tag), false, false, None)
                                })
                            }),
                        ),
                    ),
                ));
                while let Some(rows) = receive.recv().await {
                    progress::batch(&rows);
                    let _spool = timer(&app.imports.spool);
                    for mut row in rows {
                        if crate::ingest::included(&row, parts)? {
                            feed.record(app, &mut row, service, targets, &mut manifests)
                                .await?;
                        }
                    }
                }
                let ((skipped, next_validator), partial, retry, cache) = readers
                    .join_next()
                    .await
                    .ok_or(INTERNAL)?
                    .map_err(|_| FAILED)?
                    .map_err(|_| FAILED)?
                    .map_err(|err| upstream_error(service, &err, FAILED))?;
                if let shared::Read::Lead(leader) = read {
                    leader
                        .finish(app, &mut feed, &next_validator, skipped, partial, retry)
                        .await?;
                }
                ((skipped, next_validator), partial, retry, cache)
            };
        let patch = if partial
            && !retry
            && let Some((anchor, _)) = current
        {
            manifests[0].patch(app, anchor).await?
        } else {
            None
        };
        if partial && patch.is_none() {
            if replay {
                return Err(FAILED);
            }
            cached = cache;
            replay = true;
            app.imports.missing.fetch_add(1, Relaxed);
            continue;
        }
        let next_validator = if next_validator.is_some() && next_validator == validator
            || skipped && next_validator.is_none()
        {
            targets[0].validator.clone()
        } else {
            next_validator.map(|v| app.vault.seal(&v)).transpose()?
        };
        break (feed, manifests, skipped, next_validator, patch);
    };
    progress::publish(feed.received as u64);
    if !skipped {
        if feed.received == 0 && !nuvora_providers::cloud::kind(&service.kind) {
            return Err(Error(422, "No titles found for the selected content types"));
        }
    } else {
        app.imports.conditional.fetch_add(1, Relaxed);
    }

    app.imports
        .received
        .fetch_add(feed.received as u64, Relaxed);
    // Duplicate streams need the many-to-many publisher. Recreate the
    // owner-specific digests from the encrypted spool without a second fetch.
    if compact
        && current.is_none()
        && let Some(repeated) = manifests[0].video_repeats().await?
    {
        feed.repeated = repeated;
        if let Some(copy) = feed.copy.take()
            && feed.received >= compact::LARGE
            && !repeated
        {
            feed.ready = Some(copy.finish().await?);
        }
    } else if compact && current.is_none() {
        feed.copy.take();
        manifests = targets
            .iter()
            .map(|_| Manifest::new(app, false))
            .collect::<ApiResult<Vec<_>>>()?;
        feed = feed.classic(app, service, targets, &mut manifests).await?;
    }
    let stamp = if let Some(delta) = &patch {
        let mut next = targets[0].catalog.clone().ok_or(INTERNAL)?;
        for (i, keys) in delta.keys.iter().enumerate() {
            if !keys.is_empty() {
                next[i] = crate::security::digest(next_validator.as_deref().ok_or(INTERNAL)?);
            }
        }
        next
    } else if skipped {
        targets[0].catalog.clone().ok_or(INTERNAL)?
    } else {
        feed.digest()
    };
    if feed.compact {
        return compact::publish(
            app,
            service,
            targets,
            &mut feed,
            manifests.remove(0),
            stamp,
            next_validator,
            current,
            skipped,
            patch,
        )
        .await;
    }
    let measured = stamp.len() == 3;
    let compare = timer(&app.imports.compare);
    let unique =
        measured && targets.iter().any(|t| t.id.is_none()) && manifests[0].unique().await?;
    let mut changes = Vec::with_capacity(targets.len());
    for (index, target) in targets.iter().enumerate() {
        let changed = snapshot::changed(target.catalog.as_deref(), Some(&stamp));
        let mut change = if measured {
            manifests[index].compare(app, target, changed).await?
        } else {
            Changes {
                full: changed,
                ..Default::default()
            }
        };
        if mixed && measured {
            if change.full[0] {
                change.full = snapshot::ALL;
            }
            // Mixed streams can change kind or reorder implicit categories.
            change.mixed = changed[0];
        }
        changes.push(change);
    }
    drop(compare);
    let h = HeaderMap::new();
    let mut batches = vec![];
    let mut staged_changes = vec![];
    let mut staged_targets = vec![];
    for (target, change) in targets.iter().zip(&changes) {
        if unique && target.id.is_none() {
            continue;
        }
        batches.push(Batch::managed(
            app,
            &h,
            target.owner,
            &target.upload,
            service.parts as u8,
            service.id,
            &service.kind,
        ));
        staged_changes.push(change);
        staged_targets.push(target);
    }
    if !batches.is_empty() {
        feed.replay(app, &mut batches, &staged_changes, service, &staged_targets)
            .await?;
        for batch in batches {
            batch.finish().await?;
        }
    }
    for (index, (target, change)) in targets.iter().zip(&changes).enumerate() {
        let direct = unique && target.id.is_none();
        let rebuilt = manifests[index].total(change.full);
        let heavy = rebuilt + change.keys.iter().map(|s| s.len()).sum::<usize>()
            >= crate::ingest::BULK_ROWS
            || (target.id.is_some() && change.full.contains(&true));
        let _bulk = if heavy {
            Some(app.imports.bulk().await)
        } else {
            None
        };
        let mut tx = app.db.begin().await?;
        let id = if direct {
            let (id, enabled) =
                playlists::initial(&mut tx, service, target.owner, &stamp, &feed.groups).await?;
            let (sender, receiver) = tokio::sync::mpsc::channel(1);
            let mut batch = Batch::managed(
                app,
                &h,
                target.owner,
                &target.upload,
                service.parts as u8,
                service.id,
                &service.kind,
            )
            .initial(sender);
            let produce = async {
                feed.replay(
                    app,
                    std::slice::from_mut(&mut batch),
                    &[change],
                    service,
                    &[target],
                )
                .await?;
                batch.finish().await
            };
            tokio::try_join!(
                produce,
                crate::ingest::initial_batches(
                    app,
                    &mut tx,
                    Some(service),
                    target.owner,
                    id,
                    enabled,
                    receiver
                )
            )?;
            let _maintenance = timer(&app.imports.maintenance);
            playlists::finish_initial(&mut tx, id, target.owner, feed.received).await?;
            id
        } else {
            let _write = timer(&app.imports.publish);
            playlists::managed(
                &mut tx,
                service,
                target,
                Publication::Refresh(Some(&stamp), change, measured.then_some(&feed.groups)),
            )
            .await?
        };
        {
            let _write = timer(&app.imports.publish);
            if measured && !skipped {
                manifests[index]
                    .publish(&mut tx, id, version, change)
                    .await?;
            } else if !measured && target.comparable {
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
            if target.validator != next_validator {
                sqlx::query("UPDATE playlists SET feed_validator=$2 WHERE id=$1")
                    .bind(id)
                    .bind(&next_validator)
                    .execute(&mut *tx)
                    .await?;
            }
        }
        let commit = timer(&app.imports.commit);
        tx.commit().await?;
        drop(commit);
        let initial = if target.id.is_none() {
            feed.received as u64
        } else {
            0
        };
        app.imports.added.fetch_add(change.added + initial, Relaxed);
        app.imports.modified.fetch_add(change.modified, Relaxed);
        app.imports.removed.fetch_add(change.removed, Relaxed);
        if measured {
            if target.id.is_some() {
                app.imports.rebuilt.fetch_add(rebuilt as u64, Relaxed);
            }
            app.imports.unchanged.fetch_add(
                ((feed.received - rebuilt) as u64).saturating_sub(change.added + change.modified),
                Relaxed,
            );
        }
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
    let owner = crate::auth::profile_id(&app, &h).await?;
    if list <= 0 || !(1..=15).contains(&key.len()) || !key.bytes().all(|b| b.is_ascii_digit()) {
        return Err(UNAVAILABLE);
    }
    // A cached episode never waits behind another show's provider request.
    if let Some(value) = crate::catalog::cached_episodes(&app, owner, list, &key).await? {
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
        sqlx::query("SELECT p.revision AS version,c.*,(SELECT count(*)::int FROM playlist_items WHERE playlist=p.id AND series=t.series) AS cached,json_build_object('ref',t.ref,'title',t.title,'code',t.code,'category',t.category,'provider',t.provider) AS show FROM library_shows t JOIN playlists p ON t.playlist=p.id JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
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
        catalog_revision: row
            .try_get::<Option<i32>, _>("catalog_revision")?
            .unwrap_or(row.try_get("revision")?),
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
            generation: None,
            validator: None,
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
        let mut metadata = std::collections::VecDeque::new();
        crate::catalog::append(app, async |conn| {
            let _timer = app.lookups.publication();
            sqlx::query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)")
                .bind(owner)
                .bind(&target.upload)
                .execute(&mut *conn)
                .await?;
            let mut batch = Batch::managed(app, h, owner, &target.upload, 4, service.id, "xtream")
                .stage_on(conn);
            for (row, info) in rows {
                let address = crate::ingest::address(&row)?;
                let fingerprint =
                    crate::security::digest(&format!("{owner}|{}|{address}", service.id));
                if metadata.len() >= crate::catalog::TRACK_LIMIT {
                    metadata.pop_front();
                }
                metadata.push_back((
                    crate::tracks::TrackKey {
                        playlist: list,
                        version: target.revision.ok_or(INTERNAL)?,
                        revision: service.revision,
                        fingerprint,
                    },
                    info,
                ));
                batch.push(row).await?;
            }
            batch.finish().await?;
            playlists::managed(
                conn,
                &service,
                &target,
                Publication::Expand(&key, &app.lookups),
            )
            .await
            .map(|_| ())
        })
        .await?;
        for (key, info) in metadata {
            app.lookups.remember(key, info);
        }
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
