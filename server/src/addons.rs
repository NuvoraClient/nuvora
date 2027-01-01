use crate::{
    Shared,
    api::*,
    auth::{admin, scoped},
    connections::decrypt,
    direct::MISSING,
    security::digest,
};
use axum::{
    Json,
    extract::{Path, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{get, post},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use futures_util::StreamExt;
use nuvora_providers::{
    addon::*,
    transport::{Provider, bounded},
};
use regex::Regex;
use serde_json::{Value, json};
use sqlx::{PgConnection, Row};
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, LazyLock},
    time::{Duration, Instant},
};

const DENIED: Error = Error(404, "Addon resource unavailable");
const BAD: Error = Error(502, "Could not read the addon resource");
const CHECK: Error = Error(502, "Check your addon manifest and configuration");
pub fn register(r: &mut Routes) {
    r.add(
        "/api/admin/connections/inspect-addon",
        "post",
        post(inspect),
    );
    r.add("/api/admin/setting-sources/{id}", "get", get(features));
    r.add("/api/connections/{id}/addon", "post", post(resource));
    r.add("/api/connections/{id}/streams", "post", post(legacy));
}
type Cached = Arc<tokio::sync::OnceCell<Value>>;
#[derive(Default)]
pub struct Cache(std::sync::Mutex<HashMap<String, (Instant, Cached)>>);
async fn load(p: &Provider) -> ApiResult<Value> {
    let data = p
        .api(p.field("url"), Default::default(), None)
        .await
        .map_err(|_| CHECK)?;
    let info = manifest(p, &data).map_err(|_| CHECK)?;
    if info["behaviorHints"]["configurationRequired"] == true {
        return Err(Error(400, "Configure this addon with its publisher first"));
    }
    Ok(info)
}
async fn declaration(app: &Shared, id: i32, rev: i32, p: &Provider) -> ApiResult<Value> {
    let key = digest(&json!([id, rev, p.endpoint, p.lan]).to_string());
    let slot = {
        let mut cache = app.manifests.0.lock().map_err(|_| INTERNAL)?;
        cache.retain(|_, entry| entry.0.elapsed() < Duration::from_secs(60));
        if cache.len() >= 64 && !cache.contains_key(&key) {
            Cached::default()
        } else {
            cache
                .entry(key)
                .or_insert_with(|| (Instant::now(), Cached::default()))
                .1
                .clone()
        }
    };
    slot.get_or_try_init(|| load(p)).await.cloned()
}
async fn stored(app: &Shared, id: i32) -> ApiResult<(i32, Provider)> {
    let (revision, lan, cipher) = sqlx::query_as::<_, (i32, bool, String)>(
        "SELECT revision,lan,secret FROM connections WHERE id=$1 AND kind='addon'",
    )
    .bind(id)
    .fetch_optional(&app.db)
    .await?
    .ok_or(crate::connections::UNAVAILABLE)?;
    Ok((
        revision,
        Provider {
            kind: "addon".into(),
            lan,
            endpoint: decrypt(app, &cipher)?,
            media: None,
        },
    ))
}
async fn inspect(State(app): State<Shared>, h: HeaderMap, Body(v): Body<Value>) -> ApiResult {
    admin(&app, &h).await?;
    let missing = || Error(404, "Connection unavailable");
    let lan = v["lan"].as_bool().ok_or_else(missing)?;
    let existing = if let Some(id) = v.get("id") {
        Some(
            stored(
                &app,
                id.as_i64()
                    .and_then(|i| i32::try_from(i).ok())
                    .ok_or_else(missing)?,
            )
            .await?
            .1
            .endpoint,
        )
    } else {
        None
    };
    let endpoint = v
        .get("endpoint")
        .cloned()
        .or(existing)
        .filter(nuvora_providers::valid_endpoint)
        .ok_or_else(missing)?;
    let p = Provider {
        kind: "addon".into(),
        lan,
        endpoint,
        media: None,
    };
    if !p.root().is_ok_and(|u| u.path().ends_with("/manifest.json")) {
        return Err(missing());
    }
    let mut info = load(&p).await?;
    info["playlist"] = json!(!p.field("playlist").is_empty());
    Ok(Json(info).into_response())
}
async fn features(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    admin(&app, &h).await?;
    let (rev, p) = stored(&app, id).await?;
    let info = declaration(&app, id, rev, &p).await?;
    Ok(Json(json!({"meta":allowed(&info,"meta","movie",None)||allowed(&info,"meta","series",None),"movie":allowed(&info,"stream","movie",None),"series":allowed(&info,"stream","series",None)})).into_response())
}
pub struct Service {
    profile: i32,
    pub id: i32,
    revision: i32,
    disabled: Value,
    pub provider: Provider,
    pub mode: String,
    pub capacity: Option<i32>,
}
pub async fn assigned(
    app: &Shared,
    conn: &mut PgConnection,
    profile: i32,
    id: i32,
    lock: bool,
) -> ApiResult<Service> {
    let suffix = if lock { " FOR UPDATE OF c,x" } else { "" };
    let r=sqlx::query(&format!("SELECT c.*,(c.addon_disabled||x.addon_hidden) AS disabled FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.id=$2 AND c.kind='addon' AND (c.mode='full' OR c.expose){suffix}"))
        .bind(profile).bind(id).fetch_optional(conn).await?.ok_or(MISSING)?;
    Ok(Service {
        profile,
        id,
        revision: r.try_get("revision")?,
        disabled: r.try_get("disabled")?,
        provider: Provider {
            kind: "addon".into(),
            lan: r.try_get("lan")?,
            endpoint: decrypt(app, r.try_get("secret")?)?,
            media: None,
        },
        mode: r.try_get("mode")?,
        capacity: r.try_get("capacity")?,
    })
}
fn timestamp() -> i64 {
    chrono::Utc::now().timestamp_millis()
}
impl Service {
    fn permits(&self, feature: &str) -> bool {
        !contains(&self.disabled, feature)
    }
    fn ticket_valid(&self, v: &Value) -> bool {
        v["profile"] == self.profile
            && v["id"] == self.id
            && v["revision"] == self.revision
            && v["until"].as_i64().is_some_and(|t| t >= timestamp())
            && v["policy"].as_str().is_none_or(|p| self.permits(p))
    }
}
pub async fn selected(
    app: &Shared,
    conn: &mut PgConnection,
    owner: i32,
    input: Value,
) -> ApiResult<(Service, String)> {
    if input.as_object().is_none_or(|o| o.len() != 1) {
        return Err(MISSING);
    }
    let ticket = input["selection"]
        .as_str()
        .filter(|s| s.len() <= 65536)
        .ok_or(MISSING)?;
    let data = decrypt(app, ticket).map_err(|_| MISSING)?;
    let id = data["id"]
        .as_i64()
        .and_then(|v| i32::try_from(v).ok())
        .ok_or(MISSING)?;
    let mut service = assigned(app, conn, owner, id, true).await?;
    if !service.ticket_valid(&data)
        || data.get("capability").is_some_and(|c| {
            !matches!(c.as_str(), Some("movie" | "live" | "series"))
                || !service.permits(c.as_str().unwrap_or(""))
        })
    {
        return Err(MISSING);
    }
    let url = data["url"].as_str().ok_or(MISSING)?;
    let target = service.provider.address(url).map_err(|_| MISSING)?.0;
    if let Some(h) = data.get("headers") {
        let mut hints = h.clone();
        hints["origin"] = json!(target.origin().ascii_serialization());
        service.provider.media = Some(hints);
    }
    Ok((service, url.to_owned()))
}
struct View<'a> {
    app: &'a Shared,
    s: &'a Service,
    policy: Option<String>,
}
impl View<'_> {
    fn grant(&self, url: &str, cap: &str, hints: Option<Value>) -> Option<String> {
        let s = self.s;
        s.provider.address(url).ok()?;
        let mut v = json!({"profile":s.profile,"id":s.id,"revision":s.revision,"url":url,"capability":cap,"until":timestamp()+1800000});
        if let Some(h) = hints {
            v["headers"] = h;
        }
        if let Some(policy) = &self.policy {
            v["policy"] = json!(policy);
        }
        self.app.vault.seal(&v.to_string()).ok()
    }
    fn fields(&self, row: &Value, names: &[&str]) -> Value {
        let mut v = json!({});
        for k in names {
            if let Some(s) = row[*k].as_str().and_then(|s| clean(&self.s.provider, s)) {
                v[*k] = json!(s);
            }
        }
        v
    }
    fn captions(&self, list: &Value) -> Value {
        if !self.s.permits("subtitles") {
            return json!([]);
        }
        Value::Array(
            objects(list, 500)
                .filter_map(|row| {
                    let url = row["url"].as_str().filter(|s| s.starts_with("https://"))?;
                    let mut v = self.fields(row, &["id", "lang", "label"]);
                    // Tickets hide the upstream URL. Return only recognized metadata.
                    static FORMAT:LazyLock<Regex>=LazyLock::new(|| Regex::new(r"(?i)(?:^|[^a-z0-9])(srt|subrip|webvtt|vtt|ass|ssa|pgs|sup|hdmv_pgs_subtitle)(?:$|[^a-z0-9])").unwrap());
                    static FORCED:LazyLock<Regex>=LazyLock::new(||Regex::new(r"(?i)(?:^|[^a-z0-9])forced(?:$|[^a-z0-9])").unwrap());
                    static SDH:LazyLock<Regex>=LazyLock::new(||Regex::new(r"(?i)(?:^|[^a-z0-9])(?:sdh|cc|hearing[ ._-]*impaired|closed[ ._-]*captions?)(?:$|[^a-z0-9])").unwrap());
                    let parsed=url::Url::parse(url).ok()?;
                    let file=parsed.path().rsplit('/').next().unwrap_or_default();
                    let tags=format!("{} {} {} {}",row["label"],row["filename"],row["type"],file);
                    v["forced"]=json!(row["forced"]==true || FORCED.is_match(&tags));
                    v["sdh"]=json!(row["sdh"]==true || row["hearingImpaired"]==true || SDH.is_match(&tags));
                    if let Some(codec)=[row["format"].as_str(),row["codec"].as_str(),Some(file),Some(tags.as_str())].into_iter().flatten().find_map(|s|FORMAT.captures(s)) {
                        v["format"]=json!(codec[1].to_ascii_lowercase());
                    }
                    v["ticket"] = json!(self.grant(url, "caption", None)?);
                    Some(v)
                })
                .collect(),
        )
    }
    fn streams(&self, list: &Value, kind: &str) -> Value {
        let cap = feature(kind);
        if !self.s.permits(cap) {
            return json!([]);
        }
        // A new selection ticket is randomized. Deduplicate on the original
        // resource inside each authorized provider before issuing tickets.
        let mut seen = HashSet::new();
        Value::Array(
            objects(list, 1000)
                .filter(|row| row["url"].as_str().is_none_or(|url| seen.insert(url)))
                .take(100)
                .map(|row| {
                    let h = &row["behaviorHints"];
                    let mut v = json!({});
                    let mut display = Vec::new();
                    for k in ["name", "title", "description"] {
                        let text = label(&self.s.provider, row[k].as_str().unwrap_or(""));
                        if !text.is_empty() {
                            v[k] = json!(text);
                            display.push(text);
                        }
                    }
                    if row["url"].is_string() && blocked(&display.join(" ")) {
                        return json!({"unsupported":"Provider blocked this IP address"});
                    }
                    let ticket = row["url"].as_str().and_then(|url| {
                        self.grant(url, cap, Some(headers(h.get("proxyHeaders"))?))
                    });
                    if let Some(ticket) = ticket {
                        v["selection"] = json!(ticket);
                        let mut hints = self.fields(h, &["filename", "videoHash", "bingeGroup"]);
                        if h["videoSize"]
                            .as_u64()
                            .is_some_and(|n| (1..=9007199254740991).contains(&n))
                        {
                            hints["videoSize"] = h["videoSize"].clone();
                        }
                        v["behaviorHints"] = hints;
                        v["subtitles"] = self.captions(&row["subtitles"]);
                    } else {
                        v["unsupported"] = json!(if !row["infoHash"].is_null() {
                            "Torrent"
                        } else if !row["externalUrl"].is_null() {
                            "External link"
                        } else if !row["ytId"].is_null() {
                            "YouTube"
                        } else {
                            "Unsupported stream or headers"
                        });
                    }
                    v
                })
                .collect(),
        )
    }
    fn item(&self, row: &Value, kind: &str, video: bool) -> Value {
        let mut out = self.fields(
            row,
            &[
                "id",
                "type",
                "name",
                "title",
                "description",
                "releaseInfo",
                "runtime",
                "imdbRating",
                "released",
                "startTime",
                "endTime",
                "posterShape",
            ],
        );
        for k in ["season", "episode", "number", "year"] {
            if row[k].is_number() {
                out[k] = row[k].clone()
            }
        }
        for k in ["genres", "cast", "director"] {
            if let Some(list) = row[k].as_array() {
                out[k] = json!(
                    list.iter()
                        .take(100)
                        .filter_map(
                            |v| clean(&self.s.provider, v.as_str()?).filter(|s| !s.is_empty())
                        )
                        .collect::<Vec<_>>()
                );
            }
        }
        static ART: LazyLock<Regex> = LazyLock::new(|| {
            Regex::new(r"^https://(images\.metahub\.space|episodes\.metahub\.space|image\.tmdb\.org|artworks\.thetvdb\.com|assets\.fanart\.tv|m\.media-amazon\.com)/").unwrap()
        });
        for k in ["poster", "background", "thumbnail", "logo"] {
            if let Some(url) = row[k].as_str()
                && ART.is_match(url)
                && !url.contains('?')
                && clean(&self.s.provider, &url[8..]).is_some()
            {
                out[k] = json!(url);
            }
        }
        let h = &row["behaviorHints"];
        let mut hints = self.fields(h, &["defaultVideoId"]);
        hints["isLive"] = json!(h["isLive"] == true);
        hints["hasScheduledVideos"] = json!(h["hasScheduledVideos"] == true);
        out["behaviorHints"] = hints;
        if !video && (self.s.permits("guide") || kind != "tv") {
            out["videos"] = Value::Array(
                objects(&row["videos"], 5000)
                    .map(|v| self.item(v, kind, true))
                    .collect(),
            );
        }
        if row["streams"].is_array() {
            out["streams"] = self.streams(&row["streams"], kind);
        }
        out
    }
}

