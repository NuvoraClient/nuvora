//! The startup inventory is fixed once per release. Restarting an interrupted
//! deployment resumes pending work, without re-enrolling newly added sources.
use super::*;
pub(crate) const VERSION: &str = env!("CARGO_PKG_VERSION");

pub async fn register(app: &Shared) -> anyhow::Result<()> {
    let mut db = app.db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(779319)")
        .execute(&mut *db)
        .await?;
    // A single server owns the installation. No refresh can outlive the
    // process, but an upstream failure must retain its backoff.
    sqlx::query("UPDATE connections SET lease=NULL WHERE lease IS NOT NULL AND last_error IS NULL")
        .execute(&mut *db)
        .await?;
    sqlx::query("UPDATE catalog_jobs SET state='queued',due=now(),phase=NULL,started=NULL WHERE state='running'")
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
    sqlx::query("UPDATE catalog_jobs SET finished=now(),phase=NULL,state=CASE WHEN $2 THEN 'done' WHEN requested OR attempts>=3 THEN 'failed' ELSE 'retry' END,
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
        if let Some(result) = claim(app.clone(), id, job, &state, manual).await? {
            return result;
        }
        if !manual {
            return Err(Error(409, "Refresh pending"));
        }
        waited = true;
    }
}

pub(super) async fn claim(
    app: Shared,
    id: i32,
    job: i64,
    state: &str,
    manual: bool,
) -> ApiResult<Option<ApiResult>> {
    let changed=sqlx::query("UPDATE catalog_jobs SET state='running',started=clock_timestamp(),finished=NULL,phase='Connecting',processed=0,downloaded=0,expected=NULL WHERE id=$1 AND state=$2 AND ($3 OR due<=now())")
        .bind(job).bind(state).bind(manual).execute(&app.db).await?.rows_affected();
    if changed == 0 {
        return Ok(None);
    }
    let result = tokio::spawn(async move {
        let result = progress::tracked(app.clone(), id, job).await;
        finish(&app, job, result.is_ok()).await?;
        result
    })
    .await
    .map_err(|_| INTERNAL)?;
    Ok(Some(result))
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
            let current = sqlx::query_scalar::<_, String>(
                "SELECT state FROM catalog_jobs WHERE id=$1 AND state IN ('queued','retry')",
            )
            .bind(job)
            .fetch_optional(&app.db)
            .await?;
            let Some(state) = current else { continue };
            if let Some(Err(e)) = claim(app.clone(), id, job, &state, false).await? {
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
