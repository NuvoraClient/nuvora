use crate::{
    Shared,
    api::*,
    auth::{access, id as account_id, scoped},
    security::digest,
};
use axum::{
    Json,
    extract::{MatchedPath, Path, State},
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{PgConnection, Postgres, Transaction};
use std::sync::LazyLock;

pub fn register(r: &mut Routes) {
    r.add(
        "/api/connections/{id}/direct-playback",
        "post",
        post(direct),
    );
    for path in [
        "/api/media/{id}/playback",
        "/api/media/{id}/capture",
        "/api/media/{id}/recording-playback",
    ] {
        r.add(path, "post", post(start))
    }
    r.add("/api/media/{id}/replay", "post", post(replay));
    r.add("/api/media/{id}/episode-playback", "post", post(episode));
    r.add("/api/media/{id}/capture", "get", get(capture));
    r.add(
        "/api/connections/playback",
        "post",
        post(selection).layer(axum::extract::DefaultBodyLimit::max(70000)),
    );
    r.add("/api/addons", "get", get(addons));
    r.add("/api/folders/playback", "post", post(folder));
    r.add("/api/media-server/playback", "post", post(remote));
    r.add("/api/addons/playback", "post", post(remote));
    r.add("/api/playback/{id}/started", "post", post(started));
    r.add("/api/live-history", "delete", delete(clear));
    r.add("/api/playback/{id}/pause", "post", post(pause));
    r.add("/api/playback/{id}/resume", "post", post(pause));
    r.add("/api/playback/{id}", "put", put(renew));
    r.add("/api/playback/{id}", "delete", delete(release));
}

const CAP: Error = Error(409, "Provider connection limit reached");
const BLOCKED: Error = Error(403, "Connection unavailable");
struct Player {
    tx: Transaction<'static, Postgres>,
    owner: i32,
    device: i32,
    account: i32,
    limit: Option<i32>,
}
impl Player {
    async fn lock(app: &Shared, h: &HeaderMap) -> ApiResult<Self> {
        let owner = scoped(app, h).await?.0;
        let mut tx = app.db.begin().await?;
        let digest = access(h);
        let (account,limit)=sqlx::query_as("SELECT id,playback_limit FROM accounts WHERE id=(SELECT account FROM sessions WHERE profile=$1 AND digest=$2) AND NOT disabled FOR UPDATE")
            .bind(owner).bind(&digest).fetch_optional(&mut *tx).await?.ok_or(SIGN_IN)?;
        let device = sqlx::query_scalar(include_str!("sql/player-session.sql"))
            .bind(owner)
            .bind(digest)
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(SIGN_IN)?;
        Ok(Self {
            tx,
            owner,
            device,
            account,
            limit,
        })
    }
    async fn capacity(&mut self) -> ApiResult<()> {
        sqlx::query("DELETE FROM playbacks WHERE expires<=statement_timestamp()")
            .execute(&mut *self.tx)
            .await?;
        if let Some(limit) = self.limit
            && sqlx::query_scalar::<_, i32>(include_str!("sql/player-usage.sql"))
                .bind(self.account)
                .fetch_one(&mut *self.tx)
                .await?
                >= limit
        {
            return Err(Error(
                409,
                "Playback limit reached. Pause another player and try again.",
            ));
        }
        Ok(())
    }
    async fn provider(&mut self, key: Option<&str>, limit: Option<i32>) -> ApiResult<()> {
        if let Some(key) = key {
            // Two accounts may share this profile and its provider allowance.
            sqlx::query("SELECT pg_advisory_xact_lock(75213,$1)")
                .bind(self.owner)
                .execute(&mut *self.tx)
                .await?;
            let (used, cap): (i32, Option<i32>) =
                sqlx::query_as(include_str!("sql/player-provider.sql"))
                    .bind(self.owner)
                    .bind(key)
                    .fetch_one(&mut *self.tx)
                    .await?;
            if [limit, cap].into_iter().flatten().any(|n| used >= n) {
                return Err(CAP);
            }
        }
        Ok(())
    }
    async fn reserve(
        &mut self,
        media: Option<i32>,
        key: Option<&str>,
        limit: Option<i32>,
        capture: bool,
        addon: bool,
    ) -> ApiResult<i32> {
        self.provider(key, limit).await?;
        Ok(sqlx::query_scalar(include_str!("sql/player-reserve.sql"))
            .bind(self.device)
            .bind(media)
            .bind(key)
            .bind(limit)
            .bind(capture)
            .bind(addon)
            .fetch_one(&mut *self.tx)
            .await?)
    }
    async fn finish(self, result: Value) -> ApiResult {
        self.tx.commit().await?;
        Ok((StatusCode::CREATED, Json(result)).into_response())
    }
}
async fn capture(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    let (owner, user) = scoped(&app, &h).await?;
    let allowed = sqlx::query(include_str!("sql/player-capture.sql"))
        .bind(id)
        .bind(owner)
        .bind(account_id(&user))
        .fetch_optional(&app.db)
        .await?
        .is_some();
    Ok(Json(json!({"allowed":allowed})).into_response())
}
async fn addons(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    scoped(&app, &h).await?;
    Ok(Json(json!({"revision":1,"personal":true,"rules":[]})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Empty {}
async fn folder(State(app): State<Shared>, h: HeaderMap, Body(_): Body<Empty>) -> ApiResult {
    let mut p = Player::lock(&app, &h).await?;
    p.capacity().await?;
    let id = p.reserve(None, None, None, false, false).await?;
    p.finish(json!({"playbackId":id})).await
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Remote {
    origin: String,
    #[serde(default, deserialize_with = "optional")]
    revision: Option<i32>,
    #[serde(default, deserialize_with = "optional")]
    addons: Option<Vec<String>>,
}
fn valid_origin(value: &str) -> bool {
    value.len() <= 512
        && nuvora_iptv::direct(value).is_some_and(|url| {
            url.origin().ascii_serialization() == value
                && url.port() != Some(0)
                && !url.host_str().unwrap_or("").ends_with('.')
        })
}
async fn remote(
    State(app): State<Shared>,
    path: MatchedPath,
    h: HeaderMap,
    Body(input): Body<Remote>,
) -> ApiResult {
    let addon = path.as_str() == "/api/addons/playback";
    if addon != input.addons.is_some()
        || input.revision.is_some_and(|n| !addon || n <= 0)
        || input.origin.encode_utf16().count() > 512
    {
        return Err(INVALID);
    }
    if !valid_origin(&input.origin) {
        return Err(Error(400, "Expected an HTTP or HTTPS origin"));
    }
    if let Some(addons) = input.addons {
        if !(1..=4).contains(&addons.len()) {
            return Err(INVALID);
        }
        if !addons.iter().all(|s| valid_origin(s)) {
            return Err(Error(400, "Expected HTTP or HTTPS addon origins"));
        }
    }
    let mut p = Player::lock(&app, &h).await?;
    p.capacity().await?;
    let key = digest(&json!([p.owner, input.origin]).to_string());
    let id = p.reserve(None, Some(&key), None, false, addon).await?;
    p.finish(json!({"playbackId":id})).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Replay {
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
    start: i64,
    stop: i64,
    title: String,
}
impl Replay {
    async fn zone(&self, p: &mut Player, id: i32) -> ApiResult<String> {
        let missing = || Error(404, "Replay unavailable");
        let (days,zone,stop,title)=sqlx::query_as::<_,(Option<i32>,Option<String>,i64,String)>(concat!(include_str!("sql/guide-source.sql"),
            "SELECT s.archive_days,s.archive_zone,g.ends+s.delta,g.title FROM source s JOIN programmes g ON g.playlist=s.playlist AND g.channel=s.channel WHERE g.starts=$3::bigint-s.delta"))
            .bind(p.owner).bind(id).bind(self.start).bind(self.playlist).fetch_optional(&mut *p.tx).await?.ok_or_else(missing)?;
        let now = chrono::Utc::now().timestamp();
        if self.title != title
            || self.stop != stop
            || stop > now
            || self.start < now - i64::from(days.ok_or_else(missing)?) * 86400
        {
            return Err(missing());
        }
        zone.ok_or_else(missing)
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Episode {
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
    title: String,
    #[serde(default, deserialize_with = "optional")]
    from: Option<Anchor>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Anchor {
    id: i32,
    playlist: i32,
    direction: String,
}
async fn anchor(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    list: Option<i32>,
) -> ApiResult<Value> {
    let item = sqlx::query_scalar::<_, Value>(
        "SELECT row_to_json(t) FROM (SELECT i.playlist,i.series,i.season,i.episode,i.title,i.kind
        FROM active_items i JOIN playlists p ON p.id=i.playlist
        WHERE i.media=$1 AND p.owner=$2 AND p.enabled AND ($3::integer IS NULL OR p.id=$3)
        ORDER BY p.quick DESC,p.id LIMIT 1) t",
    )
    .bind(id)
    .bind(owner)
    .bind(list)
    .fetch_optional(conn)
    .await?;
    item.filter(|v| v["kind"] == "episode")
        .ok_or(Error(412, "Episode unavailable. Refresh the library."))
}
async fn adjacent(
    conn: &mut PgConnection,
    owner: i32,
    media: i32,
    item: &Value,
    next: bool,
) -> ApiResult<Value> {
    let Some(series) = item["series"].as_str() else {
        return Ok(Value::Null);
    };
    let (order, cmp) = if next { ("ASC", ">") } else { ("DESC", "<") };
    Ok(sqlx::query_scalar::<_,Value>(&format!("SELECT row_to_json(t) FROM (SELECT i.media AS id,i.playlist,i.title,i.season,i.episode FROM video_memberships i
        JOIN playlists p ON p.id=i.playlist
        WHERE i.series=$1 AND (i.season,i.episode) {cmp} ($2,$3)
        AND i.media<>$4 AND p.owner=$5 AND p.enabled AND i.kind='episode'
        ORDER BY i.season {order},i.episode {order},i.media,p.quick DESC,p.id LIMIT 1) t"))
        .bind(series).bind(item["season"].as_i64().ok_or(INTERNAL)? as i32).bind(item["episode"].as_i64().ok_or(INTERNAL)? as i32)
        .bind(media).bind(owner).fetch_optional(conn).await?.unwrap_or(Value::Null))
}
impl Episode {
    async fn navigation(&self, p: &mut Player, id: i32) -> ApiResult<Value> {
        let item = anchor(&mut p.tx, p.owner, id, self.playlist).await?;
        if item["title"] != self.title {
            return Err(Error(412, "Episode changed. Refresh the library."));
        }
        if let Some(from) = &self.from {
            let source = anchor(&mut p.tx, p.owner, from.id, Some(from.playlist)).await?;
            let target = adjacent(
                &mut p.tx,
                p.owner,
                from.id,
                &source,
                from.direction == "next",
            )
            .await?;
            if target["id"] != id || target["playlist"] != item["playlist"] {
                return Err(Error(412, "Episode order changed. Refresh the library."));
            }
        }
        let previous = adjacent(&mut p.tx, p.owner, id, &item, false).await?;
        let next = adjacent(&mut p.tx, p.owner, id, &item, true).await?;
        Ok(json!({"playlist":item["playlist"],"previous":previous,"next":next}))
    }
}
#[derive(Deserialize)]
struct Selection {
    playlist: Option<i32>,
}
enum Purpose {
    Play(Option<i32>),
    Capture,
    Recording,
    Episode(Episode),
    Replay(Replay),
}
async fn start(
    State(app): State<Shared>,
    path: MatchedPath,
    h: HeaderMap,
    Path(id): Path<i32>,
    axum::extract::Query(selection): axum::extract::Query<Selection>,
) -> ApiResult {
    let purpose = match path.as_str() {
        "/api/media/{id}/capture" => Purpose::Capture,
        "/api/media/{id}/recording-playback" => Purpose::Recording,
        _ => Purpose::Play(selection.playlist),
    };
    play(&app, &h, id, purpose).await
}
async fn replay(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Replay>,
) -> ApiResult {
    if q.playlist.is_some_and(|n| n <= 0)
        || q.title.is_empty()
        || q.title.encode_utf16().count() > 256
        || ![q.start, q.stop]
            .iter()
            .all(|v| (-86400..=253402387199).contains(v))
    {
        return Err(INVALID);
    }
    play(&app, &h, id, Purpose::Replay(q)).await
}
async fn episode(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Episode>,
) -> ApiResult {
    if q.playlist.is_some_and(|n| n <= 0)
        || q.title.is_empty()
        || q.title.encode_utf16().count() > 512
        || q.from.as_ref().is_some_and(|f| {
            f.id <= 0 || f.playlist <= 0 || !matches!(f.direction.as_str(), "next" | "previous")
        })
    {
        return Err(INVALID);
    }
    play(&app, &h, id, Purpose::Episode(q)).await
}

async fn play(app: &Shared, h: &HeaderMap, id: i32, purpose: Purpose) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    let mut p = Player::lock(app, h).await?;
    crate::managed::rebuild::activity(&mut p.tx, p.owner).await?;
    sqlx::query("SELECT catalog_pin($1,$2)")
        .bind(p.owner)
        .bind(id)
        .execute(&mut *p.tx)
        .await?;
    let selected = match &purpose {
        Purpose::Play(id) => *id,
        Purpose::Replay(q) => q.playlist,
        _ => None,
    };
    let (cipher, seconds, revision, watched, allowed, handle, mut connections, live_list) =
        sqlx::query_as::<
            _,
            (
                String,
                f64,
                i32,
                bool,
                bool,
                Option<uuid::Uuid>,
                Option<i32>,
                Option<i32>,
            ),
        >(include_str!("sql/player-media.sql"))
        .bind(id)
        .bind(p.owner)
        .bind(p.account)
        .bind(selected)
        .fetch_optional(&mut *p.tx)
        .await?
        .ok_or(Error(404, "Media not found"))?;
    let capture = matches!(purpose, Purpose::Capture | Purpose::Recording);
    if capture && !allowed {
        return Err(Error(403, "Recording is unavailable"));
    }
    let mut result = json!({"seconds":seconds,"revision":revision,"watched":watched});
    let zone = match &purpose {
        Purpose::Episode(q) => {
            result["navigation"] = q.navigation(&mut p, id).await?;
            None
        }
        Purpose::Replay(q) => Some(q.zone(&mut p, id).await?),
        _ => None,
    };
    p.capacity().await?;
    if matches!(purpose, Purpose::Recording) {
        let slot = p.reserve(Some(id), None, None, true, false).await?;
        return p.finish(json!({"playbackId":slot})).await;
    }
    // Serialize capacity checks without waiting for the foreign-key lock
    // held by a private generation while its indexes are being built.
    let managed=sqlx::query_as::<_,(i32,String,String,bool,String,bool,Option<i32>)>("SELECT c.id,c.kind,c.secret,c.lan,c.mode,coalesce(x.enabled,false) AND (c.mode='full' OR c.expose),c.capacity FROM playlist_items i JOIN playlists l ON l.id=i.playlist JOIN connections c ON c.id=l.connection LEFT JOIN profile_connections x ON x.profile=l.owner AND x.connection=c.id WHERE i.media=$1 AND l.owner=$2 AND ($3::int IS NULL OR l.id=$3) ORDER BY l.id LIMIT 1 FOR NO KEY UPDATE OF c")
        .bind(id).bind(p.owner).bind(live_list).fetch_optional(&mut *p.tx).await?;
    if let Some((connection, _, _, _, _, enabled, capacity)) = &managed {
        if !enabled {
            return Err(BLOCKED);
        }
        let used:i32=sqlx::query_scalar("SELECT count(*)::int FROM playbacks WHERE connection=$1 AND NOT paused AND expires>now()").bind(connection).fetch_one(&mut *p.tx).await?;
        if [*capacity, connections]
            .into_iter()
            .flatten()
            .any(|n| used >= n)
        {
            return Err(CAP);
        }
    }
    let raw = app.vault.open(&cipher)?;
    let decoded: Value = if raw.starts_with('{') {
        serde_json::from_str(&raw).map_err(|_| INTERNAL)?
    } else {
        json!({"url":raw})
    };
    let address = decoded["url"].as_str().ok_or(INTERNAL)?;
    static PORTAL: LazyLock<regex::Regex> =
        LazyLock::new(|| regex::Regex::new(r"^nuvora-portal:[a-f0-9]{32}:[0-9]{1,18}$").unwrap());
    let portal = PORTAL.is_match(address);
    let cloud = address.starts_with("nuvora-cloud:");
    if cloud
        != managed
            .as_ref()
            .is_some_and(|m| nuvora_providers::cloud::kind(&m.1))
    {
        return Err(Error(422, "Unsupported cloud source"));
    }
    let origin = if cloud {
        "null".into()
    } else if portal {
        connections = Some(1);
        "portal".into()
    } else {
        nuvora_iptv::direct(address)
            .ok_or(Error(422, "Unsupported source"))?
            .origin()
            .ascii_serialization()
    };
    // Resolve the allowance from the authorized membership. Proxy URLs
    // and different channels of the same connection share a reservation key.
    let scope = match (live_list, managed.as_ref()) {
        (Some(_), Some(m)) if !portal => {
            connections = connections.into_iter().chain(m.6).min();
            json!([p.owner, "connection", m.0])
        }
        (Some(list), None) if !portal => json!([p.owner, "playlist", list, origin]),
        _ => json!([p.owner, origin]),
    };
    let key = digest(&scope.to_string());
    if allowed {
        result["capacityKey"] = json!(key);
        if let Some(limit) = connections {
            result["connections"] = json!(limit);
        }
    }
    let slot = p
        .reserve(
            zone.is_none().then_some(id),
            Some(&key),
            connections,
            capture,
            false,
        )
        .await?;
    if let Some((connection, kind, cipher, lan, mode, _, _)) = managed {
        sqlx::query("UPDATE playbacks SET connection=$1 WHERE id=$2")
            .bind(connection)
            .bind(slot)
            .execute(&mut *p.tx)
            .await?;
        if kind == "stalker" || cloud {
            if !cloud && (!portal || mode != "full") {
                return Err(Error(422, "Unsupported portal source"));
            }
            let identity =
                sqlx::query_scalar::<_, uuid::Uuid>("SELECT identity FROM connections WHERE id=$1")
                    .bind(connection)
                    .fetch_one(&mut *p.tx)
                    .await?
                    .simple()
                    .to_string();
            let provider = crate::relay::Provider {
                media: None,
                kind,
                lan,
                endpoint: crate::connections::decrypt(app, &cipher)?,
            };
            p.tx.commit().await?;
            let response = async {
                let failure = || {
                    Error(
                        502,
                        if cloud {
                            "Cloud file unavailable. Refresh the connection and try again."
                        } else {
                            "The portal could not open this channel"
                        },
                    )
                };
                let target = tokio::time::timeout(std::time::Duration::from_secs(30), async {
                    if cloud {
                        nuvora_providers::cloud::resolve(&provider, address).await
                    } else {
                        nuvora_providers::portal::Session::login(&provider)
                            .await?
                            .resolve(address, &identity)
                            .await
                    }
                })
                .await
                .map_err(|_| failure())?
                .map_err(|_| failure())?;
                crate::relay::live(app, slot)
                    .await
                    .map_err(|_| Error(409, "Playback authorization expired"))?;
                let url = if mode == "full" {
                    let anonymous = crate::relay::Provider {
                        media: None,
                        kind: provider.kind.clone(),
                        lan,
                        endpoint: json!({"url":provider.endpoint["url"]}),
                    };
                    crate::relay::issue(app, slot, std::sync::Arc::new(anonymous), &target)?
                } else {
                    target
                };
                result["url"] = json!(url);
                result["playbackId"] = json!(slot);
                if !cloud {
                    result["recordable"] = json!(true);
                    result["connections"] = json!(1);
                }
                Ok((StatusCode::CREATED, Json(result)).into_response())
            }
            .await;
            if response.is_err() {
                sqlx::query("DELETE FROM playbacks WHERE id=$1")
                    .bind(slot)
                    .execute(&app.db)
                    .await?;
            }
            return response;
        }
        if mode == "full" {
            if portal {
                return Err(Error(
                    422,
                    "This playback type is unavailable through this connection",
                ));
            }
            let endpoint = crate::connections::decrypt(app, &cipher)?;
            let provider = std::sync::Arc::new(crate::relay::Provider {
                media: None,
                kind,
                endpoint,
                lan,
            });
            let wrap = |link: &str| crate::relay::issue(app, slot, provider.clone(), link);
            if let (Some(zone), Purpose::Replay(q)) = (&zone, &purpose) {
                let bad = || Error(422, "Unsupported replay address");
                let mut url = url::Url::parse(address).map_err(|_| bad())?;
                static ROUTE: LazyLock<regex::Regex> = LazyLock::new(|| {
                    regex::Regex::new(r"^/live/([^/]+/[^/]+)/([0-9]+\.(?:ts|m3u8))$").unwrap()
                });
                let parts = ROUTE
                    .captures(url.path())
                    .filter(|_| url.query().is_none())
                    .ok_or_else(bad)?;
                let time = chrono::DateTime::from_timestamp(q.start, 0)
                    .ok_or_else(bad)?
                    .with_timezone(&zone.parse::<chrono_tz::Tz>().map_err(|_| bad())?);
                let path = format!(
                    "/timeshift/{}/{}/{}/{}",
                    &parts[1],
                    (q.stop + 59) / 60 - q.start / 60,
                    time.format("%Y-%m-%d:%H-%M"),
                    &parts[2]
                );
                url.set_path(&path);
                return p
                    .finish(json!({"playbackId":slot,"url":wrap(url.as_str())?}))
                    .await;
            }
            let input = if capture {
                decoded["formats"]["m3u8"].as_str().unwrap_or(address)
            } else {
                address
            };
            result["url"] = json!(wrap(input)?);
            result["playbackId"] = json!(slot);
            if allowed {
                result["recordable"] = json!(true)
            }
            if let Some(formats) = decoded["formats"].as_object() {
                let mut values = formats.clone();
                for value in values.values_mut() {
                    if let Some(v) = value.as_str() {
                        *value = json!(wrap(v)?);
                    }
                }
                result["formats"] = Value::Object(values);
            }
            return p.finish(result).await;
        }
        if address.starts_with("http://") {
            result["directHttp"] = json!(true);
        }
        if matches!(kind.as_str(), "jellyfin" | "emby" | "plex") {
            let endpoint = crate::connections::decrypt(app, &cipher)?;
            let mut target = nuvora_iptv::direct(address).ok_or(BLOCKED)?;
            if target.origin()
                != url::Url::parse(endpoint["url"].as_str().ok_or(BLOCKED)?)
                    .map_err(|_| BLOCKED)?
                    .origin()
            {
                return Err(Error(422, "Use Full proxy for this endpoint"));
            }
            if let Some(key) = endpoint["key"].as_str() {
                target.query_pairs_mut().append_pair(
                    if kind == "plex" {
                        "X-Plex-Token"
                    } else {
                        "api_key"
                    },
                    key,
                );
            }
            result["url"] = json!(target.as_str());
            result["playbackId"] = json!(slot);
            return p.finish(result).await;
        }
    }
    if let Some(zone) = zone {
        return p
            .finish(json!({"playbackId":slot,"liveUrl":address,"zone":zone}))
            .await;
    }
    if portal {
        let handle = sqlx::query_scalar::<_, uuid::Uuid>(include_str!("sql/player-portal.sql"))
            .bind(p.owner)
            .bind(id)
            .fetch_optional(&mut *p.tx)
            .await?
            .ok_or(Error(404, "Channel unavailable"))?;
        result["portal"] = json!(address);
        result["handle"] = json!(handle.to_string());
    } else {
        let input = if capture {
            decoded["formats"]["m3u8"].as_str().unwrap_or(address)
        } else {
            address
        };
        result["url"] = json!(input);
        if let Some(handle) = handle
            && matches!(purpose, Purpose::Play(_))
        {
            result["liveHandle"] = json!(handle.to_string())
        }
    }
    if let Some(formats) = decoded.get("formats") {
        result["formats"] = formats.clone()
    }
    if let Some(limit) = connections {
        result["connections"] = json!(limit)
    }
    if allowed {
        result["recordable"] = json!(true)
    }
    result["playbackId"] = json!(slot);
    p.finish(result).await
}

async fn history_lock(
    app: &Shared,
    h: &HeaderMap,
) -> ApiResult<(i32, Transaction<'static, Postgres>)> {
    let owner = scoped(app, h).await?.0;
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR UPDATE")
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(SIGN_IN)?;
    Ok((owner, tx))
}
async fn started(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    let (owner, mut tx) = history_lock(&app, &h).await?;
    let (media, reported): (i32, bool) = sqlx::query_as(include_str!("sql/player-started.sql"))
        .bind(id)
        .bind(access(&h))
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(Error(404, "Live playback unavailable"))?;
    if !reported {
        sqlx::query(include_str!("sql/player-history.sql"))
            .bind(owner)
            .bind(media)
            .execute(&mut *tx)
            .await?;
        sqlx::query("UPDATE playbacks SET reported=true WHERE id=$1")
            .bind(id)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn clear(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let (owner, mut tx) = history_lock(&app, &h).await?;
    sqlx::query("UPDATE retained_activity SET live_watched=NULL WHERE owner=$1")
        .bind(owner)
        .execute(&mut *tx)
        .await?;
    sqlx::query("UPDATE media SET live_watched=NULL WHERE owner=$1 AND live_watched IS NOT NULL")
        .bind(owner)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn pause(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    path: MatchedPath,
) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    let mut p = Player::lock(&app, &h).await?;
    let (paused, connection, key, cap) = sqlx::query_as::<
        _,
        (bool, Option<i32>, Option<String>, Option<i32>),
    >(include_str!("sql/player-slot.sql"))
    .bind(id)
    .bind(p.device)
    .bind(p.owner)
    .fetch_optional(&mut *p.tx)
    .await?
    .ok_or(Error(404, "Playback stopped or expired"))?;
    let pause = path.as_str().ends_with("/pause");
    if paused != pause {
        if !pause {
            p.capacity().await?;
            if let Some(connection) = connection {
                let capacity =
                    sqlx::query_scalar::<_, Option<i32>>(include_str!("sql/player-assigned.sql"))
                        .bind(connection)
                        .bind(p.owner)
                        .fetch_optional(&mut *p.tx)
                        .await?
                        .ok_or(BLOCKED)?;
                let used:i32=sqlx::query_scalar("SELECT count(*)::int FROM playbacks WHERE connection=$1 AND NOT paused AND expires>now()").bind(connection).fetch_one(&mut *p.tx).await?;
                if [capacity, cap].into_iter().flatten().any(|n| used >= n) {
                    return Err(CAP);
                }
            }
            p.provider(key.as_deref(), cap).await?;
        }
        sqlx::query(include_str!("sql/player-pause.sql"))
            .bind(id)
            .bind(pause)
            .fetch_optional(&mut *p.tx)
            .await?
            .ok_or(Error(404, "Playback expired"))?;
    }
    p.tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn renew(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    scoped(&app, &h).await?;
    sqlx::query(include_str!("sql/player-renew.sql"))
        .bind(id)
        .bind(access(&h))
        .fetch_optional(&app.db)
        .await?
        .ok_or(Error(
            404,
            "Playback stopped or expired. Reopen this title to continue.",
        ))?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn release(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    scoped(&app, &h).await?;
    sqlx::query(
        "DELETE FROM playbacks p USING sessions s WHERE p.id=$1 AND p.device=s.id AND s.digest=$2",
    )
    .bind(id)
    .bind(access(&h))
    .execute(&app.db)
    .await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}

async fn direct(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let mut p = Player::lock(&app, &h).await?;
    let row = crate::direct::service(&mut p.tx, p.owner, id, true).await?;
    if row["revision"] != v["revision"] {
        return Err(Error(409, "Reload connection"));
    }
    p.capacity().await?;
    if let Some(limit) = row["capacity"].as_i64() {
        let used: i64 = sqlx::query_scalar(
            "SELECT count(*) FROM playbacks WHERE connection=$1 AND NOT paused AND expires>now()",
        )
        .bind(id)
        .fetch_one(&mut *p.tx)
        .await?;
        if used >= limit {
            return Err(CAP);
        }
    }
    let slot = p
        .reserve(None, None, None, false, row["kind"] == "addon")
        .await?;
    sqlx::query("UPDATE playbacks SET connection=$1 WHERE id=$2")
        .bind(id)
        .bind(slot)
        .execute(&mut *p.tx)
        .await?;
    p.finish(json!({"playbackId":slot})).await
}
async fn selection(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Value>) -> ApiResult {
    let mut p = Player::lock(&app, &h).await?;
    let (s, url) = crate::addons::selected(&app, &mut p.tx, p.owner, input).await?;
    p.capacity().await?;
    let used: i32 = sqlx::query_scalar(
        "SELECT count(*)::int FROM playbacks WHERE connection=$1 AND NOT paused AND expires>now()",
    )
    .bind(s.id)
    .fetch_one(&mut *p.tx)
    .await?;
    if s.capacity.is_some_and(|n| used >= n) {
        return Err(CAP);
    }
    let slot = p.reserve(None, None, None, false, true).await?;
    sqlx::query("UPDATE playbacks SET connection=$1 WHERE id=$2")
        .bind(s.id)
        .bind(slot)
        .execute(&mut *p.tx)
        .await?;
    let mut reply = json!({"playbackId":slot});
    if s.mode == "full" {
        reply["url"] = json!(crate::relay::issue(
            &app,
            slot,
            std::sync::Arc::new(s.provider),
            &url
        )?);
    } else {
        if url.starts_with("http://") {
            reply["directHttp"] = json!(true)
        }
        if let Some(hints) = s.provider.media {
            reply["addonMedia"] = hints
        }
        reply["url"] = json!(url);
    }
    p.finish(reply).await
}
