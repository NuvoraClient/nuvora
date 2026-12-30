//! The startup inventory is fixed once per release. Restarting an interrupted
//! deployment resumes pending work, without re-enrolling newly added sources.
use super::*;
use std::sync::atomic::Ordering::Relaxed;
pub(crate) const VERSION: &str = env!("CARGO_PKG_VERSION");

pub async fn register(app: &Shared) -> anyhow::Result<()> {
    let mut db = app.db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(779319)")
        .execute(&mut *db)
        .await?;
    // A single server owns this installation. Only recover a lease claimed
    // by an unfinished upgrade. Leave provider backoff and normal jobs alone.
    sqlx::query("UPDATE connections c SET lease=NULL FROM catalog_jobs j WHERE c.id=j.connection AND j.state='running' AND c.last_error IS NULL").execute(&mut *db).await?;
    sqlx::query("UPDATE catalog_jobs SET state='queued' WHERE state='running'")
        .execute(&mut *db)
        .await?;
    if sqlx::query("INSERT INTO catalog_releases VALUES($1) ON CONFLICT DO NOTHING")
        .bind(VERSION)
        .execute(&mut *db)
        .await?
        .rows_affected()
        > 0
    {
        sqlx::query("DELETE FROM catalog_jobs WHERE version<>$1")
            .bind(VERSION)
            .execute(&mut *db)
            .await?;
        sqlx::query("INSERT INTO catalog_jobs(version,connection)
            SELECT $1,id FROM connections WHERE mode<>'direct'
              AND kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','smb','debrid','alldebrid','premiumize','torbox')
              AND EXISTS(SELECT FROM profile_connections WHERE connection=connections.id)
            ORDER BY id").bind(VERSION).execute(&mut *db).await?;
        sqlx::query("INSERT INTO catalog_jobs(version,playlist)
            SELECT $1,id FROM playlists WHERE connection IS NULL AND NOT quick AND generation IS NULL
            AND EXISTS(SELECT FROM playlist_items WHERE playlist=playlists.id AND kind IN ('vod','episode'))
            AND NOT EXISTS(SELECT FROM playlist_items WHERE playlist=playlists.id AND kind NOT IN ('vod','episode')) ORDER BY id")
            .bind(VERSION).execute(&mut *db).await?;
    }
    db.commit().await?;
    Ok(())
}

async fn finish(app: &Shared, job: i64, success: bool) -> ApiResult<()> {
    sqlx::query("UPDATE catalog_jobs SET state=CASE WHEN $2 THEN 'done' WHEN attempts>=3 THEN 'failed' ELSE 'retry' END,
        due=now()+make_interval(mins=>CASE attempts WHEN 0 THEN 5 WHEN 1 THEN 30 ELSE 120 END), attempts=attempts+1 WHERE id=$1")
        .bind(job).bind(success).execute(&app.db).await?;
    Ok(())
}

// Manual refresh and the scheduler race for the same assignment. Waiters
// never occupy a pooled connection while the provider is downloading.
pub(super) async fn run(app: Shared, id: i32, manual: bool) -> ApiResult {
    let mut waited = false;
    loop {
        let row = sqlx::query_as::<_, (i64, String)>(
            "SELECT id,state FROM catalog_jobs WHERE version=$1 AND connection=$2",
        )
        .bind(VERSION)
        .bind(id)
        .fetch_optional(&app.db)
        .await?;
        let Some((job, state)) = row else {
            return execute(app, id, false, manual).await;
        };
        if state == "running" {
            if !manual {
                return Err(Error(409, "A refresh is already running"));
            }
            waited = true;
            tokio::time::sleep(Duration::from_millis(200)).await;
            continue;
        }
        if waited {
            return if state == "done" {
                Ok(Json(json!({"ok":true})).into_response())
            } else {
                Err(FAILED)
            };
        }
        if state == "done" {
            return execute(app, id, false, manual).await;
        }
        if !manual && state == "failed" {
            let result = execute(app.clone(), id, false, false).await;
            if result.is_ok() {
                sqlx::query("UPDATE catalog_jobs SET state='done' WHERE id=$1 AND state='failed' AND EXISTS(
                    SELECT FROM connections c WHERE c.id=catalog_jobs.connection AND c.refreshed>catalog_jobs.due-interval '120 minutes')")
                    .bind(job).execute(&app.db).await?;
            }
            return result;
        }
        if sqlx::query("UPDATE catalog_jobs SET state='running' WHERE id=$1 AND state=$2 AND ($3 OR due<=now())")
            .bind(job).bind(&state).bind(manual).execute(&app.db).await?.rows_affected()==0{
            if !manual{return Err(Error(409,"Refresh pending"))}
            waited=true;
            continue;
        }
        // Finish the claimed work even if the originating HTTP request goes away.
        return tokio::spawn(async move {
            let result = execute(app.clone(), id, false, true).await;
            finish(&app, job, result.is_ok()).await?;
            result
        })
        .await
        .map_err(|_| INTERNAL)?;
    }
}

pub(super) async fn pending(app: &Shared) -> ApiResult<()> {
    let jobs=sqlx::query_as::<_,(i64,Option<i32>,Option<i32>)>(
        "SELECT id,connection,playlist FROM catalog_jobs WHERE version=$1 AND state IN ('queued','retry') AND due<=now() ORDER BY due,id")
        .bind(VERSION).fetch_all(&app.db).await?;
    for (job, source, list) in jobs {
        if let Some(id) = source {
            if !sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE c.id=$1 AND c.mode<>'direct')").bind(id).fetch_one(&app.db).await? {
                finish(app,job,true).await?;
                continue;
            }
            if let Err(e) = run(app.clone(), id, false).await {
                tracing::warn!(event = "catalog_upgrade_deferred", status = e.0);
            }
        } else if let Some(list) = list {
            sqlx::query("UPDATE catalog_jobs SET state='running' WHERE id=$1")
                .bind(job)
                .execute(&app.db)
                .await?;
            let result = crate::playlists::convert_personal(app, list).await;
            finish(app, job, result.is_ok()).await?;
        }
    }
    Ok(())
}

// Prepare stable keys in short transactions before taking any profile lock.
// An edit or a restore invalidates the cursor. A failed provider read does not.
pub(super) async fn prepare(app: &Shared, service: &Service, t: &Target) -> ApiResult<()> {
    use sha2::{Digest, Sha256};
    let (Some(id), Some(revision), None) = (t.id, t.revision, t.generation) else {
        return Ok(());
    };
    let _guard = app.imports.bulk().await;
    // A restored database can still have the estimates of an empty table.
    // Refresh just the lookup columns before the first legacy conversion.
    if app.imports.mapped.load(Relaxed) == 0
        && sqlx::query_scalar::<_, bool>(
            "SELECT EXISTS(SELECT FROM playlist_items WHERE playlist=$1)",
        )
        .bind(id)
        .fetch_one(&app.db)
        .await?
    {
        sqlx::query("ANALYZE playlist_items(playlist,media,kind,series),media(id),playlist_shows(playlist,series)")
            .execute(&app.db).await?;
    }
    sqlx::query("DELETE FROM catalog_checkpoint WHERE playlist=$1 AND revision<>$2")
        .bind(id)
        .bind(revision)
        .execute(&app.db)
        .await?;
    sqlx::query(
        "INSERT INTO catalog_checkpoint(playlist,revision) VALUES($1,$2) ON CONFLICT DO NOTHING",
    )
    .bind(id)
    .bind(revision)
    .execute(&app.db)
    .await?;
    loop {
        let (cursor, done) = sqlx::query_as::<_, (i32, bool)>(
            "SELECT last_media,complete FROM catalog_checkpoint WHERE playlist=$1 AND revision=$2",
        )
        .bind(id)
        .bind(revision)
        .fetch_optional(&app.db)
        .await?
        .ok_or(UNAVAILABLE)?;
        if done {
            break;
        }
        let rows = sqlx::query_as::<_, (i32, String)>(
            "SELECT i.media, (SELECT address FROM media m WHERE m.id=i.media) AS address
          FROM playlist_items i WHERE i.playlist=$1 AND i.media>$2 AND i.kind IN ('vod','episode')
          AND (i.series IS NULL OR NOT EXISTS(SELECT FROM playlist_shows s WHERE s.playlist=$1 AND s.series=i.series OFFSET 0))
          ORDER BY i.media LIMIT 4096",
        )
        .bind(id)
        .bind(cursor)
        .fetch_all(&app.db)
        .await?;
        let mut keys = Vec::with_capacity(rows.len());
        let mut ids = Vec::with_capacity(rows.len());
        for (media, sealed) in rows {
            ids.push(media);
            keys.push(
                Sha256::digest(format!("0|{}|{}", service.id, app.vault.open(&sealed)?)).to_vec(),
            );
        }
        let last = ids.last().copied().unwrap_or(cursor);
        let mut db = app.db.begin().await?;
        sqlx::query("UPDATE catalog_checkpoint SET complete=$3,last_media=$4,mapped=mapped+$6 WHERE playlist=$1 AND revision=$2 AND last_media=$5
           AND EXISTS(SELECT FROM playlists WHERE id=$1 AND revision=$2 AND generation IS NULL) RETURNING playlist")
            .bind(id).bind(revision).bind(ids.len()<4096).bind(last).bind(cursor).bind(ids.len() as i64).fetch_optional(&mut *db).await?.ok_or(UNAVAILABLE)?;
        // One row and one cascading foreign key per committed batch,
        // independent of the number of entries in the installation.
        if let Some(first) = ids.first() {
            sqlx::query("INSERT INTO catalog_prior VALUES($1,$2,$3,$4)")
                .bind(id)
                .bind(first)
                .bind(&ids)
                .bind(keys)
                .execute(&mut *db)
                .await?;
        }
        db.commit().await?;
        app.imports.mapped.fetch_add(ids.len() as u64, Relaxed);
        app.imports.pace(app).await;
    }
    Ok(())
}
