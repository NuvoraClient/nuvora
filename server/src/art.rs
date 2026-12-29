use crate::{Shared, api::*, auth::access, connections::decrypt, security::token};
use axum::{
    body::Body as BytesBody,
    extract::{Path, State},
    http::{HeaderMap, Response},
    routing::get,
};
use lru::LruCache;
use nuvora_providers::transport::{Provider, bounded};
use std::{
    num::NonZeroUsize,
    sync::Mutex,
    time::{Duration, Instant},
};
const MISSING: Error = Error(404, "Artwork unavailable");
pub fn register(r: &mut Routes) {
    r.add("/api/provider-art/{key}", "get", get(read));
}
#[derive(Clone)]
struct Ticket {
    device: String,
    list: i32,
    url: String,
    expires: Instant,
}
pub struct Tickets(Mutex<LruCache<String, Ticket>>);
impl Default for Tickets {
    fn default() -> Self {
        Self(Mutex::new(LruCache::new(NonZeroUsize::new(16384).unwrap())))
    }
}
pub fn issue(app: &Shared, h: &HeaderMap, list: i32, cipher: &str) -> ApiResult<Option<String>> {
    let value = app.vault.open(cipher)?;
    if let Some(url) = value.strip_prefix("logo:") {
        return Ok(Some(url.into()));
    }
    let (Some(origin), Some(url)) = (&app.origin, value.strip_prefix("managed-art:")) else {
        return Ok(None);
    };
    let key = token();
    app.art.0.lock().map_err(|_| INTERNAL)?.put(
        key.clone(),
        Ticket {
            device: access(h),
            list,
            url: url.into(),
            expires: Instant::now() + Duration::from_secs(600),
        },
    );
    Ok(Some(format!("{origin}api/provider-art/{key}")))
}
async fn read(State(app): State<Shared>, Path(key): Path<String>) -> ApiResult {
    let ticket = app
        .art
        .0
        .lock()
        .map_err(|_| INTERNAL)?
        .get(&key)
        .filter(|t| t.expires > Instant::now())
        .cloned()
        .ok_or(MISSING)?;
    let (kind,lan,secret)=sqlx::query_as::<_,(String,bool,String)>("SELECT c.kind,c.lan,c.secret FROM playlists p JOIN connections c ON c.id=p.connection
        JOIN profile_connections pc ON pc.profile=p.owner AND pc.connection=p.connection
        JOIN sessions s ON s.profile=p.owner JOIN profile_access a ON a.profile=s.profile AND a.account=s.account
        JOIN accounts u ON u.id=s.account WHERE s.digest=$1 AND s.expires>now() AND p.id=$2
        AND p.enabled AND pc.enabled AND NOT u.disabled AND c.mode<>'direct'").bind(ticket.device).bind(ticket.list).fetch_optional(&app.db).await?.ok_or(MISSING)?;
    let provider = Provider {
        media: None,
        kind,
        lan,
        endpoint: decrypt(&app, &secret)?,
    };
    tokio::time::timeout(Duration::from_secs(8), async {
        let res = provider.get(&ticket.url, None).await.map_err(|_| MISSING)?;
        let mime = res
            .headers()
            .get("content-type")
            .and_then(|h| h.to_str().ok())
            .unwrap_or("")
            .split(';')
            .next()
            .unwrap_or("")
            .to_ascii_lowercase();
        if !matches!(
            mime.as_str(),
            "image/jpeg" | "image/png" | "image/webp" | "image/avif" | "image/gif"
        ) {
            return Err(MISSING);
        }
        let data = bounded(res, 2 << 20).await.map_err(|_| MISSING)?;
        Response::builder()
            .header("content-type", mime)
            .header("cache-control", "private, max-age=300")
            .header("x-content-type-options", "nosniff")
            .body(BytesBody::from(data))
            .map_err(|_| INTERNAL)
    })
    .await
    .map_err(|_| MISSING)?
}