async fn resource(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    let s = assigned(&app, &mut *app.db.acquire().await?, owner, id, false).await?;
    if s.mode == "direct" {
        return Err(MISSING);
    }
    app.budgets
        .reserve(&format!("addon/{owner}/{id}"), 60)
        .map_err(|_| Error(429, "Wait before retrying this addon"))?;
    let response = if v["resource"] == "caption"
        && h.get("accept")
            .is_some_and(|header| header == "application/octet-stream")
    {
        if v["revision"] != s.revision || v.as_object().is_none_or(|obj| obj.len() != 3) {
            return Err(DENIED);
        }
        let data = caption_ticket(&app, &s, &v)?;
        let res = tokio::time::timeout(
            Duration::from_secs(10),
            s.provider
                .caption_stream(data["url"].as_str().ok_or(DENIED)?),
        )
        .await
        .map_err(|_| BAD)?
        .map_err(|_| BAD)?;
        let mut chunks = res.bytes_stream();
        let stream = async_stream::stream! {
            let mut remaining=48*1024*1024;
            let deadline=tokio::time::Instant::now()+Duration::from_secs(25);
            loop {
                match tokio::time::timeout_at(deadline,chunks.next()).await{
                    Ok(Some(Ok(bytes))) if bytes.len()<=remaining => {
                        remaining-=bytes.len();
                        yield Ok(bytes);
                    }
                    Ok(None)=>break,
                    _=>{yield Err(std::io::Error::other("Invalid subtitle response"));break;}
                }
            }
        };
        (
            [
                ("cache-control", "private, no-store"),
                ("content-type", "application/octet-stream"),
            ],
            axum::body::Body::from_stream(stream),
        )
            .into_response()
    } else {
        let data = fetch(&app, &s, v).await?;
        ([("cache-control", "private, no-store")], Json(data)).into_response()
    };
    let fresh = assigned(&app, &mut *app.db.acquire().await?, owner, id, false).await?;
    if fresh.revision != s.revision || fresh.disabled != s.disabled {
        return Err(MISSING);
    }
    Ok(response)
}

