use crate::{Shared, api::*, auth::scoped, connections::decrypt};
use axum::{
    Json,
    extract::{DefaultBodyLimit, Path, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/connections/{id}/direct", "post", post(direct));
    r.add(
        "/api/connections/{id}/direct-layout",
        "put",
        put(layout).layer(DefaultBodyLimit::max(1024 * 1024)),
    );
    r.add(
        "/api/connections/{id}/direct-activity",
        "post",
        post(activity),
    );
    r.add("/api/connections/{id}/direct-activity", "put", put(save));
    r.add("/api/connections/{id}/addon-hidden", "put", put(hidden));
}
pub const MISSING: Error = Error(404, "Provider unavailable");
const RELOAD: Error = Error(409, "Reload connection");
const PRIVATE: [(&str, &str); 1] = [("cache-control", "private, no-store")];
pub async fn service(
    conn: &mut PgConnection,
    profile: i32,
    id: i32,
    lock: bool,
) -> ApiResult<Value> {
    let clause = if lock { "FOR UPDATE OF c,x" } else { "" };
    sqlx::query_scalar::<_,Value>(&format!(r#"SELECT row_to_json(t) FROM (
        SELECT c.secret,c.kind,c.revision,c.identity,c.parts,c.capacity,x.direct_layout AS layout,
        c.owner IS NOT NULL AND c.provider_progress AS "providerProgress"
        FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.id=$2 AND c.mode='direct' AND c.expose
        AND c.kind IN ('jellyfin','emby','plex','addon','m3u','xtream','debrid','alldebrid','premiumize','torbox') {clause}) t"#))
        .bind(profile).bind(id).fetch_optional(conn).await?.ok_or(MISSING)
}
async fn direct(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    let profile = scoped(&app, &h).await?.0;
    let row = service(&mut *app.db.acquire().await?, profile, id, false).await?;
    let endpoint = decrypt(&app, row["secret"].as_str().ok_or(INTERNAL)?)?;
    let url = nuvora_iptv::direct(endpoint["url"].as_str().ok_or(MISSING)?).ok_or(MISSING)?;
    let mut result = json!({"url":endpoint["url"],"revision":row["revision"]});
    let kind = row["kind"].as_str().ok_or(MISSING)?;
    let fields: &[&str] = match kind {
        "addon" => &["playlist"],
        "plex" | "jellyfin" | "emby" => {
            result["url"] = json!(url.origin().ascii_serialization());
            result["providerProgress"] = row["providerProgress"].clone();
            &["username", "key"]
        }
        _ => {
            for k in ["identity", "layout", "parts"] {
                result[k] = row[k].clone()
            }
            match kind {
                "xtream" => &["username", "password", "guide"],
                "m3u" => &["guide"],
                _ => &["key"],
            }
        }
    };
    for k in fields {
        if let Some(value) = endpoint.get(*k) {
            result[*k] = value.clone()
        }
    }
    Ok((PRIVATE, Json(result)).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Layout {
    revision: i32,
    layout: Value,
}
async fn layout(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Layout>,
) -> ApiResult {
    let (profile, user) = scoped(&app, &h).await?;
    if user["canEdit"] != true {
        return Err(Error(403, "Profile settings are locked"));
    }
    if !nuvora_providers::valid_layout(&q.layout) {
        return Err(Error(400, "Review the group selection"));
    }
    sqlx::query(include_str!("sql/connection-layout.sql"))
        .bind(profile)
        .bind(id)
        .bind(q.revision)
        .bind(q.layout)
        .fetch_optional(&app.db)
        .await?
        .ok_or(MISSING)?;
    Ok(Json(json!({"ok":true})).into_response())
}
async fn hidden(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let (profile, user) = scoped(&app, &h).await?;
    if user["canEdit"] != true || !nuvora_providers::valid_filters(&v["hidden"]) {
        return Err(MISSING);
    }
    let rev = v["revision"]
        .as_i64()
        .and_then(|n| i32::try_from(n).ok())
        .ok_or(MISSING)?;
    sqlx::query("UPDATE profile_connections x SET addon_hidden=$1::jsonb FROM connections c WHERE c.id=x.connection AND x.profile=$2 AND c.id=$3 AND c.kind='addon' AND c.revision=$4 RETURNING x.connection")
        .bind(&v["hidden"]).bind(profile).bind(id).bind(rev).fetch_optional(&app.db).await?.ok_or(MISSING)?;
    Ok(Json(json!({"saved":true})).into_response())
}
fn reference(v: &str) -> bool {
    v.len() == 64
        && v.bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Cursor {
    revision: i32,
    #[serde(default, deserialize_with = "optional")]
    after: Option<String>,
}
async fn activity(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let profile = scoped(&app, &h).await?.0;
    let row = service(&mut *app.db.acquire().await?, profile, id, false).await?;
    let q: Cursor = serde_json::from_value(v).map_err(|_| RELOAD)?;
    if row["revision"] != q.revision || q.after.as_deref().is_some_and(|s| !reference(s)) {
        return Err(RELOAD);
    }
    let items=sqlx::query_scalar::<_,Value>("SELECT row_to_json(t) FROM (SELECT ref,revision,seconds,completed,favorite,(extract(epoch from visited)*1000000)::bigint::float8 AS visited FROM direct_activity WHERE owner=$1 AND service=$2::text::uuid AND ref>$3 ORDER BY ref LIMIT 250) t")
        .bind(profile).bind(row["identity"].as_str()).bind(q.after.unwrap_or_default()).fetch_all(&app.db).await?;
    Ok((PRIVATE, Json(json!({"items":items}))).into_response())
}
#[derive(Deserialize)]
#[serde(untagged, deny_unknown_fields)]
enum Activity {
    Favorite {
        favorite: bool,
    },
    Visit {
        visited: bool,
    },
    Position {
        position: i32,
        seconds: f64,
        completed: bool,
    },
}
async fn save(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(mut v): Body<Value>,
) -> ApiResult {
    let bad = || Error(400, "Invalid activity");
    let profile = scoped(&app, &h).await?.0;
    let row = service(&mut *app.db.acquire().await?, profile, id, false).await?;
    let fields = v.as_object_mut().ok_or_else(bad)?;
    let key = fields.remove("ref").ok_or_else(bad)?;
    let key = key.as_str().filter(|s| reference(s)).ok_or_else(bad)?;
    let rev = fields
        .remove("revision")
        .and_then(|x| x.as_i64())
        .and_then(|n| i32::try_from(n).ok())
        .ok_or_else(bad)?;
    if row["revision"] != rev {
        return Err(RELOAD);
    }
    let (position, fav, visit, seconds, completed) =
        match serde_json::from_value(v).map_err(|_| bad())? {
            Activity::Favorite { favorite } => (None, Some(favorite), false, 0., false),
            Activity::Visit { visited: true } => (None, None, true, 0., false),
            Activity::Position {
                position,
                seconds,
                completed,
            } if position >= 0 && (0.0..=31536000.).contains(&seconds) => {
                (Some(position), None, false, seconds, completed)
            }
            _ => return Err(bad()),
        };
    let revision: i32 = sqlx::query_scalar(include_str!("sql/connection-activity.sql"))
        .bind(profile)
        .bind(key)
        .bind(position)
        .bind(fav)
        .bind(visit)
        .bind(seconds)
        .bind(completed)
        .bind(id)
        .bind(rev)
        .fetch_optional(&app.db)
        .await?
        .ok_or(Error(409, "Reload playback progress"))?;
    Ok(Json(json!({"revision":revision})).into_response())
}
