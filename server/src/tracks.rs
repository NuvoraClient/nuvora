use crate::{Shared, api::*, auth::scoped, connections::decrypt};
use axum::{
    Json,
    extract::{Path, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::get,
};
use nuvora_providers::{tracks, transport::Provider};
use serde_json::Value;
use sqlx::Row;
use std::time::Duration;
pub fn register(r: &mut Routes) {
    r.add("/api/media/{id}/tracks", "get", get(read));
}
fn provider(app: &Shared, row: &sqlx::postgres::PgRow) -> ApiResult<Provider> {
    Ok(Provider {
        media: None,
        kind: row.try_get("kind")?,
        lan: row.try_get("lan")?,
        endpoint: decrypt(app, row.try_get("secret")?)?,
    })
}
async fn read(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    if id <= 0 {
        return Err(INVALID);
    }
    if app.compact_reads {
        sqlx::query("SELECT catalog_pin($1,$2)")
            .bind(owner)
            .bind(id)
            .execute(&app.db)
            .await?;
    }
    let row = sqlx::query(include_str!("sql/tracks.sql"))
        .bind(owner)
        .bind(id)
        .fetch_optional(&app.db)
        .await?
        .ok_or(Error(404, "Media unavailable"))?;
    let mut reference = None;
    let provider = provider(&app, &row)?;
    if provider.kind == "xtream"
        && let Some(series) = row.try_get::<Option<String>, _>("series")?
    {
        reference = sqlx::query_scalar::<_, String>(
            "SELECT ref FROM playlist_shows WHERE playlist=$1 AND series=$2",
        )
        .bind(row.try_get::<i32, _>("playlist")?)
        .bind(series)
        .fetch_optional(&app.db)
        .await?;
    }
    let bad = || Error(502, "Track information unavailable");
    let raw = app.vault.open(row.try_get("address")?).map_err(|_| bad())?;
    let address = if raw.starts_with('{') {
        serde_json::from_str::<Value>(&raw).map_err(|_| bad())?["url"]
            .as_str()
            .ok_or_else(bad)?
            .to_owned()
    } else {
        raw
    };
    let info = tokio::time::timeout(
        Duration::from_millis(4500),
        tracks::read(
            &provider,
            &address,
            row.try_get::<Option<&str>, _>("provider")?
                .unwrap_or_default(),
            reference.as_deref(),
        ),
    )
    .await
    .map_err(|_| bad())?
    .map_err(|_| bad())?;
    Ok(([("cache-control", "private, no-store")], Json(info)).into_response())
}
pub fn report(app: Shared, owner: i32, id: i32, seconds: f64, watched: bool, revision: i32) {
    static LIMIT: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(16);
    let Ok(permit) = LIMIT.try_acquire() else {
        return;
    };
    tokio::spawn(async move {
        let _permit = permit;
        let _ = tokio::time::timeout(Duration::from_secs(6), async {
            let Some(row) = sqlx::query(include_str!("sql/report-progress.sql"))
                .bind(id)
                .bind(owner)
                .bind(revision)
                .fetch_optional(&app.db)
                .await?
            else {
                return Ok::<(), Error>(());
            };
            let p = provider(&app, &row)?;
            let address = app.vault.open(row.try_get("address")?)?;
            let _ = tracks::report(
                &p,
                &address,
                row.try_get::<Option<&str>, _>("provider")?
                    .unwrap_or_default(),
                row.try_get::<Option<i32>, _>("duration")?
                    .unwrap_or_default(),
                seconds,
                watched,
            )
            .await;
            Ok(())
        })
        .await;
    });
}
