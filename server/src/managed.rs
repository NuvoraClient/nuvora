use crate::{
    Shared,
    api::*,
    auth::{admin, scoped},
    connections::{decrypt, due},
    ingest::Batch,
    playlists::{self, Target},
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
    for base in ["/api/connections", "/api/admin/connections"] {
        for action in ["test", "refresh"] {
            r.add(&format!("{base}/{{id}}/{action}"), "post", post(run));
        }
    }
}
pub struct Service {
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
        if catalog_ok && matches!(e.0, 422 | 502) {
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
            kind: self.kind.clone(),
            endpoint: self.endpoint.clone(),
            lan: self.lan,
        }
    }
}
async fn verify(service: &Service) -> ApiResult<()> {
    feeds::verify(&service.provider()).await.map_err(|_| CHECK)
}
async fn refresh(
    app: &Shared,
    service: &Service,
    targets: &mut Vec<Target>,
    guides: &mut Vec<i32>,
    playlist: bool,
    guide: bool,
) -> ApiResult<()> {
    let rows=sqlx::query_as::<_,(i32,Option<i32>,Option<i32>)>("SELECT x.profile,p.id,p.revision FROM profile_connections x LEFT JOIN playlists p ON x.connection=p.connection AND p.owner=x.profile WHERE x.connection=$1 ORDER BY x.profile")
        .bind(service.id).fetch_all(&app.db).await?;
    if rows.is_empty() {
        return Err(Error(409, "Assign a profile first"));
    }
    for (owner, id, revision) in rows {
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
            owner,
            id,
            revision,
            upload,
        });
    }
    if targets.is_empty() {
        return Ok(());
    }
    let h = HeaderMap::new();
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
    let mut stream = feeds::files(&provider).await.map_err(|_| FAILED)?;
    while let Some(row) = stream.next().await {
        let row = row.map_err(|_| FAILED)?;
        for batch in &mut batches {
            batch.push(row.clone()).await?;
        }
    }
    for batch in batches {
        if batch.finish().await? == 0 {
            return Err(Error(422, "No titles found for the selected content types"));
        }
    }
    for target in targets.iter() {
        playlists::managed(app, service, target).await?;
    }
    Ok(())
}
