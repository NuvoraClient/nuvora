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
// The playlist belongs to one profile. A refresh or a connection edit
// creates a different key even when the address is reused.
#[derive(Clone, Eq, PartialEq, Hash)]
pub struct TrackKey {
    pub playlist: i32,
    pub version: i32,
    pub revision: i32,
    pub fingerprint: String,
}
async fn read(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    if id <= 0 {
        return Err(INVALID);
    }
    let row = crate::catalog::interactive(&app, async |conn| {
        sqlx::query(include_str!("sql/tracks.sql"))
            .bind(owner)
            .bind(id)
            .fetch_optional(conn)
            .await?
            .ok_or(Error(404, "Media unavailable"))
    })
    .await?;
    let key = TrackKey {
        playlist: row.try_get("playlist")?,
        version: row.try_get("version")?,
        revision: row.try_get("revision")?,
        fingerprint: row.try_get("fingerprint")?,
    };
    let info = app
        .lookups
        .tracks(owner, key, async || {
            let provider = provider(&app, &row)?;
            let reference: Option<String> = row.try_get("reference")?;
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
            tokio::time::timeout(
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
            .map_err(|_| bad())
        })
        .await?;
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
