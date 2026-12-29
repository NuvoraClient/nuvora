use crate::{Shared, api::*, security::token};
use axum::{
    body::Body as StreamBody,
    extract::{Path, State},
    http::{HeaderMap, Response},
    routing::get,
};
use futures_util::StreamExt;
use lru::LruCache;
use nuvora_providers::share::Share;
use serde_json::Value;
use std::{
    num::NonZeroUsize,
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::time::{interval, timeout};

const UNAVAILABLE: Error = Error(404, "Stream unavailable");
const FAILED: Error = Error(502, "Provider stream unavailable");
pub fn register(r: &mut Routes) {
    r.add("/api/relay/{token}/{file}", "get", get(read));
}
pub struct Provider {
    pub kind: String,
    pub endpoint: Value,
    pub lan: bool,
}
struct Grant {
    slot: i32,
    provider: Arc<Provider>,
    link: String,
}
pub struct Grants(Mutex<LruCache<String, Arc<Grant>>>);
impl Default for Grants {
    fn default() -> Self {
        Self(Mutex::new(LruCache::new(NonZeroUsize::new(32768).unwrap())))
    }
}
pub fn issue(app: &Shared, slot: i32, provider: Arc<Provider>, link: &str) -> ApiResult<String> {
    let origin = app
        .origin
        .as_ref()
        .ok_or(Error(503, "Configure NUVORA_ORIGIN before proxy playback"))?;
    if provider.kind != "smb" || !link.starts_with("https://smb.invalid/") {
        return Err(FAILED);
    }
    let key = token();
    let ext = link
        .rsplit('.')
        .next()
        .filter(|s| s.len() <= 6 && s.bytes().all(|c| c.is_ascii_alphanumeric()))
        .unwrap_or("bin");
    let result = format!("{origin}api/relay/{key}/stream.{ext}");
    app.grants.0.lock().map_err(|_| INTERNAL)?.put(
        key,
        Arc::new(Grant {
            slot,
            provider,
            link: link.to_owned(),
        }),
    );
    Ok(result)
}
async fn live(app: &Shared, slot: i32) -> ApiResult<()> {
    sqlx::query("SELECT 1 FROM playbacks p JOIN sessions s ON p.device=s.id
        JOIN accounts a ON a.id=s.account JOIN profile_access x ON x.account=a.id AND x.profile=s.profile
        JOIN profile_connections pc ON pc.profile=x.profile AND pc.connection=p.connection
        WHERE p.id=$1 AND NOT p.paused AND NOT a.disabled AND pc.enabled AND p.expires>now() AND s.expires>now()")
        .bind(slot).fetch_optional(&app.db).await?.ok_or(UNAVAILABLE)?;
    Ok(())
}
async fn read(
    State(app): State<Shared>,
    Path((key, _)): Path<(String, String)>,
    h: HeaderMap,
) -> ApiResult {
    let grant = app
        .grants
        .0
        .lock()
        .map_err(|_| INTERNAL)?
        .get(&key)
        .cloned()
        .ok_or(UNAVAILABLE)?;
    let slot = grant.slot;
    live(&app, slot).await?;
    let range = header(&h, "range");
    let (span, source) = timeout(Duration::from_secs(20), async {
        let share = Share::connect(&grant.provider.endpoint, grant.provider.lan).await?;
        share.read(&grant.link, range).await
    })
    .await
    .map_err(|_| FAILED)?
    .map_err(|_| FAILED)?;
    let length = span.stop.saturating_sub(span.start);
    let mut response = Response::builder()
        .header("content-type", "application/octet-stream")
        .header("accept-ranges", "bytes")
        .header("content-length", length);
    if length == 0 {
        return response
            .status(416)
            .header("content-range", format!("bytes */{}", span.size))
            .body(StreamBody::empty())
            .map_err(|_| INTERNAL);
    }
    if range.is_some() {
        response = response.status(206).header(
            "content-range",
            format!("bytes {}-{}/{}", span.start, span.stop - 1, span.size),
        );
    }
    let body = async_stream::stream! {
        let mut stream=std::pin::pin!(source);
        let mut tick=interval(Duration::from_secs(4));
        loop{
            tokio::select!{
                biased;
                _=tick.tick()=>if live(&app,slot).await.is_err(){yield Err(std::io::Error::other("Playback stopped"));break;},
                item=stream.next()=>match item{
                    Some(Ok(chunk))=>yield Ok(chunk),
                    Some(Err(_))=>{yield Err(std::io::Error::other("Stream interrupted"));break;},
                    None=>break
                }
            }
        }
    };
    response
        .body(StreamBody::from_stream(body))
        .map_err(|_| INTERNAL)
}
