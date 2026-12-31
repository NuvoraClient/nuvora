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
pub use nuvora_providers::transport::Provider;
use nuvora_providers::{
    manifests::{self, MARKER},
    transport::bounded,
};
use std::collections::{HashMap, HashSet};
struct Grant {
    issued: std::time::Instant,
    slot: i32,
    provider: Arc<Provider>,
    link: String,
}
struct Cache {
    links: LruCache<String, Arc<Grant>>,
    keys: HashMap<(i32, String), String>,
}
pub struct Grants(Mutex<Cache>);
impl Default for Grants {
    fn default() -> Self {
        Self(Mutex::new(Cache {
            links: LruCache::new(NonZeroUsize::new(32768).unwrap()),
            keys: HashMap::new(),
        }))
    }
}
pub async fn sweep(app: Shared) {
    loop {
        tokio::time::sleep(Duration::from_secs(30)).await;
        let cutoff = std::time::Instant::now() - Duration::from_secs(5);
        let slots = sqlx::query_scalar::<_, i32>(
            "SELECT id FROM playbacks WHERE connection IS NOT NULL AND expires>now()",
        )
        .fetch_all(&app.db)
        .await;
        app.grants.prune(slots, cutoff);
    }
}
impl Grants {
    fn prune(&self, result: Result<Vec<i32>, sqlx::Error>, cutoff: std::time::Instant) {
        // No snapshot means no evidence that a reservation has ended.
        let Ok(slots) = result else { return };
        let slots: HashSet<_> = slots.into_iter().collect();
        if let Ok(mut cache) = self.0.lock() {
            let stale = cache
                .links
                .iter()
                .filter(|(_, g)| g.issued < cutoff && !slots.contains(&g.slot))
                .map(|(k, _)| k.clone())
                .collect::<Vec<_>>();
            for key in stale {
                if let Some(g) = cache.links.pop(&key) {
                    cache.keys.remove(&(g.slot, g.link.clone()));
                }
            }
        }
    }
}
pub fn issue(app: &Shared, slot: i32, provider: Arc<Provider>, link: &str) -> ApiResult<String> {
    let origin = app
        .origin
        .as_ref()
        .ok_or(Error(503, "Configure NUVORA_ORIGIN before proxy playback"))?;
    let target = if provider.kind == "smb" {
        if !link.starts_with("https://smb.invalid/") {
            return Err(FAILED);
        }
        url::Url::parse(link).map_err(|_| FAILED)?
    } else {
        provider.address(link).map_err(|_| FAILED)?.0
    };
    let ext = target
        .path()
        .rsplit_once('.')
        .map(|(_, ext)| ext)
        .filter(|s| !s.is_empty() && s.len() <= 6 && s.bytes().all(|c| c.is_ascii_alphanumeric()))
        .unwrap_or("bin");
    let mut query = String::new();
    for (index, field) in MARKER.find_iter(link).enumerate() {
        if index >= 6 {
            return Err(UNAVAILABLE);
        }
        query.push(if index == 0 { '?' } else { '&' });
        query.push_str(&format!("p{index}={}", field.as_str()));
    }
    let identity = (slot, link.to_owned());
    let mut cache = app.grants.0.lock().map_err(|_| INTERNAL)?;
    let key = cache.keys.get(&identity).cloned().unwrap_or_else(token);
    if let Some((evicted, g)) = cache.links.push(
        key.clone(),
        Arc::new(Grant {
            issued: std::time::Instant::now(),
            slot,
            provider,
            link: link.to_owned(),
        }),
    ) && evicted != key
    {
        cache.keys.remove(&(g.slot, g.link.clone()));
    }
    cache.keys.insert(identity, key.clone());
    Ok(format!("{origin}api/relay/{key}/stream.{ext}{query}"))
}
pub async fn live(app: &Shared, slot: i32) -> ApiResult<()> {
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
    axum::extract::Query(params): axum::extract::Query<HashMap<String, String>>,
    h: HeaderMap,
) -> ApiResult {
    let grant = app
        .grants
        .0
        .lock()
        .map_err(|_| INTERNAL)?
        .links
        .get(&key)
        .cloned()
        .ok_or(UNAVAILABLE)?;
    let slot = grant.slot;
    live(&app, slot).await?;
    let range = header(&h, "range");
    if grant.provider.kind != "smb" {
        let mut link = String::new();
        let mut pos = 0;
        for (i, cap) in MARKER.captures_iter(&grant.link).enumerate() {
            let field = cap.get(0).unwrap();
            let v = params.get(&format!("p{i}")).ok_or(UNAVAILABLE)?;
            let ok = if &cap[1] == "RepresentationID" {
                (1..=80).contains(&v.len())
                    && v.bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b))
            } else {
                (1..=24).contains(&v.len()) && v.bytes().all(|b| b.is_ascii_digit())
            };
            if !ok {
                return Err(UNAVAILABLE);
            }
            link.push_str(&grant.link[pos..field.start()]);
            link.push_str(v);
            pos = field.end();
        }
        link.push_str(&grant.link[pos..]);
        let res = grant.provider.get(&link, range).await.map_err(|e| {
            crate::diagnostics::provider_error(&e);
            FAILED
        })?;
        let base = res.url().clone();
        let hint = grant
            .provider
            .media
            .as_ref()
            .filter(|v| v["origin"] == base.origin().ascii_serialization())
            .and_then(|v| v["contentType"].as_str());
        let mime = hint
            .or_else(|| {
                res.headers()
                    .get("content-type")
                    .and_then(|v| v.to_str().ok())
            })
            .unwrap_or("")
            .split(';')
            .next()
            .unwrap_or("")
            .to_ascii_lowercase();
        let path = base.path().to_ascii_lowercase();
        let hls = mime.contains("mpegurl") || path.ends_with(".m3u8");
        if hls || mime == "application/dash+xml" || path.ends_with(".mpd") {
            let input = String::from_utf8(bounded(res, 4 << 20).await.map_err(|_| FAILED)?)
                .map_err(|_| FAILED)?;
            live(&app, slot).await?;
            let child = if grant
                .provider
                .media
                .as_ref()
                .is_some_and(|h| h.get("contentType").is_some())
            {
                let mut child = (*grant.provider).clone();
                if let Some(h) = child.media.as_mut().and_then(|v| v.as_object_mut()) {
                    h.remove("contentType");
                }
                Arc::new(child)
            } else {
                grant.provider.clone()
            };
            let mut count = 0;
            let mut rewrite = |url: &url::Url| {
                count += 1;
                anyhow::ensure!(count <= 32768);
                issue(&app, slot, child.clone(), url.as_str())
                    .map_err(|_| anyhow::anyhow!("Invalid manifest URL"))
            };
            let output = if hls {
                manifests::hls(&input, &base, &mut rewrite)
            } else {
                manifests::dash(&input, &base, &mut rewrite)
            }
            .map_err(|_| FAILED)?;
            return Response::builder()
                .header(
                    "content-type",
                    if hls {
                        "application/vnd.apple.mpegurl"
                    } else {
                        "application/dash+xml"
                    },
                )
                .body(StreamBody::from(output))
                .map_err(|_| INTERNAL);
        }
        let mime = if mime.starts_with("audio/") || mime.starts_with("video/") || mime == "text/vtt"
        {
            &mime
        } else {
            "application/octet-stream"
        };
        let mut response = Response::builder()
            .status(res.status())
            .header("content-type", mime);
        for field in ["content-length", "content-range", "accept-ranges"] {
            if let Some(value) = res.headers().get(field) {
                response = response.header(field, value);
            }
        }
        return guarded(app, slot, response, res.bytes_stream());
    }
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
    guarded(app, slot, response, source)
}
fn guarded<T, E>(
    app: Shared,
    slot: i32,
    response: axum::http::response::Builder,
    source: impl futures_util::Stream<Item = Result<T, E>> + Send + 'static,
) -> ApiResult
where
    T: Into<axum::body::Bytes> + Send + 'static,
    E: Send + 'static,
{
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

#[test]
fn failed_sweep_preserves_links_until_confirmed_absent() {
    let grants = Grants::default();
    let grant = Arc::new(Grant {
        issued: std::time::Instant::now(),
        slot: 1,
        provider: Arc::new(Provider {
            media: None,
            kind: "xtream".into(),
            endpoint: serde_json::Value::Null,
            lan: false,
        }),
        link: "fixture".into(),
    });
    let cutoff = grant.issued + Duration::from_secs(1);
    {
        let mut cache = grants.0.lock().unwrap();
        cache.keys.insert((1, grant.link.clone()), "key".into());
        cache.links.put("key".into(), grant);
    }
    grants.prune(Err(sqlx::Error::PoolTimedOut), cutoff);
    assert_eq!(grants.0.lock().unwrap().links.len(), 1);
    grants.prune(Ok(vec![1]), cutoff);
    assert_eq!(grants.0.lock().unwrap().keys.len(), 1);
    grants.prune(Ok(vec![]), cutoff);
    let cache = grants.0.lock().unwrap();
    assert!(cache.keys.is_empty() && cache.links.is_empty());
}
