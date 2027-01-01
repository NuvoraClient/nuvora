use crate::Shared;
use axum::{
    Json, Router,
    extract::{ConnectInfo, FromRequest, MatchedPath, Request, State},
    http::{HeaderMap, HeaderValue, StatusCode},
    middleware::Next,
    response::{IntoResponse, Response},
    routing::MethodRouter,
};
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use std::{collections::HashMap, net::SocketAddr, sync::Mutex, time::Instant};

pub type ApiResult<T = Response> = Result<T, Error>;
#[derive(Debug)]
pub struct Error(pub u16, pub &'static str);
pub const INVALID: Error = Error(400, "Invalid request");
pub const SIGN_IN: Error = Error(401, "Sign in to continue");
pub const INDEXING: Error = Error(503, "Search indexing");
pub const INTERNAL: Error = Error(500, "Nuvora Server could not complete the request");
impl IntoResponse for Error {
    fn into_response(self) -> Response {
        if self.1 == INDEXING.1 {
            return (
                StatusCode::SERVICE_UNAVAILABLE,
                [("retry-after", "2"), ("x-nuvora-error", "SEARCH_INDEXING")],
                Json(json!({"error":self.1,"code":"SEARCH_INDEXING"})),
            )
                .into_response();
        }
        (
            StatusCode::from_u16(self.0).unwrap(),
            Json(json!({"error":self.1})),
        )
            .into_response()
    }
}
impl From<sqlx::Error> for Error {
    #[track_caller]
    fn from(e: sqlx::Error) -> Self {
        crate::diagnostics::database_error(&e);
        match e
            .as_database_error()
            .and_then(|error| error.code())
            .as_deref()
        {
            Some("57014") => Error(504, "Database query timed out"),
            Some("55P03") => Error(503, "Database is busy"),
            _ => INTERNAL,
        }
    }
}
pub struct Body<T>(pub T);
impl<T: DeserializeOwned, S: Send + Sync> FromRequest<S> for Body<T> {
    type Rejection = Error;
    async fn from_request(req: Request, state: &S) -> ApiResult<Self> {
        Json::<T>::from_request(req, state)
            .await
            .map(|Json(v)| Self(v))
            .map_err(|e| match e.status().as_u16() {
                413 | 415 => Error(e.status().as_u16(), "Invalid request"),
                _ => INVALID,
            })
    }
}
pub struct Routes {
    pub router: Router<Shared>,
    pub spec: Value,
    reference: Value,
}
impl Routes {
    pub fn new() -> Self {
        let mut spec: Value = serde_json::from_str(include_str!("openapi.json")).expect("OpenAPI");
        let reference = spec["paths"].take();
        spec["paths"] = json!({});
        spec["info"]["version"] = json!(env!("CARGO_PKG_VERSION"));
        Self {
            router: Router::new(),
            spec,
            reference,
        }
    }
    pub fn add(&mut self, path: &str, method: &str, handler: MethodRouter<Shared>) {
        let schema = &self.reference[path][method];
        assert!(!schema.is_null(), "Missing reference for {method} {path}");
        self.spec["paths"][path][method] = schema.clone();
        self.router = std::mem::take(&mut self.router).route(path, handler);
    }
}
#[derive(Default)]
pub struct Budgets(Mutex<HashMap<String, (Instant, u32)>>);
impl Budgets {
    pub fn reserve(&self, key: &str, max: u32) -> ApiResult<Instant> {
        let mut map = self.0.lock().map_err(|_| INTERNAL)?;
        let now = Instant::now();
        if map.len() >= 4096 {
            map.retain(|_, v| v.0.elapsed().as_secs() < 60);
            if map.len() >= 4096
                && !map.contains_key(key)
                && let Some(oldest) = map.iter().min_by_key(|(_, v)| v.0).map(|(k, _)| k.clone())
            {
                map.remove(&oldest);
            }
        }
        let window = map.entry(key.to_owned()).or_insert((now, 0));
        if window.0.elapsed().as_secs() >= 60 {
            *window = (now, 0)
        }
        if window.1 >= max {
            return Err(Error(429, "Too many attempts. Try again in a minute."));
        }
        window.1 += 1;
        Ok(window.0)
    }
    pub fn success(&self, key: &str, stamp: Instant) {
        if let Ok(mut map) = self.0.lock()
            && map.get(key).is_some_and(|w| w.0 == stamp)
        {
            map.remove(key);
        }
    }
}
pub fn header<'a>(headers: &'a HeaderMap, key: &str) -> Option<&'a str> {
    headers.get(key).map(|h| h.to_str().unwrap_or(""))
}
pub fn cookie<'a>(headers: &'a HeaderMap, key: &str) -> Option<&'a str> {
    headers
        .get_all("cookie")
        .iter()
        .filter_map(|v| v.to_str().ok())
        .flat_map(|s| s.split(';'))
        .filter_map(|p| p.trim().split_once('='))
        .find(|(k, _)| *k == key)
        .map(|(_, v)| v)
}
fn check(app: &Shared, req: &Request, peer: SocketAddr) -> Option<Response> {
    let h = req.headers();
    let route = req
        .extensions()
        .get::<MatchedPath>()
        .map_or("", |p| p.as_str());
    if route.starts_with("/api/")
        && !matches!(
            route,
            "/api/status" | "/api/logout" | "/api/refresh" | "/api/devices/version"
        )
        && !nuvora_core::compatible(
            header(h, "x-nuvora-client"),
            header(h, "user-agent").unwrap_or(""),
        )
    {
        let mut info = nuvora_core::compatibility();
        info["code"] = json!("CLIENT_UNSUPPORTED");
        info["error"] = json!("This client is incompatible with this server.");
        return Some(
            (
                StatusCode::CONFLICT,
                [("x-nuvora-error", "CLIENT_UNSUPPORTED")],
                Json(info),
            )
                .into_response(),
        );
    }
    let host = header(h, "host").unwrap_or("");
    let local = || {
        let (name, port) = host
            .split_once(':')
            .map_or((host, None), |(n, p)| (n, Some(p)));
        (matches!(name, "127.0.0.1" | "localhost") && port.is_none_or(|p| p.parse::<u16>().is_ok()))
            .then(|| format!("http://{host}"))
    };
    let expected = match &app.origin {
        None => local(),
        Some(o) if &o[url::Position::BeforeHost..url::Position::AfterPort] == host => {
            Some(o.origin().ascii_serialization())
        }
        Some(o)
            if o.scheme() == "http"
                && host.split_once(':').map(|s| s.1.parse::<u16>().ok()) == o.port().map(Some) =>
        {
            local()
        }
        _ => None,
    };
    if app.origin.is_none() && expected.is_none() {
        return Some(Error(403, "Unexpected host").into_response());
    }
    if matches!(route, "/api/sync/events" | "/api/watch-parties/events")
        && (req.uri().query().is_some()
            || expected.is_none()
            || header(h, "origin").is_some_and(|v| Some(v) != expected.as_deref()))
    {
        return Some(Error(403, "Invalid request origin").into_response());
    }
    if !matches!(req.method().as_str(), "GET" | "HEAD")
        && (header(h, "x-nuvora") != Some("1")
            || header(h, "origin").is_some_and(|v| Some(v) != expected.as_deref()))
    {
        return Some(Error(403, "Invalid request origin").into_response());
    }
    if route.is_empty() && req.uri().path().starts_with("/api/") {
        return Some(Error(404, "Not found").into_response());
    }
    let limit = match route {
        "/api/admin/connections/{id}/reveal" => 5,
        "/api/media/{id}/tracks" => 90,
        // A shared reverse proxy can carry preview and join for all seven guests.
        "/api/watch-parties/join" => 60,
        "/api/admin/connections/plex/link" | "/api/connections/plex/link" => 10,
        "/api/admin/connections/plex/servers" | "/api/connections/plex/servers" => 30,
        "/api/setup"
        | "/api/login"
        | "/api/refresh"
        | "/api/pairing"
        | "/api/pairing/preview"
        | "/api/pairing/redeem"
        | "/api/profiles/{id}/unlock"
        | "/api/users/{id}/password" => 10,
        _ => return None,
    };
    app.budgets
        .reserve(&format!("peer/{}/{route}", peer.ip()), limit)
        .err()
        .map(IntoResponse::into_response)
}
pub async fn guard(
    State(app): State<Shared>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    req: Request,
    next: Next,
) -> Response {
    let id = uuid::Uuid::new_v4().to_string();
    let route = req
        .extensions()
        .get::<MatchedPath>()
        .map(|p| p.as_str().to_owned())
        .unwrap_or_default();
    static HASHED: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
        regex::Regex::new(r"^/assets/[a-zA-Z0-9_-]+-[a-zA-Z0-9_-]{8}\.(js|css)(\.(br|gz))?$")
            .unwrap()
    });
    let immutable = HASHED.is_match(req.uri().path());
    let renew = cookie(req.headers(), "nuvora_refresh").is_some()
        && !matches!(
            route.as_str(),
            "/api/refresh" | "/api/login" | "/api/pairing/preview" | "/api/pairing/redeem"
        );
    let notify = crate::events::notification(&app, req.headers(), req.method().as_str(), &route);
    let start = Instant::now();
    let method = req.method().clone();
    let mut res = match check(&app, &req, peer) {
        Some(r) => r,
        None => crate::diagnostics::measure(app.slow_ms, &method, &route, &id, next.run(req)).await,
    };
    let status = res.status().as_u16();
    if status == 400
        && header(res.headers(), "content-type").is_some_and(|s| s.starts_with("text/plain"))
    {
        res = INVALID.into_response()
    }
    if status < 300
        && let Some(digest) = notify
    {
        crate::events::notify(&app, &digest, &route).await;
    }
    tracing::info!(
        event = "request",
        request_id = id,
        route,
        status,
        elapsed_ms = start.elapsed().as_millis() as u64
    );
    let h = res.headers_mut();
    if status == 401 && renew {
        h.insert("x-nuvora-renew", HeaderValue::from_static("1"));
    }
    h.insert("x-request-id", id.parse().unwrap());
    // ServeDir can return the original, gzip or Brotli representation of one URL.
    if route.is_empty() && matches!(status, 200 | 206 | 304) {
        h.append("vary", HeaderValue::from_static("Accept-Encoding"));
    }
    if immutable && matches!(status, 200 | 206 | 304) {
        h.insert(
            "cache-control",
            HeaderValue::from_static("public, max-age=31536000, immutable"),
        );
    } else if route.is_empty() && matches!(status, 200 | 206 | 304) {
        h.insert(
            "cache-control",
            HeaderValue::from_static("public, max-age=0"),
        );
    } else if !h.contains_key("cache-control") {
        h.insert("cache-control", HeaderValue::from_static("no-store"));
    }
    h.insert("referrer-policy", HeaderValue::from_static("no-referrer"));
    h.insert(
        "x-content-type-options",
        HeaderValue::from_static("nosniff"),
    );
    h.insert("content-security-policy",HeaderValue::from_static("default-src 'self'; frame-ancestors 'none'; media-src http: https: blob:; connect-src 'self' http: https:; worker-src 'self' blob:; style-src 'self' 'unsafe-inline'; base-uri 'none'"));
    res
}
pub fn optional<'de, D: serde::Deserializer<'de>, T: serde::Deserialize<'de>>(
    d: D,
) -> Result<Option<T>, D::Error> {
    T::deserialize(d).map(Some)
}
