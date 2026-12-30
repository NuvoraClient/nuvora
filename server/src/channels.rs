use crate::{
    Shared,
    api::*,
    auth::{access, scoped},
    devices::display_name,
};
use axum::{
    Json,
    extract::{DefaultBodyLimit, Path, Query, State},
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{PgConnection, Postgres, Transaction};
type Tx = Transaction<'static, Postgres>;
pub fn register(r: &mut Routes) {
    r.add("/api/media/{id}/channel", "get", get(label));
    r.add("/api/media/{id}/channel", "put", put(rename));
    r.add("/api/media/{id}/logo", "get", get(logo));
    r.add(
        "/api/media/{id}/logo",
        "put",
        put(save_logo).layer(DefaultBodyLimit::max(65 * 1024)),
    );
    r.add("/api/channel-logos", "post", post(logos));
    r.add("/api/media-artwork", "post", post(artwork));
    r.add("/api/guide/order", "put", put(reorder));
    r.add("/api/guide/hidden", "get", get(hidden));
    r.add("/api/guide/hidden", "post", post(hide));
    r.add("/api/guide/hidden/{id}", "delete", delete(unhide));
    r.add("/api/channel-groups", "get", get(groups));
    r.add("/api/channel-groups", "post", post(create));
    r.add("/api/channel-groups/{id}", "put", put(rename_group));
    r.add("/api/channel-groups/{id}", "delete", delete(remove_group));
    r.add(
        "/api/channel-groups/{id}/members/{media}",
        "put",
        put(membership),
    );
}
const NO_CHANNEL: Error = Error(404, "Live channel unavailable");
const DENIED: Error = Error(403, "Settings are managed by your administrator");
const CONFLICT: Error = Error(409, "Review your channel groups again");

pub async fn edit(app: &Shared, h: &HeaderMap) -> ApiResult<(i32, Tx)> {
    let (owner, user) = scoped(app, h).await?;
    if user["canEdit"] != true {
        return Err(DENIED);
    }
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR UPDATE")
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(SIGN_IN)?;
    sqlx::query("SELECT 1 FROM sessions s JOIN profile_access x ON x.account=s.account AND x.profile=s.profile
        JOIN accounts a ON a.id=s.account WHERE s.digest=$1 AND s.profile=$2 AND x.settings AND NOT a.disabled AND s.expires>now()")
        .bind(access(h)).bind(owner).fetch_optional(&mut *tx).await?.ok_or(DENIED)?;
    Ok((owner, tx))
}
async fn done(tx: Tx) -> ApiResult {
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
fn check(id: i32, playlist: Option<i32>) -> ApiResult<()> {
    if id <= 0 || playlist.is_some_and(|v| v <= 0) {
        return Err(INVALID);
    }
    Ok(())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Scope {
    playlist: Option<i32>,
}
async fn read_label(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    playlist: Option<i32>,
) -> ApiResult<Value> {
    check(id, playlist)?;
    sqlx::query_scalar::<_,Value>(r#"SELECT row_to_json(t) FROM (
        SELECT CASE WHEN $3::int IS NULL THEN m.title ELSE i.title END AS original,
        m.channel_name AS name,m.channel_number AS number,m.channel_version AS revision,
        CASE WHEN $3 IS NULL THEN m.category ELSE i.category END AS category
        FROM media m LEFT JOIN active_items i ON i.media=m.id AND i.playlist=$3
        LEFT JOIN playlists p ON p.id=i.playlist
        WHERE m.owner=$1 AND m.id=$2 AND m.visible AND
        (CASE WHEN $3 IS NULL THEN m.kind='live' ELSE i.kind='live' AND p.owner=m.owner AND p.enabled END)
        ) t"#).bind(owner).bind(id).bind(playlist).fetch_optional(conn).await?.ok_or(NO_CHANNEL)
}
async fn label(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Scope>,
) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    let mut result = read_label(&mut *app.db.acquire().await?, owner, id, q.playlist).await?;
    result.as_object_mut().unwrap().remove("category");
    Ok(Json(result).into_response())
}
pub fn nullable<'de, D: serde::Deserializer<'de>, T: Deserialize<'de>>(
    d: D,
) -> Result<Option<T>, D::Error> {
    Option::<T>::deserialize(d)
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Label {
    revision: i32,
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
    #[serde(deserialize_with = "nullable")]
    name: Option<String>,
    #[serde(deserialize_with = "nullable")]
    number: Option<i32>,
}
async fn rename(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Label>,
) -> ApiResult {
    if !(0..i32::MAX).contains(&q.revision)
        || q.number.is_some_and(|n| !(1..=999999).contains(&n))
        || q.name.as_ref().is_some_and(|s| {
            s.is_empty()
                || s.encode_utf16().count() > 80
                || s.chars()
                    .any(|c| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}'))
        })
    {
        return Err(INVALID);
    }
    let name = q.name.as_deref().map(str::trim);
    if name == Some("") {
        return Err(Error(400, "Enter a channel name or use null"));
    }
    let (owner, mut tx) = edit(&app, &h).await?;
    if read_label(&mut tx, owner, id, q.playlist).await?["revision"] != q.revision {
        return Err(Error(409, "Channel changed. Review it again."));
    }
    if let Some(number) = q.number
        && sqlx::query("SELECT id FROM media WHERE owner=$1 AND id<>$2 AND channel_number=$3")
            .bind(owner)
            .bind(id)
            .bind(number)
            .fetch_optional(&mut *tx)
            .await?
            .is_some()
    {
        return Err(Error(409, "Channel number is already assigned"));
    }
    sqlx::query("UPDATE media SET channel_name=$3,channel_number=$4,channel_version=channel_version+1 WHERE owner=$1 AND id=$2")
        .bind(owner).bind(id).bind(name).bind(q.number).execute(&mut *tx).await?;
    done(tx).await
}
async fn read_logo(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    playlist: Option<i32>,
) -> ApiResult<(i32, Option<String>, Option<String>, i32)> {
    check(id, playlist)?;
    sqlx::query_as("SELECT coalesce(l.revision,0),l.pixels,i.logo,p.id
        FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
        LEFT JOIN channel_logos l ON l.media=m.id WHERE m.owner=$1 AND p.owner=m.owner AND m.visible AND p.enabled AND m.id=$2
        AND i.kind='live' AND CASE WHEN $3::int IS NULL THEN m.kind='live' ELSE p.id=$3 END
        ORDER BY p.quick DESC,p.id LIMIT 1").bind(owner).bind(id).bind(playlist).fetch_optional(conn).await?.ok_or(NO_CHANNEL)
}
async fn logo(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Scope>,
) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    let (revision, pixels, cipher, list) =
        read_logo(&mut *app.db.acquire().await?, owner, id, q.playlist).await?;
    let provider = match cipher {
        Some(c) => crate::art::issue(&app, &h, list, &c)?,
        None => None,
    };
    Ok(Json(json!({"revision":revision,"pixels":pixels,"provider":provider})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Logo {
    revision: i32,
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
    #[serde(deserialize_with = "nullable")]
    pixels: Option<String>,
}
async fn save_logo(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Logo>,
) -> ApiResult {
    if !(0..i32::MAX).contains(&q.revision)
        || q.pixels.as_ref().is_some_and(|s| {
            s.len() != 32768
                || !s
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"+/".contains(&b))
        })
    {
        return Err(INVALID);
    }
    let (owner, mut tx) = edit(&app, &h).await?;
    let (revision, pixels, _, _) = read_logo(&mut tx, owner, id, q.playlist).await?;
    if revision != q.revision {
        return Err(Error(409, "Channel logo changed. Review it again."));
    }
    if q.pixels.is_some()&&pixels.is_none()&&sqlx::query("SELECT 1 FROM channel_logos l JOIN media m ON m.id=l.media WHERE m.owner=$1 AND l.pixels IS NOT NULL OFFSET 1023 LIMIT 1").bind(owner).fetch_optional(&mut *tx).await?.is_some(){
        return Err(Error(422,"Remove another logo first"))
    }
    sqlx::query(
        "INSERT INTO channel_logos(media,revision,pixels) VALUES($1,$2,$3)
      ON CONFLICT(media) DO UPDATE SET revision=excluded.revision,pixels=excluded.pixels",
    )
    .bind(id)
    .bind(revision + 1)
    .bind(q.pixels)
    .execute(&mut *tx)
    .await?;
    done(tx).await
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Page {
    ids: Vec<i32>,
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
}
impl Page {
    fn check(&self) -> ApiResult<()> {
        if !(1..=50).contains(&self.ids.len()) || self.ids.iter().any(|id| *id <= 0) {
            return Err(INVALID);
        }
        check(1, self.playlist)
    }
}
async fn logos(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Page>) -> ApiResult {
    q.check()?;
    let owner = scoped(&app, &h).await?.0;
    let items=sqlx::query_scalar::<_,Value>("SELECT row_to_json(t) FROM (
        SELECT m.id,l.revision,l.pixels FROM media m JOIN channel_logos l ON l.media=m.id
        WHERE m.owner=$1 AND m.visible AND m.id=ANY($2::int[]) AND l.pixels IS NOT NULL AND
        CASE WHEN $3::int IS NULL THEN m.kind='live' ELSE EXISTS(SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist
            WHERE p.owner=m.owner AND p.enabled AND p.id=$3 AND i.media=m.id AND i.kind='live') END) t")
        .bind(owner).bind(q.ids).bind(q.playlist).fetch_all(&app.db).await?;
    Ok(Json(json!({"items":items})).into_response())
}
async fn artwork(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Page>) -> ApiResult {
    q.check()?;
    let owner = scoped(&app, &h).await?.0;
    let rows = sqlx::query_as::<_, (i32, String, i32)>(
        "(SELECT DISTINCT ON (m.id) m.id,i.logo,p.id
        FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
        WHERE m.owner=$1 AND p.owner=m.owner AND m.visible AND p.enabled AND m.id=ANY($2::int[])
        AND i.logo IS NOT NULL AND CASE WHEN $3::int IS NULL THEN m.kind=i.kind ELSE p.id=$3 END
        ORDER BY m.id,p.quick DESC,p.id)
        UNION ALL
        SELECT DISTINCT v.id,v.logo,v.playlist FROM unnest($2::int[]) q(id)
        JOIN catalog_ranges r ON q.id BETWEEN r.lo+r.delta AND r.hi+r.delta
        JOIN catalog_available v ON v.playlist=r.playlist AND v.slot=q.id-r.delta AND v.id=q.id
        WHERE v.owner=$1 AND v.enabled AND v.usable AND v.logo IS NOT NULL AND ($3::int IS NULL OR v.playlist=$3)",
    )
    .bind(owner)
    .bind(q.ids)
    .bind(q.playlist)
    .fetch_all(&app.db)
    .await?;
    let mut items = vec![];
    for (id, cipher, list) in rows {
        if let Some(url) = crate::art::issue(&app, &h, list, &cipher)? {
            items.push(json!({"id":id,"url":url}))
        }
    }
    Ok(Json(json!({"items":items})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Slot {
    id: i32,
    position: i32,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Move {
    source: Slot,
    target: Slot,
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
}
async fn reorder(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Move>) -> ApiResult {
    let (a, b) = (q.source, q.target);
    check(a.id, q.playlist)?;
    check(b.id, None)?;
    if a.position <= 0 || b.position <= 0 {
        return Err(INVALID);
    }
    if a.id == b.id || a.position == b.position {
        return Err(Error(400, "Choose two different channels"));
    }
    let (owner, mut tx) = edit(&app, &h).await?;
    let rows=sqlx::query("SELECT m.id FROM media m
        LEFT JOIN active_items i ON i.media=m.id AND i.playlist=$6
        LEFT JOIN playlists p ON p.id=i.playlist
        WHERE m.owner=$1 AND m.visible AND (CASE WHEN $6::int IS NULL THEN m.kind='live' ELSE i.kind='live' AND p.owner=m.owner AND p.enabled END)
        AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND (CASE WHEN $6 IS NULL THEN m.category ELSE i.category END) NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)
        AND ((m.id=$2 AND coalesce(m.channel_position,m.id)=$3) OR (m.id=$4 AND coalesce(m.channel_position,m.id)=$5))")
        .bind(owner).bind(a.id).bind(a.position).bind(b.id).bind(b.position).bind(q.playlist).fetch_all(&mut *tx).await?;
    if rows.len() != 2 {
        return Err(Error(409, "Channels changed. Review the guide again."));
    }
    sqlx::query("UPDATE media SET channel_position=CASE WHEN id=$2 THEN $3::int ELSE coalesce(channel_position,id)+$4::int END
         WHERE owner=$1 AND coalesce(channel_position,id) BETWEEN $5 AND $6")
        .bind(owner).bind(a.id).bind(b.position).bind(if a.position<b.position{-1}else{1})
        .bind(a.position.min(b.position)).bind(a.position.max(b.position)).execute(&mut *tx).await?;
    done(tx).await
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Cursor {
    before: Option<i32>,
}
async fn hidden(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Cursor>) -> ApiResult {
    check(1, q.before)?;
    let owner = scoped(&app, &h).await?.0;
    let mut items = sqlx::query_scalar::<_, Value>(
        "SELECT row_to_json(t) FROM (SELECT id,media,name FROM hidden_channels WHERE owner=$1
        AND ($2::int IS NULL OR id<$2) ORDER BY id DESC LIMIT 51) t",
    )
    .bind(owner)
    .bind(q.before)
    .fetch_all(&app.db)
    .await?;
    let more = items.len() > 50;
    items.truncate(50);
    Ok(Json(json!({"items":items,"more":more})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Hide {
    media: i32,
    #[serde(default, deserialize_with = "optional")]
    playlist: Option<i32>,
    #[serde(default, deserialize_with = "optional")]
    group: Option<String>,
}
async fn hide(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Hide>) -> ApiResult {
    if q.group
        .as_ref()
        .is_some_and(|g| g.encode_utf16().count() > 256 || g.contains('\0'))
    {
        return Err(INVALID);
    }
    let (owner, mut tx) = edit(&app, &h).await?;
    let label = read_label(&mut tx, owner, q.media, q.playlist).await?;
    let (media, name) = if let Some(group) = q.group {
        if label["category"] != group {
            return Err(Error(409, "Channel group changed"));
        }
        (None, group)
    } else {
        let number = label["number"]
            .as_i64()
            .map(|n| format!("{n} · "))
            .unwrap_or_default();
        (
            Some(q.media),
            number
                + label["name"]
                    .as_str()
                    .unwrap_or_else(|| label["original"].as_str().unwrap()),
        )
    };
    sqlx::query("INSERT INTO hidden_channels(owner,media,name) VALUES($1,$2,$3) ON CONFLICT DO NOTHING RETURNING id")
        .bind(owner).bind(media).bind(name).fetch_optional(&mut *tx).await?.ok_or(Error(409,"Already hidden"))?;
    done(tx).await
}
async fn unhide(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    check(id, None)?;
    let (owner, mut tx) = edit(&app, &h).await?;
    sqlx::query("DELETE FROM hidden_channels WHERE owner=$1 AND id=$2 RETURNING id")
        .bind(owner)
        .bind(id)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(Error(404, "Hidden entry unavailable"))?;
    done(tx).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Media {
    media: Option<i32>,
}
async fn groups(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Media>) -> ApiResult {
    check(1, q.media)?;
    let owner = scoped(&app, &h).await?.0;
    let groups = sqlx::query_scalar::<_, Value>(
        "SELECT row_to_json(t) FROM (SELECT g.id,g.name,g.revision,cm.media IS NOT NULL AS member
        FROM channel_groups g LEFT JOIN channel_group_members cm ON cm.group_id=g.id AND cm.media=$2
        WHERE g.owner=$1 ORDER BY g.id) t",
    )
    .bind(owner)
    .bind(q.media)
    .fetch_all(&app.db)
    .await?;
    Ok(Json(json!({"groups":groups})).into_response())
}
async fn set_member(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    media: i32,
    member: bool,
) -> ApiResult<()> {
    check(media, None)?;
    sqlx::query("SELECT 1 FROM media m WHERE m.owner=$1 AND m.id=$2 AND (NOT $3::boolean OR (m.visible AND EXISTS(
        SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist WHERE i.media=m.id AND i.kind='live' AND p.owner=m.owner AND p.enabled)))")
        .bind(owner).bind(media).bind(member).fetch_optional(&mut *conn).await?.ok_or(CONFLICT)?;
    let query = if member {
        "INSERT INTO channel_group_members(group_id,media) VALUES($1,$2) ON CONFLICT DO NOTHING"
    } else {
        "DELETE FROM channel_group_members WHERE group_id=$1 AND media=$2"
    };
    sqlx::query(query)
        .bind(id)
        .bind(media)
        .execute(conn)
        .await?;
    Ok(())
}
fn group_name(s: &str) -> ApiResult<&str> {
    if !display_name(s.trim()) {
        return Err(Error(400, "Invalid channel group name"));
    }
    Ok(s.trim())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Create {
    name: String,
    #[serde(default, deserialize_with = "optional")]
    media: Option<i32>,
}
async fn create(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Create>) -> ApiResult {
    let (owner, mut tx) = edit(&app, &h).await?;
    let id:i32=sqlx::query_scalar("INSERT INTO channel_groups(owner,name) SELECT $1,$2 WHERE (SELECT count(*) FROM channel_groups WHERE owner=$1)<100 ON CONFLICT DO NOTHING RETURNING id")
        .bind(owner).bind(group_name(&q.name)?).fetch_optional(&mut *tx).await?.ok_or(CONFLICT)?;
    if let Some(media) = q.media {
        set_member(&mut tx, owner, id, media, true).await?
    }
    tx.commit().await?;
    Ok(Json(json!({"id":id})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Rename {
    revision: i32,
    name: String,
}
async fn rename_group(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Rename>,
) -> ApiResult {
    check(id, Some(q.revision))?;
    let (owner, mut tx) = edit(&app, &h).await?;
    sqlx::query("UPDATE channel_groups SET name=$4,revision=revision+1 WHERE owner=$1 AND id=$2 AND revision=$3 AND NOT EXISTS(
        SELECT 1 FROM channel_groups WHERE owner=$1 AND id<>$2 AND name=$4) RETURNING id")
        .bind(owner).bind(id).bind(q.revision).bind(group_name(&q.name)?).fetch_optional(&mut *tx).await?.ok_or(CONFLICT)?;
    done(tx).await
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Revision {
    revision: i32,
}
async fn remove_group(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Revision>,
) -> ApiResult {
    check(id, Some(q.revision))?;
    let (owner, mut tx) = edit(&app, &h).await?;
    sqlx::query("DELETE FROM channel_groups WHERE owner=$1 AND id=$2 AND revision=$3 RETURNING id")
        .bind(owner)
        .bind(id)
        .bind(q.revision)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(CONFLICT)?;
    done(tx).await
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Member {
    revision: i32,
    member: bool,
}
async fn membership(
    State(app): State<Shared>,
    h: HeaderMap,
    Path((id, media)): Path<(i32, i32)>,
    Body(q): Body<Member>,
) -> ApiResult {
    check(id, Some(q.revision))?;
    let (owner, mut tx) = edit(&app, &h).await?;
    sqlx::query("UPDATE channel_groups SET revision=revision+1 WHERE owner=$1 AND id=$2 AND revision=$3 RETURNING id")
        .bind(owner).bind(id).bind(q.revision).fetch_optional(&mut *tx).await?.ok_or(CONFLICT)?;
    set_member(&mut tx, owner, id, media, q.member).await?;
    done(tx).await
}
