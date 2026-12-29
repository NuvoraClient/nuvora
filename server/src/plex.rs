use crate::{
    Shared,
    api::*,
    auth::{access, admin, scoped},
};
use axum::{
    Json,
    extract::{MatchedPath, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::post,
};
use nuvora_providers::transport::Provider;
use serde_json::{Value, json};
use std::sync::LazyLock;

const STALE: Error = Error(409, "Restart Plex sign-in for this session.");
const START: Error = Error(502, "Could not start Plex sign-in. Try again.");
const LOAD: Error = Error(
    502,
    "Could not load Plex servers. Check approval and try again.",
);
pub fn register(r: &mut Routes) {
    for base in ["/api/admin/connections", "/api/connections"] {
        r.add(&format!("{base}/plex/link"), "post", post(link));
        r.add(&format!("{base}/plex/servers"), "post", post(servers));
    }
}
fn scope(h: &HeaderMap, global: bool, owner: i32) -> String {
    format!("{}/{global}/{owner}", access(h))
}
async fn authorize(app: &Shared, h: &HeaderMap, path: MatchedPath) -> ApiResult<String> {
    let global = path.as_str().starts_with("/api/admin/");
    let owner = if global {
        admin(app, h).await?
    } else {
        let (id, user) = scoped(app, h).await?;
        if user["canImport"] != true {
            return Err(Error(403, "Manage sources permission required"));
        }
        id
    };
    Ok(scope(h, global, owner))
}
fn now() -> i64 {
    chrono::Utc::now().timestamp_millis()
}
fn open(app: &Shared, ticket: &str, scope: &str, purpose: &str) -> ApiResult<Value> {
    let v: Value =
        serde_json::from_str(&app.vault.open(ticket).map_err(|_| STALE)?).map_err(|_| STALE)?;
    if v["purpose"] != purpose
        || v["scope"] != scope
        || v["until"].as_i64().is_none_or(|t| t <= now())
    {
        return Err(STALE);
    }
    Ok(v)
}
pub fn selection(
    app: &Shared,
    h: &HeaderMap,
    global: bool,
    id: i32,
    ticket: &str,
) -> ApiResult<Value> {
    let v = open(app, ticket, &scope(h, global, id), "plex-server")?;
    if !nuvora_providers::valid_endpoint(&v["endpoint"]) {
        return Err(STALE);
    }
    Ok(v["endpoint"].clone())
}
fn client() -> Provider {
    Provider {
        media: None,
        kind: "plex".into(),
        lan: false,
        endpoint: json!({"url":"https://plex.tv"}),
    }
}
fn headers(device: &str) -> ApiResult<HeaderMap> {
    let mut h = HeaderMap::new();
    for (k, v) in [
        ("x-plex-product", "Nuvora"),
        ("x-plex-client-identifier", device),
        ("x-plex-version", "1.0"),
        ("x-plex-platform", "Server"),
    ] {
        h.insert(k, v.parse().map_err(|_| STALE)?);
    }
    Ok(h)
}
fn credential(v: &Value) -> Option<&str> {
    static TOKEN: LazyLock<regex::Regex> =
        LazyLock::new(|| regex::Regex::new(r"^[A-Za-z0-9._~+=/-]{1,2048}$").unwrap());
    v.as_str().filter(|s| TOKEN.is_match(s))
}
async fn link(State(app): State<Shared>, h: HeaderMap, path: MatchedPath) -> ApiResult {
    let scope = authorize(&app, &h, path).await?;
    let device = uuid::Uuid::new_v4().simple().to_string();
    let mut headers = headers(&device)?;
    headers.insert(
        "content-type",
        "application/x-www-form-urlencoded".parse().unwrap(),
    );
    let data = client()
        .api("/api/v2/pins?strong=false", headers, Some(String::new()))
        .await
        .map_err(|_| START)?;
    let id = data["id"]
        .as_u64()
        .or_else(|| data["id"].as_str()?.parse().ok())
        .filter(|v| *v > 0 && *v <= 9007199254740991)
        .ok_or(START)?;
    let code = data["code"]
        .as_str()
        .filter(|s| (4..=12).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_alphanumeric()))
        .ok_or(START)?;
    let ttl = data
        .get("expiresIn")
        .map_or(Some(300.), Value::as_f64)
        .filter(|v| *v > 0.)
        .ok_or(START)?
        .min(300.);
    let ticket=app.vault.seal(&json!({"device":device,"id":id,"until":now()+(1000.*ttl) as i64,"scope":scope,"purpose":"plex-pin"}).to_string())?;
    Ok(Json(json!({"code":code,"ticket":ticket})).into_response())
}
async fn servers(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Body(v): Body<Value>,
) -> ApiResult {
    let scope = authorize(&app, &h, path).await?;
    let data = open(
        &app,
        v["ticket"]
            .as_str()
            .filter(|s| s.len() <= 4096)
            .ok_or(STALE)?,
        &scope,
        "plex-pin",
    )?;
    let id = data["id"].as_u64().filter(|v| *v > 0).ok_or(STALE)?;
    let device = data["device"].as_str().ok_or(STALE)?;
    let mut headers = headers(device)?;
    let auth = client()
        .api(&format!("/api/v2/pins/{id}"), headers.clone(), None)
        .await
        .map_err(|_| LOAD)?;
    if auth["authToken"].is_null() {
        return Ok(Json(json!({"pending":true,"servers":[]})).into_response());
    }
    headers.insert(
        "x-plex-token",
        credential(&auth["authToken"])
            .ok_or(LOAD)?
            .parse()
            .map_err(|_| LOAD)?,
    );
    let data = client()
        .api(
            "/api/v2/resources?includeHttps=1&includeRelay=0",
            headers,
            None,
        )
        .await
        .map_err(|_| LOAD)?;
    let mut servers = vec![];
    for server in data.as_array().filter(|a| a.len() <= 1000).ok_or(LOAD)? {
        if !server["provides"]
            .as_str()
            .is_some_and(|s| s.split(',').any(|s| s == "server"))
        {
            continue;
        }
        let (Some(name), Some(key), Some(addresses)) = (
            server["name"]
                .as_str()
                .filter(|s| (1..=256).contains(&s.encode_utf16().count())),
            credential(&server["accessToken"]),
            server["connections"].as_array(),
        ) else {
            continue;
        };
        for addr in addresses {
            let Some(target) = addr["uri"].as_str().and_then(nuvora_iptv::direct) else {
                continue;
            };
            if target.scheme() != "https"
                || target.path() != "/"
                || target.query().is_some()
                || target.fragment().is_some()
                || addr["relay"] == true
            {
                continue;
            }
            let endpoint =
                json!({"url":target.origin().ascii_serialization(),"key":key,"device":device});
            let selection=app.vault.seal(&json!({"purpose":"plex-server","scope":scope,"endpoint":endpoint,"until":now()+600000}).to_string())?;
            servers.push(json!({"name":name,"host":&target[url::Position::BeforeHost..url::Position::AfterPort],"local":addr["local"]==true,"selection":selection}));
            if servers.len() == 64 {
                break;
            }
        }
        if servers.len() == 64 {
            break;
        }
    }
    Ok(Json(json!({"pending":false,"servers":servers})).into_response())
}
