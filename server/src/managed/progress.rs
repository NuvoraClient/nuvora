//! One durable job per connection. Only counters and fixed phase names cross the API.
use super::*;
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicU64, Ordering::Relaxed},
};

struct Progress {
    download: Arc<feeds::Download>,
    processed: AtomicU64,
    phase: Mutex<&'static str>,
}
tokio::task_local! { static CURRENT: Arc<Progress>; }

pub(super) fn download() -> Arc<feeds::Download> {
    CURRENT.try_with(|p| p.download.clone()).unwrap_or_default()
}
pub(super) fn phase(value: &'static str) {
    let _ = CURRENT.try_with(|p| *p.phase.lock().unwrap() = value);
}
pub(super) fn batch(rows: &[Value]) {
    let _ = CURRENT.try_with(|p| p.processed.fetch_add(rows.len() as u64, Relaxed));
    phase(match rows.first().and_then(|r| r["kind"].as_str()) {
        Some("live") => "Reading channels",
        Some("vod") => "Reading movies",
        Some("episode" | "series") => "Reading series",
        _ => "Reading catalog",
    });
}
pub(super) fn publish(received: u64) {
    let _ = CURRENT.try_with(|p| p.processed.fetch_max(received, Relaxed));
    phase("Publishing library");
}

impl Progress {
    async fn save(&self, app: &Shared, job: i64) {
        let phase = *self.phase.lock().unwrap();
        let expected = self.download.expected.load(Relaxed) as i64;
        let known = expected > 0 && !self.download.unknown.load(Relaxed);
        if sqlx::query("UPDATE catalog_jobs SET phase=$2,processed=$3,downloaded=$4,expected=$5 WHERE id=$1 AND state='running'")
            .bind(job).bind(phase).bind(self.processed.load(Relaxed) as i64)
            .bind(self.download.bytes.load(Relaxed) as i64).bind(known.then_some(expected))
            .execute(&app.db).await.is_err() {
            tracing::warn!(event="refresh_progress_deferred");
        }
    }
}

pub(super) async fn tracked(app: Shared, id: i32, job: i64) -> ApiResult {
    let progress = Arc::new(Progress {
        download: Arc::default(),
        processed: AtomicU64::default(),
        phase: Mutex::new("Connecting"),
    });
    let work = CURRENT.scope(progress.clone(), execute(app.clone(), id, false, true));
    tokio::pin!(work);
    let mut interval = tokio::time::interval(Duration::from_secs(1));
    interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let result = loop {
        tokio::select! {
            result=&mut work=>break result,
            _=interval.tick()=>progress.save(&app,job).await
        }
    };
    progress.save(&app, job).await;
    // An error during setup can precede the regular release/backoff update.
    if result.as_ref().is_err_and(|error| error.0 != 409) {
        sqlx::query("UPDATE connections SET lease=NULL,last_error='Refresh failed' WHERE id=$1 AND lease IS NOT NULL AND last_error IS NULL")
            .bind(id).execute(&app.db).await?;
    }
    result
}

pub(super) async fn submit(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
) -> ApiResult {
    admin(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    let (direct,eligible,busy)=sqlx::query_as::<_,(bool,bool,bool)>("SELECT mode='direct',
        kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','smb','debrid','alldebrid','premiumize','torbox')
        AND EXISTS(SELECT FROM profile_connections WHERE connection=c.id),
        coalesce(lease>now() AND last_error IS NULL,false)
        FROM connections c WHERE id=$1 FOR UPDATE").bind(id).fetch_optional(&mut *tx).await?.ok_or(UNAVAILABLE)?;
    if direct {
        return Err(Error(409, "This connection refreshes on the device"));
    }
    if !eligible {
        return Err(Error(
            409,
            "Assign a library connection to a profile before refreshing",
        ));
    }
    let job = if busy {
        None
    } else {
        sqlx::query_scalar::<_,i64>("INSERT INTO catalog_jobs(version,connection,requested) VALUES($1,$2,true)
            ON CONFLICT(version,connection) DO UPDATE SET state='queued',requested=true,phase=NULL,finished=NULL,started=NULL,downloaded=0,processed=0,expected=NULL,attempts=0,due=now()
            WHERE catalog_jobs.state IN ('retry','failed','done') RETURNING id")
            .bind(upgrade::VERSION).bind(id).fetch_optional(&mut *tx).await?
    };
    tx.commit().await?;
    if let Some(job) = job {
        tokio::spawn(async move {
            if upgrade::claim(app, id, job, "queued", false).await.is_err() {
                tracing::warn!(event = "refresh_start_deferred");
            }
        });
    }
    Ok((
        axum::http::StatusCode::ACCEPTED,
        Json(json!({"connection":id,"joined":job.is_none()})),
    )
        .into_response())
}

pub(super) async fn list(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let jobs=sqlx::query_scalar::<_,Value>("WITH activity AS (
        SELECT c.id,c.label,c.last_error,c.refreshed,j.state,j.phase,j.processed,j.downloaded,j.expected,j.started,j.finished,
          coalesce(c.lease>now() AND c.last_error IS NULL AND j.state IS DISTINCT FROM 'running',false) AS scheduled,
          EXISTS(SELECT FROM catalog_index_jobs i JOIN catalog_generations g ON g.id=i.generation WHERE g.connection=c.id) AS indexing
        FROM connections c LEFT JOIN catalog_jobs j ON j.connection=c.id AND j.version=$1
        WHERE c.mode<>'direct')
        SELECT jsonb_build_object('connection',id,'label',label,
          'state',CASE WHEN scheduled THEN 'running' WHEN state IN ('queued','running','retry') THEN state
              WHEN last_error IS NOT NULL THEN 'failed' WHEN indexing THEN 'indexing'
              WHEN state='failed' AND (refreshed IS NULL OR refreshed<finished) THEN 'failed' ELSE 'done' END,
          'phase',CASE WHEN scheduled THEN 'Refreshing library' ELSE phase END,
          'processed',CASE WHEN scheduled THEN 0 ELSE processed END,
          'downloaded',CASE WHEN scheduled THEN 0 ELSE downloaded END,'expected',expected,
          'elapsedMs',CASE WHEN NOT scheduled THEN extract(epoch FROM (coalesce(finished,clock_timestamp())-started))*1000 END,
          'error',last_error)
        FROM activity WHERE scheduled OR indexing OR state IN ('queued','running','retry','failed') OR started IS NOT NULL
        ORDER BY started DESC NULLS FIRST,id")
        .bind(upgrade::VERSION).fetch_all(&app.db).await?;
    Ok(Json(jobs).into_response())
}
