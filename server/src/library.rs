use crate::{Shared, api::*, auth::profile_id};
use axum::{
    Json,
    extract::{MatchedPath, Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{get, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{Arguments, postgres::PgArguments};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex, Weak},
};
use tokio::sync::OnceCell;

pub fn register(r: &mut Routes) {
    r.add("/api/home", "get", get(home));
    r.add("/api/library", "get", get(library));
    r.add("/api/library/versions", "get", get(versions));
    r.add("/api/media/{id}", "get", get(media));
    r.add("/api/media/{id}/episodes", "get", get(episodes));
    r.add("/api/media/{id}/favorite", "put", put(favorite));
    r.add("/api/media/{id}/progress", "put", put(progress));
    r.add("/api/guide/counts", "get", get(guide_counts));
    for path in ["/api/guide", "/api/guide/number", "/api/guide/channel"] {
        r.add(path, "get", get(guide))
    }
}

const NOT_FOUND: Error = Error(404, "Media not found");
async fn media(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    let owner = profile_id(&app, &h).await?;
    sqlx::query("SELECT catalog_pin($1,$2)")
        .bind(owner)
        .bind(id)
        .execute(&app.db)
        .await?;
    let (seconds, revision): (f64, i32) = sqlx::query_as(
        "SELECT seconds,revision FROM current_media WHERE id=$1 AND owner=$2 AND visible",
    )
    .bind(id)
    .bind(owner)
    .fetch_optional(&app.db)
    .await?
    .ok_or(NOT_FOUND)?;
    Ok(Json(json!({ "seconds":seconds,"revision":revision })).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Favorite {
    favorite: bool,
}
async fn favorite(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(input): Body<Favorite>,
) -> ApiResult {
    if id <= 0 {
        return Err(INVALID);
    }
    let owner = profile_id(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    crate::managed::rebuild::activity(&mut tx, owner).await?;
    sqlx::query("SELECT catalog_pin($1,$2)")
        .bind(owner)
        .bind(id)
        .execute(&mut *tx)
        .await?;
    let favorite: bool = sqlx::query_scalar(
        "UPDATE current_media SET favorite=$1 WHERE id=$2 AND owner=$3 AND visible RETURNING favorite",
    )
    .bind(input.favorite)
    .bind(id)
    .bind(owner)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(NOT_FOUND)?;
    tx.commit().await?;
    Ok(Json(json!({"favorite":favorite})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Position {
    seconds: f64,
    revision: i32,
    #[serde(default)]
    watched: bool,
}
async fn progress(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(input): Body<Position>,
) -> ApiResult {
    if id <= 0
        || !(0..i32::MAX).contains(&input.revision)
        || !(0.0..=31536000.0).contains(&input.seconds)
    {
        return Err(INVALID);
    }
    let owner = profile_id(&app, &h).await?;
    if input.watched && input.seconds != 0.0 {
        return Err(Error(400, "A watched title has no resume point"));
    }
    let mut tx = app.db.begin().await?;
    crate::managed::rebuild::activity(&mut tx, owner).await?;
    sqlx::query("SELECT catalog_pin($1,$2)")
        .bind(owner)
        .bind(id)
        .execute(&mut *tx)
        .await?;
    let revision:i32=sqlx::query_scalar("UPDATE current_media SET seconds=$1,completed=$5,revision=revision+1,progress_updated=statement_timestamp()
        WHERE id=$2 AND owner=$3 AND visible AND revision=$4 AND EXISTS(
          SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist
          WHERE i.media=$2 AND p.owner=$3 AND p.enabled AND i.kind IN ('vod','episode'))
        RETURNING revision").bind(input.seconds).bind(id).bind(owner).bind(input.revision).bind(input.watched)
        .fetch_optional(&mut *tx).await?.ok_or(Error(409,"Playback changed. Reopen this title to sync."))?;
    tx.commit().await?;
    crate::tracks::report(app, owner, id, input.seconds, input.watched, revision);
    Ok(
        Json(json!({"seconds":input.seconds,"revision":revision,"watched":input.watched}))
            .into_response(),
    )
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct EpisodeCursor {
    playlist: i32,
    after: i32,
}
async fn episodes(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<EpisodeCursor>,
) -> ApiResult {
    if id <= 0 || q.playlist <= 0 || !(0..=999999999).contains(&q.after) {
        return Err(INVALID);
    }
    let owner = profile_id(&app, &h).await?;
    sqlx::query("SELECT catalog_pin($1,$2)")
        .bind(owner)
        .bind(id)
        .execute(&app.db)
        .await?;
    let items = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(e) FROM (",
        include_str!("sql/episodes.sql"),
        ") e"
    ))
    .bind(id)
    .bind(q.playlist)
    .bind(owner)
    .bind(q.after / 100000)
    .bind(q.after % 100000)
    .fetch_all(&app.db)
    .await?;
    Ok(Json(json!({"items":items})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Catalog {
    kind: Option<String>,
    playlist: Option<i32>,
    after: i32,
    word: Option<String>,
    providers: Option<String>,
}
pub fn pattern(word: &str) -> String {
    format!(
        "%{}%",
        word.replace('!', "!!")
            .replace('%', "!%")
            .replace('_', "!_")
    )
}
async fn versions(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Catalog>) -> ApiResult {
    if q.after < 0
        || q.playlist.is_some_and(|v| v <= 0)
        || !matches!(q.kind.as_deref(), None | Some("vod" | "episode"))
        || q.word
            .as_ref()
            .is_some_and(|v| v.encode_utf16().count() > 120 || v.contains('\0'))
        || q.providers.as_ref().is_some_and(|v| {
            v.is_empty()
                || v.len() > 160
                || !v
                    .bytes()
                    .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || b":,".contains(&c))
        })
    {
        return Err(INVALID);
    }
    let owner = profile_id(&app, &h).await?;
    let tags: Vec<_> = q
        .providers
        .as_deref()
        .into_iter()
        .flat_map(|v| v.split(','))
        .collect();
    let patterns: Vec<_> = tags.iter().map(|tag| format!("%{tag}%")).collect();
    let legacy = include_str!("sql/versions.sql");
    let sql = format!(
        "SELECT row_to_json(v) FROM (({legacy}) UNION ALL ({})) v ORDER BY v.id LIMIT 200",
        include_str!("sql/compact-versions.sql")
    );
    let query = sqlx::query_scalar::<_, Value>(&sql)
        .bind(owner)
        .bind(q.after)
        .bind(q.playlist)
        .bind(q.kind)
        .bind(q.word.as_deref().filter(|v| !v.is_empty()).map(pattern))
        .bind(tags)
        .bind(patterns);
    let mut items = if q.word.as_ref().is_some_and(|s| !s.is_empty()) {
        crate::catalog::substring_rows(&app, owner, q.playlist, query).await?
    } else {
        crate::catalog::rows(&app, query).await?
    };
    for item in &mut items {
        if item["connection"].is_null() {
            for key in ["connection", "connectionKind", "mode"] {
                item.as_object_mut().unwrap().remove(key);
            }
        }
    }
    Ok(Json(json!({"items":items})).into_response())
}

pub const TITLE: &str = "CASE WHEN kind='live' THEN coalesce(channel_number::text || ' · ','') ||
    coalesce(channel_name,title) ELSE title END";
pub const SHOWN: &str = "(kind<>'live' OR (
    id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
    AND category NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)))";
pub const ORDER: &str = "coalesce(channel_position,id)";
async fn attach(
    app: &Shared,
    owner: i32,
    items: Vec<&mut Value>,
    playlist: Option<i32>,
    start: Option<i64>,
    now_next: bool,
) -> ApiResult<()> {
    let ids: Vec<_> = items
        .iter()
        .filter(|v| v["kind"] == "live")
        .filter_map(|v| v["id"].as_i64().map(|n| n as i32))
        .collect();
    if ids.is_empty() {
        return Ok(());
    }
    let schedule = if now_next {
        include_str!("sql/now.sql")
    } else {
        include_str!("sql/grid.sql")
    };
    let sql = include_str!("sql/schedule.sql").replace("{schedule}", schedule);
    let rows = sqlx::query_as::<_, (i32, String, Option<i32>, Option<Value>)>(&sql)
        .bind(owner)
        .bind(ids)
        .bind(playlist)
        .bind(start.unwrap_or_else(|| chrono::Utc::now().timestamp()))
        .fetch_all(&app.db)
        .await?;
    let channels: HashMap<_, _> = rows
        .into_iter()
        .map(|(id, n, r, g)| (id, (n, r, g)))
        .collect();
    for item in items {
        if item["kind"] != "live" {
            continue;
        }
        if start.is_some() {
            item["guide"] = json!([])
        }
        if let Some((name, revision, guide)) = channels.get(&(item["id"].as_i64().unwrap() as i32))
        {
            item["playlistName"] = json!(name);
            if let Some(v) = revision {
                item["logoVersion"] = json!(v)
            }
            if let Some(list) = guide {
                item["guide"] = list.clone()
            }
        }
    }
    Ok(())
}
async fn home(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let owner = profile_id(&app, &h).await?;
    // A single database snapshot keeps all four shelves consistent.
    // Pinned history survives revocation. Recheck its assignment even if
    // visibility has not been reconciled yet.
    let shown = format!(
        r#"{SHOWN} AND NOT EXISTS (
      SELECT FROM catalog_pins pin JOIN playlists p ON p.id=pin.playlist
      JOIN connections c ON c.id=p.connection
      LEFT JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
      WHERE pin.media=current_media.id AND (p.owner<>$1 OR NOT p.enabled OR c.mode='direct' OR x.enabled IS NOT TRUE)
      OFFSET 0)"#
    );
    let media = format!("FROM current_media WHERE owner=$1 AND visible AND {shown}");
    let recent = include_str!("sql/recent.sql").replace("{shown}", &shown);
    let shelves=[
        ("continueWatching","AND seconds>0 AND kind IN ('vod','episode')","progress_updated DESC NULLS LAST,id DESC"),
        ("liveHistory","AND kind='live' AND live_watched IS NOT NULL","live_watched DESC"),
        ("favorites","AND favorite","id DESC"),("recent","","id DESC")
    ].map(|(name,filter,order)|{let source=if name=="recent"{&recent}else{&media};format!(r#"'{name}',(
    SELECT COALESCE(jsonb_agg(CASE WHEN items."movieId" IS NULL THEN to_jsonb(items)-'movieId' ELSE to_jsonb(items) END),'[]'::jsonb) FROM (
      SELECT id,{TITLE} AS title,kind,category AS "group",seconds,favorite,duration,revision,completed AS watched,
        CASE WHEN kind='vod' AND provider ~ '^tt[0-9]{{7,10}}$' THEN provider END AS "movieId"
      {source} {filter} ORDER BY {order} LIMIT 10
    ) items)"#)}).join(",");
    let mut result: Value = sqlx::query_scalar(&format!("SELECT jsonb_build_object({shelves})"))
        .bind(owner)
        .fetch_one(&app.db)
        .await?;
    let items = result
        .as_object_mut()
        .unwrap()
        .values_mut()
        .flat_map(|v| v.as_array_mut().unwrap())
        .collect();
    attach(&app, owner, items, None, None, true).await?;
    Ok(Json(result).into_response())
}

#[derive(Deserialize, Default)]
#[serde(deny_unknown_fields)]
struct Filters {
    playlist: Option<i32>,
    kind: Option<String>,
    q: Option<String>,
    after: Option<i32>,
}
#[derive(Deserialize, Default)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Window {
    playlist: Option<i32>,
    favorites: Option<bool>,
    custom_group: Option<i32>,
    group: Option<String>,
    now_next: Option<bool>,
    totals: Option<bool>,
    ordered: Option<bool>,
    anchor: Option<i32>,
    after: Option<i32>,
    start: Option<i64>,
    media: Option<i32>,
    number: Option<i32>,
}
// Share only concurrent work. A later request must see changes to visibility,
// group membership, favorites and channel order, even with the same anchor.
type CountRead = OnceCell<ApiResult<(i32, i32)>>;
#[derive(Default)]
pub struct GuideReads(Mutex<HashMap<(i32, GuideCounts), Weak<CountRead>>>);
impl GuideReads {
    fn pending(&self, owner: i32, query: &GuideCounts) -> Arc<CountRead> {
        let mut reads = self.0.lock().unwrap_or_else(|err| err.into_inner());
        reads.retain(|_, read| read.upgrade().is_some_and(|r| !r.initialized()));
        let key = (owner, query.clone());
        if let Some(active) = reads.get(&key).and_then(Weak::upgrade) {
            return active;
        }
        let active = Arc::new(OnceCell::new());
        if reads.len() < 256 {
            reads.insert(key, Arc::downgrade(&active));
        }
        active
    }
}

#[derive(Deserialize, Clone, PartialEq, Eq, Hash)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct GuideCounts {
    playlist: Option<i32>,
    #[serde(default)]
    favorites: bool,
    custom_group: Option<i32>,
    group: Option<String>,
    anchor: i32,
    position: i32,
}
async fn guide_counts(
    State(app): State<Shared>,
    h: HeaderMap,
    Query(q): Query<GuideCounts>,
) -> ApiResult {
    if q.anchor <= 0
        || q.position <= 0
        || q.playlist.is_some_and(|i| i <= 0)
        || q.custom_group.is_some_and(|i| i <= 0)
        || q.group
            .as_ref()
            .is_some_and(|v| v.encode_utf16().count() > 256 || v.contains('\0'))
    {
        return Err(INVALID);
    }
    let owner = profile_id(&app, &h).await?;
    let read = app.guide_reads.pending(owner, &q);
    let (total, preceding) = read
        .get_or_init(|| count_visible(&app, owner, q))
        .await
        .as_ref()
        .map_err(|e| Error(e.0, e.1))?;
    Ok(Json(json!({"total":total,"preceding":preceding})).into_response())
}
async fn count_visible(app: &Shared, owner: i32, q: GuideCounts) -> ApiResult<(i32, i32)> {
    let sql = include_str!("sql/guide-counts.sql")
        .replace("{source}", &source(q.playlist.is_some(), false))
        .replace("{shown}", SHOWN);
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT set_config('statement_timeout',CASE WHEN current_setting('statement_timeout')::interval BETWEEN interval '1 ms' AND interval '3 s' THEN current_setting('statement_timeout') ELSE '3s' END,true)").execute(&mut *tx).await?;
    let (total, preceding) = sqlx::query_as::<_, (i32, i32)>(&sql)
        .bind(owner)
        .bind(q.position)
        .bind(q.playlist)
        .bind(q.favorites)
        .bind(q.group)
        .bind(q.custom_group)
        .bind(q.anchor)
        .persistent(false)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(Error(409, "Guide position changed"))?;
    tx.commit().await?;
    Ok((total, preceding))
}

async fn guide(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Query(mut w): Query<Window>,
) -> ApiResult {
    let number = path.as_str() == "/api/guide/number";
    let channel = path.as_str() == "/api/guide/channel";
    if number != w.number.is_some()
        || channel != w.media.is_some()
        || number == w.start.is_some()
        || w.start.is_some_and(|n| !(0..=253402289999).contains(&n))
        || w.number.is_some_and(|n| !(1..=999999).contains(&n))
        || [w.media, w.custom_group, w.anchor]
            .into_iter()
            .flatten()
            .any(|n| n <= 0)
        || w.group
            .as_ref()
            .is_some_and(|v| v.encode_utf16().count() > 256 || v.contains('\0'))
    {
        return Err(INVALID);
    }
    if number || channel {
        if w.ordered.is_some()
            || w.now_next.is_some()
            || w.anchor.is_some()
            || w.after.is_some()
            || w.totals.is_some()
        {
            return Err(INVALID);
        }
        w.ordered = Some(true);
        w.now_next = Some(true);
        if number {
            w.start = Some(chrono::Utc::now().timestamp())
        }
    }
    let filters = Filters {
        kind: Some("live".into()),
        playlist: w.playlist,
        after: w.after,
        q: None,
    };
    page(&app, profile_id(&app, &h).await?, filters, w).await
}
async fn library(State(app): State<Shared>, h: HeaderMap, Query(f): Query<Filters>) -> ApiResult {
    if !matches!(
        f.kind.as_deref(),
        None | Some(
            "live" | "vod" | "episode" | "radio" | "favorites" | "continue" | "liveHistory"
        )
    ) || f
        .q
        .as_ref()
        .is_some_and(|s| s.encode_utf16().count() > 120 || s.contains('\0'))
    {
        return Err(INVALID);
    }
    page(&app, profile_id(&app, &h).await?, f, Window::default()).await
}
pub(super) fn source(scoped: bool, seek: bool) -> String {
    if !scoped {
        return "current_media".into();
    }
    let join = if seek {
        "JOIN LATERAL (SELECT * FROM media WHERE id=i.media AND owner=p.owner LIMIT 1) m ON true"
    } else {
        "JOIN media m ON m.id=i.media AND m.owner=p.owner"
    };
    format!("(SELECT i.media AS id,m.owner,m.visible,m.seconds,m.revision,m.favorite,m.completed,
               i.title,i.kind,i.category,i.provider,i.duration,m.channel_name,m.channel_number,m.channel_position,m.live_watched
        FROM active_items i JOIN playlists p ON p.id=i.playlist
        {join} WHERE p.enabled AND p.owner=$1 AND p.id=$3) scoped")
}
// Limit each source before merging. A union inside the FROM clause can
// sort every matching channel before serving the first page.
pub(super) const PLAYLIST_SEARCH: [&str; 2] = [
    include_str!("sql/playlist-search.sql"),
    include_str!("sql/quick-search.sql"),
];
async fn page(app: &Shared, owner: i32, f: Filters, w: Window) -> ApiResult {
    let guide = w.start.is_some();
    let limit = if guide { 12 } else { 50 };
    let mut after = f.after.unwrap_or_default();
    if after < 0 || f.playlist.is_some_and(|n| n <= 0) {
        return Err(INVALID);
    }
    let history = f.kind.as_deref() == Some("liveHistory");
    let ordered = if guide {
        w.ordered.unwrap_or(false)
    } else {
        f.kind.as_deref() == Some("live")
    };
    if let Some(anchor) = w.anchor {
        if !ordered || after > 0 {
            return Err(Error(400, "Use an ordered guide without an after cursor"));
        }
        after = sqlx::query_scalar(
            "SELECT coalesce(channel_position,id)-1 FROM current_media WHERE owner=$1 AND id=$2",
        )
        .bind(owner)
        .bind(anchor)
        .fetch_optional(&app.db)
        .await?
        .unwrap_or(0);
    }
    // Only literal SQL fragments enter the query string. Every request field is bound.
    let mut args = PgArguments::default();
    macro_rules! param {
        ($v:expr) => {{
            args.add($v).map_err(|_| INTERNAL)?;
            args.len()
        }};
    }
    param!(owner);
    param!(after);
    if let Some(id) = f.playlist {
        param!(id);
    }
    let query = f.q.filter(|s| !s.is_empty());
    let global_search = query.is_some() && f.playlist.is_none();
    let catalog_kind = matches!(f.kind.as_deref(), None | Some("vod" | "episode"));
    let mut page_kind = String::new();
    let mut filter = format!("owner=$1 AND visible AND {SHOWN}");
    match f.kind.as_deref() {
        Some("favorites") => filter.push_str(" AND favorite"),
        Some("continue") => filter.push_str(" AND seconds>0"),
        Some("liveHistory") => filter.push_str(" AND kind='live' AND live_watched IS NOT NULL"),
        Some(k) if global_search => {
            // Keep the term visible to the planner but pass the kind through
            // the page. Otherwise a dominant kind can make a common term
            // walk every earlier ID instead of seeking into library_kind.
            page_kind = format!(", ${}::text AS media_kind", param!(k));
            filter.push_str(" AND kind=page.media_kind");
        }
        Some(k) => filter.push_str(&format!(" AND kind=${}", param!(k))),
        None => (),
    }
    if let Some(id) = w.media {
        filter.push_str(&format!(" AND id=${}", param!(id)))
    }
    if let Some(number) = w.number {
        filter.push_str(&format!(" AND channel_number=${}", param!(number)))
    }
    if w.favorites == Some(true) {
        filter.push_str(" AND favorite")
    }
    if let Some(group) = &w.group {
        filter.push_str(&format!(" AND category=${}", param!(group)))
    }
    if let Some(custom) = w.custom_group {
        filter.push_str(&format!(" AND id IN (SELECT cm.media FROM channel_group_members cm JOIN channel_groups cg ON cg.id=cm.group_id WHERE cg.owner=$1 AND cg.id=${})",param!(custom)))
    }
    let plain=ordered && f.playlist.is_some() && !sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT 1 FROM current_media WHERE owner=$1 AND visible AND channel_position IS NOT NULL)").bind(owner).fetch_one(&app.db).await?;
    let membership = plain
        && w.favorites != Some(true)
        && w.number.is_none()
        && w.custom_group.is_none()
        && query.is_none();
    let from_clause = source(f.playlist.is_some(), membership);
    let order = if history {
        "live_watched"
    } else if ordered && !plain {
        ORDER
    } else {
        "id"
    };
    let cursor = if global_search { "page.after_id" } else { "$2" };
    let direction = if history && after > 0 { "<" } else { ">" };
    let seek = format!("{order}{direction}{cursor}");
    let key = if history {
        "visit"
    } else if ordered {
        r#""channelPosition""#
    } else {
        "id"
    };
    let sort = if history { "DESC" } else { "ASC" };
    let extra = if history {
        ",live_watched AS visit"
    } else if ordered {
        ",coalesce(channel_position,id) AS \"channelPosition\""
    } else {
        ""
    };
    let count = limit + 1;
    let select = |from: &str| {
        format!(
            r#"SELECT id,{TITLE} AS title,kind,category AS "group",provider AS "providerId",seconds,revision,favorite,duration,completed AS watched{extra}
        FROM {from} WHERE {filter} AND {seek}"#
        )
    };
    // Avoid planning the shared catalog and retirement branches on every
    // keystroke for physical-only libraries. Read eligibility and the page
    // in one snapshot so publication cannot switch storage between them.
    let mut shared = !guide && catalog_kind;
    let mut cleanup = false;
    let search_tx = if query.is_some() {
        let mut tx = app
            .db
            .begin_with("BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY")
            .await?;
        // The fallback cost can trigger JIT even when an ordered probe fills
        // the page. Piggyback the eligibility checks on this existing trip.
        if global_search && catalog_kind {
            let (_, generations, retired) = sqlx::query_as::<_, (String, bool, bool)>(
                "SELECT set_config('jit','off',true),
                 EXISTS(SELECT FROM playlists WHERE owner=$1 AND generation IS NOT NULL),
                 EXISTS(SELECT FROM catalog_retired d JOIN playlists p ON p.id=d.playlist WHERE p.owner=$1)",
            )
            .bind(owner)
            .fetch_one(&mut *tx)
            .await?;
            shared &= generations;
            cleanup = retired;
        } else {
            // For playlist joins avoid sorting common hits in every worker.
            let settings = if f.playlist.is_some() {
                "SELECT set_config('jit','off',true),set_config('max_parallel_workers_per_gather','0',true)"
            } else {
                "SELECT set_config('jit','off',true)"
            };
            sqlx::query(settings).execute(&mut *tx).await?;
        }
        Some(tx)
    } else {
        None
    };
    let sql = if global_search {
        // A lateral cursor keeps rare global searches on the text index even
        // when nearly every entry shares the same title prefix. Both original
        // and edited names live on media, so there is no membership join.
        let term = format!("plainto_tsquery('simple',${})", param!(query.as_deref()));
        let offset = if page_kind.is_empty() {
            ""
        } else {
            " OFFSET (SELECT 0)"
        };
        let search = |source: &str| {
            format!(
                "SELECT /* library.page */ row_to_json(r) FROM page CROSS JOIN LATERAL (
                 {} AND (to_tsvector('simple',title || ' ' || category) @@ {term}
                   OR (kind='live' AND (channel_name IS NOT NULL OR channel_number IS NOT NULL)
                     AND to_tsvector('simple',{TITLE} || ' ' || category) @@ {term}))
                 ORDER BY {order} {sort} LIMIT page.fetch_count{offset}
             ) r ORDER BY r.{key} {sort}",
                select(source)
            )
        };
        let page = format!(
            "WITH page AS MATERIALIZED (SELECT $2::int AS after_id, {count} AS fetch_count{page_kind})"
        );
        let full = search("current_media media");
        if cleanup {
            // During cleanup the text index still includes retired titles.
            // Seek into the gaps between retired ranges. Use the sample
            // only when it covers the entire remaining physical library.
            let probe = include_str!("sql/cleanup-search.sql");
            let small = search("remaining media");
            format!(
                "{page}, {probe}
                SELECT * FROM ({small}) limited WHERE (SELECT covered FROM coverage)
                UNION ALL SELECT * FROM ({full}) normal WHERE NOT (SELECT covered FROM coverage)"
            )
        } else {
            format!("{page} {full}")
        }
    } else if let Some(q) = &query {
        // Search the supplying table directly. Mixing playlist and media
        // columns in one OR makes PostgreSQL visit every membership. The
        // last branch handles edited live names, including original names
        // which have already matched, without returning a channel twice.
        let term = format!("plainto_tsquery('simple',${})", param!(q));
        let original = format!("to_tsvector('simple',title || ' ' || category) @@ {term}");
        let mut prefix = String::new();
        let mut branches = if order == "id" && !history {
            let first = select(include_str!("sql/canonical-search.sql"));
            prefix=format!("WITH first_page AS MATERIALIZED ({first} AND {original} ORDER BY id LIMIT {count}),
                enough AS (SELECT count(*)={count} AS complete FROM first_page)");
            vec![
                "SELECT * FROM first_page WHERE (SELECT complete FROM enough)".to_owned(),
                format!("{} AND {original} AND NOT (SELECT complete FROM enough)",select(PLAYLIST_SEARCH[0])),
                format!("{} AND {original} AND NOT (SELECT complete FROM enough)
                    AND EXISTS(SELECT FROM playlists WHERE id=$3 AND owner=$1 AND enabled AND (quick OR canonical_search))
                    AND EXISTS(SELECT FROM playlist_items i WHERE i.playlist=$3 AND i.media=media.id AND i.usable AND i.uses_media_text OFFSET 0)",select("current_media media")),
            ]
        } else {
            PLAYLIST_SEARCH
                .map(|s| format!("{} AND {original}", select(s)))
                .to_vec()
        };
        if !matches!(f.kind.as_deref(), Some("vod" | "episode" | "radio")) {
            branches.push(format!("{} AND kind='live' AND (channel_name IS NOT NULL OR channel_number IS NOT NULL)
                AND to_tsvector('simple',{TITLE} || ' ' || category) @@ {term} AND NOT ({original})",
                select(&source(true,false))));
        }
        // A literal page size heavily favors an ordered walk even for one
        // rare hit. For scoped joins PostgreSQL 18 also needs a nonconstant
        // zero offset to account for the cost of finding the first page on
        // repetitive titles. The actual cursor still uses the indexed key.
        let union = branches
            .iter()
            .map(|s| {
                format!("({s} ORDER BY {order} {sort} LIMIT (SELECT {count}) OFFSET (SELECT 0))")
            })
            .collect::<Vec<_>>()
            .join(" UNION ALL ");
        format!(
            "SELECT /* library.page */ row_to_json(r) FROM ({prefix} {union}) r ORDER BY r.{key} {sort} LIMIT {count}"
        )
    } else {
        format!(
            "SELECT /* library.page */ row_to_json(r) FROM (
                 {} ORDER BY {order} {sort} LIMIT {count}
             ) r",
            select(&from_clause)
        )
    };
    // In a shared managed catalog only pinned movies have a physical
    // membership. Start from that sparse list even while an earlier copy
    // awaits cleanup. Expanded episodes and live lineups can have additional
    // rows, so those kinds keep their normal membership search.
    let sql = if !guide && f.playlist.is_some() && f.kind.as_deref() == Some("vod") {
        let pinned = select(include_str!("sql/pinned-movies.sql"));
        let term = query.as_ref().map(|_| format!(
            " AND to_tsvector('simple',title || ' ' || category) @@ plainto_tsquery('simple',${})", args.len()
        )).unwrap_or_default();
        format!("WITH managed AS MATERIALIZED (
            SELECT enabled FROM catalog_access WHERE owner=$1 AND id=$3 AND connection IS NOT NULL)
            SELECT * FROM ({sql}) classic WHERE NOT EXISTS(SELECT FROM playlists WHERE id=$3 AND generation IS NOT NULL AND connection IS NOT NULL)
            UNION ALL
            SELECT row_to_json(pin) FROM ({pinned}{term} ORDER BY id LIMIT 51) pin WHERE (SELECT enabled FROM managed)")
    } else {
        sql
    };
    let sql = if shared {
        let mut predicate = String::new();
        if f.kind.is_some() {
            let k = if f.playlist.is_some() { 4 } else { 3 };
            predicate.push_str(&format!(" AND e.kind=${k}"));
        }
        let candidates = if query.is_some() {
            include_str!("sql/compact-search.sql")
                .replace("{run}", include_str!("sql/compact-run.sql"))
                .replace("{search}", "AND (SELECT NOT complete AND NOT pending FROM enough) AND to_tsvector('simple',e.title || ' ' || e.category) @@ plainto_tsquery('simple',{term})")
                .replace("{term}", &format!("${}", args.len()))
        } else {
            include_str!("sql/compact-run.sql").replace("{search}", "")
        };
        let extra = include_str!("sql/compact-page.sql")
            .replace("{candidates}", &candidates)
            .replace("{allowed}", include_str!("sql/compact-allowed.sql"))
            .replace("{predicate}", &predicate)
            .replace(
                "{playlist}",
                if f.playlist.is_some() {
                    "AND p.id=$3"
                } else {
                    ""
                },
            );
        format!(
            "SELECT payload FROM (({sql}) UNION ALL (SELECT row_to_json(q) FROM ({extra}) q)) AS v(payload) ORDER BY (payload->>'id')::int LIMIT 51"
        )
    } else {
        sql
    };
    let page = sqlx::query_scalar_with::<_, Value, _>(&sql, args.clone())
        // A generic plan loses the term frequency that decides between those indexes.
        .persistent(query.is_none());
    let mut rows = if let Some(mut tx) = search_tx {
        let rows = page.fetch_all(&mut *tx).await?;
        tx.commit().await?;
        rows
    } else {
        page.fetch_all(&app.db).await?
    };
    if query.is_some() && rows.iter().any(|r| r["title"].is_null()) {
        return Err(INDEXING);
    }
    let more = rows.len() > limit;
    rows.truncate(limit);
    attach(
        app,
        owner,
        rows.iter_mut().collect(),
        f.playlist,
        w.start,
        w.now_next.unwrap_or(!guide),
    )
    .await?;
    let next = if more {
        rows[limit - 1][if history {
            "visit"
        } else if ordered {
            "channelPosition"
        } else {
            "id"
        }]
        .clone()
    } else {
        Value::Null
    };
    let mut result = json!({"next":next});
    result["items"] = Value::Array(rows);
    if w.totals == Some(true) {
        let from = if membership {
            "(SELECT i.media AS id,p.owner,p.enabled AS visible,i.kind,i.category FROM active_items i JOIN playlists p ON p.id=i.playlist WHERE p.id=$3) memberships"
        } else {
            &from_clause
        };
        let totals = format!(
            "SELECT /* guide.totals */ count(*)::int, count(*) FILTER (WHERE {order}<=$2)::int
             FROM {from} WHERE {filter}"
        );
        let plain_totals = ordered
            && w.favorites != Some(true)
            && w.number.is_none()
            && w.custom_group.is_none()
            && w.group.is_none()
            && w.media.is_none()
            && (plain || f.playlist.is_none());
        let summary: Option<(i32, i32)> = if plain_totals {
            sqlx::query_as(include_str!("sql/guide-totals.sql"))
                .bind(owner)
                .bind(after)
                .bind(f.playlist)
                .persistent(false)
                .fetch_optional(&app.db)
                .await?
        } else {
            None
        };
        let (total, preceding) = match summary {
            Some(counts) => counts,
            None => {
                sqlx::query_as_with::<_, (i32, i32), _>(&totals, args.clone())
                    .fetch_one(&app.db)
                    .await?
            }
        };
        result["total"] = json!(total);
        result["preceding"] = json!(preceding);
    }
    if guide && after > 0 {
        let previous = format!(
            "SELECT /* guide.previous */ {order} FROM {from_clause} WHERE {filter}
             AND {order}<=$2 ORDER BY {order} DESC LIMIT {count}"
        );
        let earlier = sqlx::query_scalar_with::<_, i32, _>(&previous, args)
            .fetch_all(&app.db)
            .await?;
        result["previous"] = if earlier.is_empty() {
            Value::Null
        } else {
            json!(earlier.get(limit).copied().unwrap_or(0))
        };
    }
    Ok(Json(result).into_response())
}
