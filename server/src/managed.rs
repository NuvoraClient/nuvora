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
use nuvora_providers::share::Share;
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
    let sql = if test {
        "SELECT * FROM connections WHERE id=$1"
    } else {
        "UPDATE connections SET lease=now()+interval '30 minutes',last_error=NULL WHERE id=$1 AND mode<>'direct' AND kind NOT IN ('addon','metadata','tvdb','imdb','omdb','fanart') AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) RETURNING *"
    };
    let row = sqlx::query(sql)
        .bind(id)
        .fetch_optional(&app.db)
        .await?
        .ok_or(if test {
            UNAVAILABLE
        } else {
            Error(409, "This connection is busy or uses device browsing")
        })?;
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
    let mut targets = vec![];
    let result = timeout(
        Duration::from_secs(600),
        refresh(&app, &h, &service, &mut targets),
    )
    .await
    .unwrap_or(Err(FAILED));
    let uploads: Vec<_> = targets.iter().map(|t| t.upload.clone()).collect();
    sqlx::query("DELETE FROM playlist_uploads WHERE token=ANY($1::text[])")
        .bind(&uploads)
        .execute(&app.db)
        .await?;
    if let Err(e) = result {
        sqlx::query("UPDATE connections SET lease=now()+interval '5 minutes',last_error='Refresh failed' WHERE id=$1 AND revision=$2").bind(id).bind(service.revision).execute(&app.db).await?;
        return Err(e);
    }
    let next = due(row
        .try_get::<Option<Value>, _>("refresh_schedule")?
        .as_ref())?;
    let guide = due(row.try_get::<Option<Value>, _>("guide_schedule")?.as_ref())?;
    sqlx::query("UPDATE connections SET lease=NULL,last_error=NULL,refreshed=now(),guided=now(),refresh_due=$3,guide_due=$4 WHERE id=$1 AND revision=$2").bind(id).bind(service.revision).bind(next).bind(guide).execute(&app.db).await?;
    Ok(Json(json!({"ok":true})).into_response())
}
async fn verify(service: &Service) -> ApiResult<()> {
    if service.kind == "smb" {
        let share = Share::connect(&service.endpoint, service.lan)
            .await
            .map_err(|_| CHECK)?;
        let mut stream = std::pin::pin!(share.files(true));
        while let Some(row) = stream.next().await {
            row.map_err(|_| CHECK)?;
        }
        return Ok(());
    }
    Err(CHECK)
}
async fn refresh(
    app: &Shared,
    h: &HeaderMap,
    service: &Service,
    targets: &mut Vec<Target>,
) -> ApiResult<()> {
    let rows=sqlx::query_as::<_,(i32,Option<i32>,Option<i32>)>("SELECT x.profile,p.id,p.revision FROM profile_connections x LEFT JOIN playlists p ON x.connection=p.connection AND p.owner=x.profile WHERE x.connection=$1 ORDER BY x.profile")
        .bind(service.id).fetch_all(&app.db).await?;
    if rows.is_empty() {
        return Err(Error(409, "Assign a profile first"));
    }
    for (owner, id, revision) in rows {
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
    let mut batches = targets
        .iter()
        .map(|target| {
            Batch::managed(
                app,
                h,
                target.owner,
                &target.upload,
                service.parts as u8,
                service.id,
                &service.kind,
            )
        })
        .collect::<Vec<_>>();
    if service.kind != "smb" {
        return Err(FAILED);
    }
    let share = Share::connect(&service.endpoint, service.lan)
        .await
        .map_err(|_| FAILED)?;
    let mut stream = std::pin::pin!(share.files(false));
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