fn caption_ticket(app: &Shared, s: &Service, v: &Value) -> ApiResult<Value> {
    let ticket = v["ticket"]
        .as_str()
        .filter(|t| t.len() <= 65536)
        .ok_or(DENIED)?;
    let data = decrypt(app, ticket).map_err(|_| DENIED)?;
    if !s.permits("subtitles") || data["capability"] != "caption" || !s.ticket_valid(&data) {
        return Err(DENIED);
    }
    Ok(data)
}

async fn fetch(app: &Shared, s: &Service, v: Value) -> ApiResult<Value> {
    if v.as_object().is_none_or(|o| {
        o.keys().any(|k| {
            !matches!(
                k.as_str(),
                "resource" | "type" | "id" | "revision" | "ticket" | "extra"
            )
        })
    }) || v.get("revision").is_some_and(|r| *r != s.revision)
        || ["type", "id"]
            .iter()
            .any(|k| v.get(*k).is_some_and(|x| !x.as_str().is_some_and(key)))
        || v.get("ticket")
            .is_some_and(|t| t.as_str().is_none_or(|t| t.len() > 65536))
    {
        return Err(DENIED);
    }
    let extra = v.get("extra").cloned().unwrap_or_else(|| json!({}));
    let extras = extra.as_object().ok_or(DENIED)?;
    if extras
        .iter()
        .any(|(k, v)| !key(k) || v.as_str().is_none_or(|v| v.encode_utf16().count() > 512))
    {
        return Err(DENIED);
    }
    let p = &s.provider;
    let resource = v["resource"].as_str().ok_or(DENIED)?;
    let kind = v["type"].as_str().unwrap_or("");
    let id = v["id"].as_str().unwrap_or("");
    let policy = match resource {
        "playlist" | "meta" => Some(resource.into()),
        "catalog" => Some(format!("catalog:{kind}:{id}")),
        _ => None,
    };
    let view = View { app, s, policy };
    if resource == "caption" {
        let data = caption_ticket(app, s, &v)?;
        let bytes = p
            .caption(data["url"].as_str().ok_or(DENIED)?)
            .await
            .map_err(|_| BAD)?;
        return Ok(json!({"bytes":STANDARD.encode(bytes)}));
    }
    if resource == "playlist" {
        if p.field("playlist").is_empty() || !s.permits("live") || !s.permits("playlist") {
            return Err(DENIED);
        }
        return tokio::time::timeout(Duration::from_secs(20),async{
            let mut channels=vec![];
            let mut stream=std::pin::pin!(nuvora_providers::feeds::playlist(p));
            while let Some(item)=stream.next().await{
                let row=item.map_err(|_|BAD)?;
                if row["kind"]!="live"{continue}
                if channels.len()>=10000{return Err(BAD)}
                let name=clean(p,row["title"].as_str().unwrap_or(""));
                let group=clean(p,row["group"].as_str().unwrap_or(""));
                let key=digest(&json!([row["providerId"],row["title"],row["group"]]).to_string());
                channels.push(json!({"id":format!("m3u:{key}"),"name":name,"group":group,"type":"tv","streams":view.streams(&json!([{"url":row["url"]}]),"tv")}));
            }
            Ok(json!({"metas":channels}))
        }).await.map_err(|_|BAD)?;
    }
    if !matches!(
        resource,
        "manifest" | "catalog" | "meta" | "stream" | "subtitles"
    ) {
        return Err(DENIED);
    }
    let mut info = declaration(app, s.id, s.revision, p)
        .await
        .map_err(|e| if e.0 == 502 { BAD } else { e })?;
    if resource == "manifest" {
        info["playlist"] = json!(!p.field("playlist").is_empty());
        info["catalogs"].as_array_mut().ok_or(BAD)?.retain(|c| {
            s.permits(&format!(
                "catalog:{}:{}",
                c["type"].as_str().unwrap_or(""),
                c["id"].as_str().unwrap_or("")
            ))
        });
        return Ok(info);
    }
    if kind.is_empty()
        || id.is_empty()
        || !allowed(&info, resource, kind, Some(id))
        || (kind == "tv" && !s.permits("live"))
    {
        return Err(DENIED);
    }
    if resource == "catalog" {
        let cat = objects(&info["catalogs"], 500)
            .find(|c| c["type"] == kind && c["id"] == id)
            .ok_or(DENIED)?;
        if !s.permits(view.policy.as_deref().ok_or(DENIED)?)
            || extras.contains_key("date") && !s.permits("guide")
            || extras.contains_key("search") && !s.permits("search")
            || !accepts_extra(cat, &extra)
        {
            return Err(DENIED);
        }
    } else if !s.permits(if resource == "stream" {
        feature(kind)
    } else {
        resource
    }) || extras.keys().any(|k| {
        resource != "subtitles" || !matches!(k.as_str(), "filename" | "videoHash" | "videoSize")
    }) {
        return Err(DENIED);
    }
    let mut path = format!("{resource}/{}/{}", encode(kind), encode(id));
    for (i, (k, v)) in extras.iter().enumerate() {
        path.push(if i == 0 { '/' } else { '&' });
        path.push_str(&format!(
            "{}={}",
            encode(k),
            encode(v.as_str().ok_or(DENIED)?)
        ));
    }
    let data = p
        .api(&format!("{path}.json"), Default::default(), None)
        .await
        .map_err(|_| BAD)?;
    if !data.is_object() {
        return Err(BAD);
    }
    match resource {
        "subtitles" => Ok(json!({"subtitles":view.captions(&data["subtitles"])})),
        "stream" => Ok(json!({"streams":view.streams(&data["streams"],kind)})),
        "meta" if data["meta"].is_object() => {
            Ok(json!({"meta":view.item(&data["meta"],kind,false)}))
        }
        "catalog" => {
            let field = if extra["date"].as_str().is_some_and(|s| !s.is_empty()) {
                "metasDetailed"
            } else {
                "metas"
            };
            if !data[field].is_array() {
                return Err(BAD);
            }
            let entries = objects(&data[field], 10000)
                .filter(|row| row["type"] == kind)
                .map(|row| view.item(row, kind, false))
                .collect::<Vec<_>>();
            Ok(json!({(field):entries}))
        }
        _ => Err(BAD),
    }
}
async fn legacy(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(input): Body<Value>,
) -> ApiResult {
    static VIDEO: LazyLock<Regex> =
        LazyLock::new(|| Regex::new("^tt[0-9]{7,10}(:[0-9]{1,5}:[0-9]{1,5})?$").unwrap());
    let owner = scoped(&app, &h).await?.0;
    let kind = input["type"]
        .as_str()
        .filter(|v| matches!(*v, "movie" | "series"))
        .ok_or(MISSING)?;
    let video = input["video"]
        .as_str()
        .filter(|s| VIDEO.is_match(s))
        .ok_or(MISSING)?;
    if input.as_object().is_none_or(|o| o.len() != 2) {
        return Err(MISSING);
    }
    let s = assigned(&app, &mut *app.db.acquire().await?, owner, id, false).await?;
    if s.mode == "direct" || !s.permits(feature(kind)) {
        return Err(MISSING);
    }
    let view = View {
        app: &app,
        s: &s,
        policy: None,
    };
    let p = &s.provider;
    let mut target = p.root().map_err(|_| MISSING)?;
    let base = target.path().strip_suffix("manifest.json").ok_or(MISSING)?;
    target.set_path(&format!("{base}stream/{kind}/{}.json", encode(video)));
    let fail = || Error(502, "Could not check the addon");
    let bytes = bounded(
        p.get(target.as_str(), None).await.map_err(|_| fail())?,
        4 << 20,
    )
    .await
    .map_err(|_| fail())?;
    let data: Value = serde_json::from_slice(&bytes).map_err(|_| fail())?;
    if data["streams"].as_array().is_none_or(|v| v.len() > 1000) {
        return Err(fail());
    }
    let mut refusal = false;
    let mut seen = HashSet::new();
    let mut items = vec![];
    for row in objects(&data["streams"], 1000) {
        let Some(url) = row["url"].as_str() else {
            continue;
        };
        let full = ["name", "title", "description"]
            .iter()
            .filter_map(|k| row[*k].as_str())
            .collect::<Vec<_>>()
            .join("\n");
        if blocked(&full) {
            refusal = true;
            continue;
        }
        if !seen.insert(url) {
            continue;
        }
        let Some(ticket) = view.grant(url, feature(kind), None) else {
            continue;
        };
        let text = label(p, &full);
        let mut lines = vec![];
        for line in text.lines().map(str::trim) {
            if !line.is_empty()
                && !line.chars().any(char::is_control)
                && !line.contains(url)
                && !lines.contains(&line)
            {
                lines.push(line);
            }
        }
        let name = if lines.is_empty() {
            format!("Stream {}", items.len() + 1)
        } else {
            lines.join("\n")
        };
        items.push(json!({"selection":ticket,"label":name}));
        if items.len() >= 100 {
            break;
        }
    }
    let mut result = json!({"items":items});
    if refusal && items.is_empty() {
        result["unavailable"] = json!("ip_blocked");
    }
    Ok(Json(result).into_response())
}
