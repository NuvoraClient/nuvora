use crate::{
    Shared,
    api::*,
    auth::scoped,
    devices::display_name,
    ingest::{ANALYZE_MEDIA, BULK_ROWS, lock, owner},
    library::pattern,
};
use axum::{
    Json,
    extract::{DefaultBodyLimit, MatchedPath, Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;
use std::collections::HashSet;

pub fn register(r: &mut Routes) {
    r.add("/api/playlists", "get", get(list));
    r.add("/api/profile-playlists", "get", get(list));
    r.add("/api/guide/playlists", "get", get(guide));
    r.add("/api/playlists", "post", post(create));
    r.add("/api/playlists/{id}", "put", put(update));
    r.add("/api/playlists/{id}", "delete", delete(remove));
    r.add(
        "/api/playlists/order",
        "put",
        put(reorder).layer(DefaultBodyLimit::max(256 * 1024)),
    );
    r.add("/api/playlists/{id}/groups", "get", get(groups));
    r.add("/api/playlists/{id}/groups", "put", put(select));
    r.add("/api/playlists/{id}/group-order", "put", put(group_order));
    r.add("/api/playlists/{id}/shows", "get", get(shows));
}

const STALE: Error = Error(409, "Playlists changed. Review them again.");
const RELOAD: Error = Error(409, "Reload the playlist");
const LOCKED: Error = Error(403, "Profile settings are locked");
const AFFECTED: &str = "CREATE TEMP TABLE affected(media integer PRIMARY KEY) ON COMMIT DROP";
#[derive(Deserialize)]
struct Picker {
    picker: Option<String>,
}
async fn list(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Query(q): Query<Picker>,
) -> ApiResult {
    let assigned = path.as_str() == "/api/profile-playlists";
    let owner = if assigned {
        scoped(&app, &h).await?.0
    } else {
        owner(&app, &h).await?
    };
    let query = if q.picker.as_deref() == Some("1") {
        include_str!("sql/picker.sql")
    } else {
        include_str!("sql/playlists.sql")
    };
    let rows = sqlx::query_scalar::<_, Value>(&format!("SELECT row_to_json(t) FROM ({query}) t"))
        .bind(owner)
        .bind(assigned)
        .fetch_all(&app.db)
        .await?;
    Ok(Json(rows).into_response())
}
async fn guide(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let owner = scoped(&app, &h).await?.0;
    let rows = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/guide-playlists.sql"),
        ") t"
    ))
    .bind(owner)
    .fetch_all(&app.db)
    .await?;
    Ok(Json(json!({"items":rows})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Order {
    expected: Vec<i32>,
    order: Vec<i32>,
}
async fn reorder(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Order>) -> ApiResult {
    let owner = owner(&app, &h).await?;
    for ids in [&q.expected, &q.order] {
        if !(1..=10000).contains(&ids.len()) || ids.iter().any(|n| *n <= 0) {
            return Err(INVALID);
        }
    }
    let mut ids: HashSet<_> = q.expected.iter().collect();
    if ids.len() != q.expected.len()
        || ids.len() != q.order.len()
        || !q.order.iter().all(|id| ids.remove(id))
    {
        return Err(Error(400, "Provide every playlist once"));
    }
    let mut tx = app.db.begin().await?;
    lock(&mut tx, owner, &h).await?;
    let current = sqlx::query_scalar::<_, i32>(include_str!("sql/current-order.sql"))
        .bind(owner)
        .bind(q.expected.len() as i64 + 1)
        .fetch_all(&mut *tx)
        .await?;
    if current != q.expected {
        return Err(STALE);
    }
    sqlx::query(include_str!("sql/reorder.sql"))
        .bind(owner)
        .bind(&q.order)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(Json(json!({"order":q.order})).into_response())
}

async fn reconcile(conn: &mut PgConnection) -> ApiResult<()> {
    sqlx::query(include_str!("sql/prune.sql"))
        .execute(&mut *conn)
        .await?;
    sqlx::query(include_str!("sql/reconcile.sql"))
        .execute(conn)
        .await?;
    Ok(())
}
const ALL_KINDS: &[&str] = &["live", "radio", "vod", "episode"];
async fn selection(conn: &mut PgConnection, id: i32, kinds: &[&str]) -> ApiResult<()> {
    sqlx::query(include_str!("sql/selection.sql"))
        .bind(id)
        .bind(kinds)
        .persistent(false)
        .execute(conn)
        .await?;
    Ok(())
}
async fn publish(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    upload: &str,
    append: bool,
    kinds: &[&str],
) -> ApiResult<()> {
    sqlx::query(
        "SELECT 1 FROM playlist_uploads WHERE owner=$1 AND token=$2 AND expires>now() FOR UPDATE",
    )
    .bind(owner)
    .bind(upload)
    .fetch_optional(&mut *conn)
    .await?
    .ok_or(Error(409, "Choose the playlist again"))?;
    if append {
        if sqlx::query("SELECT 1 FROM playlist_stage WHERE upload=$1 AND (metadata->>'kind' IS DISTINCT FROM 'episode' OR metadata ? 'showRef') LIMIT 1")
            .bind(upload).fetch_optional(&mut *conn).await?.is_some(){return Err(Error(400,"Expected episodes"))}
        sqlx::query(include_str!("sql/append-media.sql"))
            .bind(owner)
            .bind(upload)
            .execute(&mut *conn)
            .await?;
        sqlx::query(include_str!("sql/append.sql"))
            .bind(owner)
            .bind(upload)
            .bind(id)
            .execute(&mut *conn)
            .await?;
        sqlx::query("ANALYZE affected").execute(&mut *conn).await?;
        sqlx::query(include_str!("sql/append-selection.sql"))
            .bind(id)
            .execute(&mut *conn)
            .await?;
    } else {
        // A partial series catalog has shows only. Episodes are expanded on demand.
        if kinds != ["episode"] {
            sqlx::query(include_str!("sql/publish-media.sql"))
                .bind(owner)
                .bind(upload)
                .execute(&mut *conn)
                .await?;
        }
        replace_memberships(conn, owner, id, upload, kinds).await?;
    }
    sqlx::query("DELETE FROM playlist_uploads WHERE token=$1 AND owner=$2")
        .bind(upload)
        .bind(owner)
        .execute(conn)
        .await?;
    Ok(())
}

// Keep the prior publication visible until every difference and group
// selection has been applied. The temporary sets never leave this transaction.
async fn replace_memberships(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    upload: &str,
    kinds: &[&str],
) -> ApiResult<()> {
    let shows = kinds.contains(&"episode");
    let series_only = kinds == ["episode"];
    sqlx::query(include_str!("sql/stage-shows.sql"))
        .bind(id)
        .bind(upload)
        .bind(shows)
        .execute(&mut *conn)
        .await?;
    sqlx::query("ANALYZE incoming_shows")
        .execute(&mut *conn)
        .await?;
    sqlx::query(include_str!("sql/lineup.sql"))
        .bind(owner)
        .bind(upload)
        .bind(id)
        .bind(!series_only)
        .execute(&mut *conn)
        .await?;
    sqlx::query("ANALYZE incoming_groups")
        .execute(&mut *conn)
        .await?;
    for sql in [
        "DELETE FROM playlist_items i WHERE i.playlist=$1 AND i.kind=ANY($2) AND NOT EXISTS(SELECT 1 FROM incoming_groups n WHERE n.media=i.media)",
        "DELETE FROM lineup l WHERE l.playlist=$1 AND l.kind=ANY($2) AND NOT EXISTS(SELECT 1 FROM incoming_groups n WHERE (n.media,n.kind,n.code,n.category)=(l.media,l.kind,l.code,l.category))",
        "DELETE FROM group_order WHERE playlist=$1 AND kind=ANY($2)",
    ] {
        sqlx::query(sql)
            .bind(id)
            .bind(kinds)
            .persistent(false)
            .execute(&mut *conn)
            .await?;
    }
    if shows {
        sqlx::query("DELETE FROM playlist_shows s WHERE s.playlist=$1 AND NOT EXISTS(SELECT 1 FROM incoming_shows n WHERE n.ref=s.ref)")
            .bind(id).execute(&mut *conn).await?;
        sqlx::query(include_str!("sql/publish-shows.sql"))
            .bind(id)
            .execute(&mut *conn)
            .await?;
    }
    sqlx::query(
        "INSERT INTO lineup AS l SELECT $1,n.* FROM incoming_groups n
         LEFT JOIN lineup o ON o.playlist=$1 AND (n.media,n.kind,n.code)=(o.media,o.kind,o.code)
         WHERE o.media IS NULL ON CONFLICT DO NOTHING",
    )
    .bind(id)
    .execute(&mut *conn)
    .await?;
    sqlx::query(include_str!("sql/group-order.sql"))
        .bind(id)
        .bind(upload)
        .execute(&mut *conn)
        .await?;
    if !series_only {
        sqlx::query(include_str!("sql/publish-items.sql"))
            .bind(owner)
            .bind(upload)
            .bind(id)
            .execute(&mut *conn)
            .await?;
    }
    if sqlx::query("SELECT 1 FROM playlist_stage WHERE upload=$1 LIMIT 1 OFFSET $2")
        .bind(upload)
        .bind((BULK_ROWS - 1) as i64)
        .fetch_optional(&mut *conn)
        .await?
        .is_some()
    {
        sqlx::query(if series_only {
            "ANALYZE playlist_shows, group_order"
        } else {
            "ANALYZE playlist_items, playlist_shows, lineup, group_order"
        })
        .execute(&mut *conn)
        .await?;
    }
    selection(conn, id, kinds).await?;
    sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind=ANY($2) ON CONFLICT DO NOTHING").bind(id).bind(kinds).persistent(false).execute(&mut *conn).await?;
    if kinds.contains(&"live") {
        sqlx::query(include_str!("sql/prune-guide.sql"))
            .bind(id)
            .execute(conn)
            .await?;
    }
    Ok(())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Create {
    name: String,
    upload: String,
    #[serde(default, deserialize_with = "optional")]
    parts: Option<i32>,
}
#[derive(Deserialize)]
#[serde(untagged, deny_unknown_fields)]
enum Edit {
    Rename {
        revision: i32,
        name: String,
        enabled: bool,
    },
    Replace {
        revision: i32,
        upload: String,
        #[serde(default, deserialize_with = "optional")]
        parts: Option<i32>,
        #[serde(default)]
        append: bool,
    },
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Revision {
    revision: i32,
}
async fn create(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Create>) -> ApiResult {
    if !display_name(&input.name) {
        return Err(INVALID);
    }
    let owner = owner(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    lock(&mut tx, owner, &h).await?;
    sqlx::query(AFFECTED).execute(&mut *tx).await?;
    let id = sqlx::query_scalar("INSERT INTO playlists(owner,name) VALUES($1,$2) RETURNING id")
        .bind(owner)
        .bind(input.name)
        .fetch_one(&mut *tx)
        .await?;
    replace(&mut tx, owner, id, &input.upload, input.parts, false).await?;
    finish(tx, id, true, false).await
}
async fn replace(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    upload: &str,
    parts: Option<i32>,
    append: bool,
) -> ApiResult<()> {
    if upload.len() != 64
        || !upload
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
    {
        return Err(INVALID);
    }
    if let Some(parts) = parts {
        if !(1..=15).contains(&parts) {
            return Err(INVALID);
        }
        sqlx::query("UPDATE playlists SET parts=$2 WHERE id=$1")
            .bind(id)
            .bind(parts)
            .execute(&mut *conn)
            .await?;
    }
    publish(conn, owner, id, upload, append, ALL_KINDS).await
}
async fn editing(
    app: &Shared,
    h: &HeaderMap,
    owner: i32,
    id: i32,
    revision: i32,
    append: bool,
) -> ApiResult<sqlx::Transaction<'static, sqlx::Postgres>> {
    if id <= 0 || revision <= 0 {
        return Err(INVALID);
    }
    let mut tx = app.db.begin().await?;
    lock(&mut tx, owner, h).await?;
    sqlx::query(AFFECTED).execute(&mut *tx).await?;
    sqlx::query(
        "SELECT id FROM playlists WHERE id=$1 AND owner=$2 AND revision=$3 AND connection IS NULL",
    )
    .bind(id)
    .bind(owner)
    .bind(revision)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(STALE)?;
    if !append {
        sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1")
            .bind(id)
            .execute(&mut *tx)
            .await?;
    }
    Ok(tx)
}
async fn update(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(edit): Body<Edit>,
) -> ApiResult {
    let owner = owner(&app, &h).await?;
    let rev = match &edit {
        Edit::Rename { revision, .. } | Edit::Replace { revision, .. } => *revision,
    };
    let append = matches!(&edit, Edit::Replace { append: true, .. });
    let mut tx = editing(&app, &h, owner, id, rev, append).await?;
    let upload = matches!(&edit, Edit::Replace { .. });
    match edit {
        Edit::Rename { name, enabled, .. } => {
            if !display_name(&name) {
                return Err(INVALID);
            }
            sqlx::query("UPDATE playlists SET name=$2,enabled=$3,quick=false,revision=revision+1 WHERE id=$1")
                .bind(id).bind(name).bind(enabled).execute(&mut *tx).await?;
        }
        Edit::Replace {
            upload,
            parts,
            append,
            ..
        } => {
            if !append {
                sqlx::query("UPDATE playlists SET revision=revision+1,quick=false,handle=gen_random_uuid() WHERE id=$1").bind(id).execute(&mut *tx).await?;
            }
            replace(&mut tx, owner, id, &upload, parts, append).await?;
        }
    }
    finish(tx, id, upload, append).await
}
async fn remove(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Revision>,
) -> ApiResult {
    let owner = owner(&app, &h).await?;
    let mut tx = editing(&app, &h, owner, id, q.revision, false).await?;
    sqlx::query("DELETE FROM playlists WHERE id=$1")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    finish(tx, id, false, false).await
}
async fn analyze_affected(db: &mut PgConnection) -> ApiResult<()> {
    if sqlx::query("SELECT 1 FROM affected LIMIT 1 OFFSET $1")
        .bind((BULK_ROWS - 1) as i64)
        .fetch_optional(&mut *db)
        .await?
        .is_some()
    {
        sqlx::query(ANALYZE_MEDIA).execute(db).await?;
    }
    Ok(())
}
async fn finish(
    mut tx: sqlx::Transaction<'static, sqlx::Postgres>,
    id: i32,
    upload: bool,
    append: bool,
) -> ApiResult {
    if append {
        sqlx::query(include_str!("sql/append-reconcile.sql"))
            .execute(&mut *tx)
            .await?;
    } else {
        reconcile(&mut tx).await?;
    }
    if upload {
        analyze_affected(&mut tx).await?;
    }
    let result = sqlx::query_scalar::<_, Value>(
        "SELECT json_build_object('id',id,'handle',handle) FROM playlists WHERE id=$1",
    )
    .bind(id)
    .fetch_optional(&mut *tx)
    .await?
    .unwrap_or_else(|| json!({}));
    tx.commit().await?;
    Ok(Json(result).into_response())
}

fn validate_kind(kind: &str) -> bool {
    matches!(kind, "live" | "vod" | "episode" | "radio")
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Section {
    kind: String,
    #[serde(default)]
    q: String,
    #[serde(default)]
    offset: i64,
    provider: Option<String>,
}
impl Section {
    fn check(&self, id: i32) -> ApiResult<()> {
        if id <= 0
            || self.offset < 0
            || !validate_kind(&self.kind)
            || self.q.encode_utf16().count() > 256
            || self.q.contains('\0')
            || self.provider.as_ref().is_some_and(|s| {
                !s.strip_prefix("tmdb:").is_some_and(|v| {
                    (1..=9).contains(&v.len())
                        && !v.starts_with('0')
                        && v.bytes().all(|b| b.is_ascii_digit())
                })
            })
        {
            return Err(INVALID);
        }
        Ok(())
    }
}
async fn shows(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Section>,
) -> ApiResult {
    q.check(id)?;
    let owner = scoped(&app, &h).await?.0;
    let query = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/shows.sql"),
        ") t"
    ))
    .bind(owner)
    .bind(id)
    .bind(pattern(&q.q))
    .bind(q.offset)
    .bind(q.provider);
    let mut rows = crate::catalog::rows(&app, query).await?;
    for row in &mut rows {
        if let Some(Value::String(cipher)) = row.as_object_mut().unwrap().remove("poster")
            && let Some(link) = crate::art::issue(&app, &h, id, &cipher)?
        {
            row["poster"] = json!(link)
        }
    }
    Ok(Json(json!({"items":rows})).into_response())
}
async fn groups(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Section>,
) -> ApiResult {
    q.check(id)?;
    let owner = scoped(&app, &h).await?.0;
    let (revision, all): (i32, bool) = sqlx::query_as(include_str!("sql/group-selection.sql"))
        .bind(id)
        .bind(owner)
        .bind(&q.kind)
        .fetch_optional(&app.db)
        .await?
        .ok_or(Error(404, "Unknown playlist"))?;
    let items = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/playlist-groups.sql"),
        ") t"
    ))
    .bind(id)
    .bind(q.kind)
    .bind(q.q)
    .bind(q.offset)
    .bind(all)
    .fetch_all(&app.db)
    .await?;
    Ok(Json(json!({"revision":revision,"all":all,"items":items})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Selection {
    revision: i32,
    kind: String,
    #[serde(default, deserialize_with = "optional")]
    code: Option<String>,
    enabled: bool,
}
async fn select(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Selection>,
) -> ApiResult {
    if id <= 0
        || q.revision <= 0
        || !validate_kind(&q.kind)
        || q.code
            .as_ref()
            .is_some_and(|s| !(2..=258).contains(&s.encode_utf16().count()) || s.contains('\0'))
    {
        return Err(INVALID);
    }
    let (owner, user) = scoped(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR UPDATE")
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(RELOAD)?;
    if user["canEdit"] != true
        && sqlx::query(
            "SELECT 1 FROM playlists WHERE id=$1 AND owner=$2 AND connection IS NOT NULL",
        )
        .bind(id)
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .is_some()
    {
        return Err(LOCKED);
    }
    let revision:i32=sqlx::query_scalar("UPDATE playlists SET revision=revision+1 WHERE id=$1 AND owner=$2 AND revision=$3 AND NOT quick AND (CASE WHEN connection IS NULL THEN $4::boolean ELSE $5::boolean END) RETURNING revision")
        .bind(id).bind(owner).bind(q.revision).bind(user["canImport"]==true).bind(user["canEdit"]==true).fetch_optional(&mut *tx).await?.ok_or(RELOAD)?;
    let kind = &q.kind;
    if let Some(code) = q.code {
        if sqlx::query("SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind=$2 AND code=''")
            .bind(id)
            .bind(kind)
            .fetch_optional(&mut *tx)
            .await?
            .is_none()
        {
            sqlx::query(include_str!("sql/select-all.sql"))
                .bind(id)
                .bind(kind)
                .execute(&mut *tx)
                .await?;
        }
        let sql = if q.enabled {
            "INSERT INTO lineup_selection VALUES($1,$2,$3) ON CONFLICT DO NOTHING"
        } else {
            "DELETE FROM lineup_selection WHERE playlist=$1 AND kind=$2 AND code=$3"
        };
        sqlx::query(sql)
            .bind(id)
            .bind(kind)
            .bind(code)
            .execute(&mut *tx)
            .await?;
    } else {
        sqlx::query("DELETE FROM lineup_selection WHERE playlist=$1 AND kind=$2")
            .bind(id)
            .bind(kind)
            .execute(&mut *tx)
            .await?;
        if !q.enabled {
            sqlx::query("INSERT INTO lineup_selection VALUES($1,$2,'')")
                .bind(id)
                .bind(kind)
                .execute(&mut *tx)
                .await?;
        }
    }
    sqlx::query(AFFECTED).execute(&mut *tx).await?;
    sqlx::query(
        "INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind=$2",
    )
    .bind(id)
    .bind(kind)
    .execute(&mut *tx)
    .await?;
    selection(&mut tx, id, ALL_KINDS).await?;
    reconcile(&mut tx).await?;
    tx.commit().await?;
    Ok(Json(json!({"revision":revision})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Move {
    revision: i32,
    kind: String,
    direction: String,
    category: String,
}
async fn group_order(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Move>,
) -> ApiResult {
    if id <= 0
        || q.revision <= 0
        || !validate_kind(&q.kind)
        || q.category.encode_utf16().count() > 256
        || !matches!(q.direction.as_str(), "earlier" | "later" | "reset")
    {
        return Err(Error(400, "Choose a playlist group"));
    }
    let (owner, user) = scoped(&app, &h).await?;
    if user["canEdit"] != true {
        return Err(LOCKED);
    }
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR UPDATE")
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(RELOAD)?;
    let revision:i32=sqlx::query_scalar("UPDATE playlists SET revision=revision+1 WHERE id=$1 AND owner=$2 AND revision=$3 AND connection IS NOT NULL RETURNING revision")
        .bind(id).bind(owner).bind(q.revision).fetch_optional(&mut *tx).await?.ok_or(RELOAD)?;
    let mut names=sqlx::query_scalar::<_,String>("SELECT g.category FROM group_order g LEFT JOIN preferred_groups p USING(playlist,kind,category) WHERE g.playlist=$1 AND g.kind=$2 ORDER BY p.position NULLS LAST,g.position,g.category").bind(id).bind(&q.kind).fetch_all(&mut *tx).await?;
    sqlx::query("DELETE FROM preferred_groups WHERE playlist=$1 AND kind=$2")
        .bind(id)
        .bind(&q.kind)
        .execute(&mut *tx)
        .await?;
    if q.direction != "reset" {
        let i = names
            .iter()
            .position(|n| n == &q.category)
            .ok_or(Error(409, "Group unavailable"))?;
        let name = names.remove(i);
        names.insert(
            if q.direction == "earlier" {
                i.saturating_sub(1)
            } else {
                (i + 1).min(names.len())
            },
            name,
        );
        sqlx::query("INSERT INTO preferred_groups SELECT $1,$2,name,pos::int FROM unnest($3::text[]) WITH ORDINALITY AS x(name,pos)").bind(id).bind(q.kind).bind(names).execute(&mut *tx).await?;
    }
    tx.commit().await?;
    Ok(Json(json!({"revision":revision})).into_response())
}

pub struct Target {
    pub owner: i32,
    pub id: Option<i32>,
    pub revision: Option<i32>,
    pub upload: String,
    pub catalog: Option<Vec<String>>,
}
pub enum Publication<'a> {
    Refresh(Option<&'a [String]>, &'a [&'a str]),
    Expand(&'a str),
}
pub async fn managed(
    tx: &mut PgConnection,
    service: &crate::managed::Service,
    target: &Target,
    mode: Publication<'_>,
) -> ApiResult<()> {
    let owner = target.owner;
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR NO KEY UPDATE")
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(STALE)?;
    let enabled:bool=sqlx::query_scalar("SELECT x.enabled FROM profile_connections x JOIN connections c ON c.id=x.connection WHERE x.profile=$1 AND c.id=$2 AND c.revision=$3 FOR SHARE")
        .bind(owner).bind(service.id).bind(service.revision).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
    let append = matches!(mode, Publication::Expand(_));
    let kinds = match mode {
        Publication::Refresh(_, kinds) => kinds,
        Publication::Expand(_) => &["episode"],
    };
    // Only reuse a published catalog after rechecking the profile grant,
    // service revision and stored digest under the same publication lock.
    if let Publication::Refresh(Some(stamp), _) = mode
        && target.catalog.as_deref() == Some(stamp)
    {
        sqlx::query(
            "UPDATE playlists SET revision=revision+1,handle=gen_random_uuid()
            WHERE id=$1 AND owner=$2 AND connection=$3 AND revision=$4 AND enabled=$5 AND parts=$6
              AND catalog_digest=$7 RETURNING id",
        )
        .bind(target.id)
        .bind(owner)
        .bind(service.id)
        .bind(target.revision)
        .bind(enabled)
        .bind(service.parts)
        .bind(stamp)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(STALE)?;
        return Ok(());
    }
    sqlx::query(AFFECTED).execute(&mut *tx).await?;
    let id = if let Some(id) = target.id {
        if append {
            if !enabled {
                return Err(STALE);
            }
            sqlx::query("SELECT 1 FROM playlists WHERE id=$1 AND owner=$2 AND connection=$3 AND revision=$4 AND enabled FOR UPDATE")
             .bind(id).bind(owner).bind(service.id).bind(target.revision).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
        } else {
            sqlx::query("UPDATE playlists SET revision=revision+1,handle=gen_random_uuid(),enabled=$5,parts=$6 WHERE id=$1 AND owner=$2 AND connection=$3 AND revision=$4
                 AND ($7 OR (enabled=$5 AND parts=$6 AND catalog_digest=$8)) RETURNING id")
            .bind(id).bind(owner).bind(service.id).bind(target.revision).bind(enabled).bind(service.parts)
            .bind(kinds==ALL_KINDS).bind(&target.catalog).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
            sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind=ANY($2)")
                .bind(id).bind(kinds).persistent(false)
                .execute(&mut *tx)
                .await?;
        }
        id
    } else {
        sqlx::query_scalar("INSERT INTO playlists(owner,name,connection,enabled,parts) VALUES($1,$2,$3,$4,$5) RETURNING id")
            .bind(owner).bind(&service.label).bind(service.id).bind(enabled).bind(service.parts).fetch_one(&mut *tx).await?
    };
    publish(tx, owner, id, &target.upload, append, kinds).await?;
    match mode {
        Publication::Expand(reference) => {
            // Without last_modified this series must be refreshed even if
            // the next list of show titles is byte-for-byte identical.
            sqlx::query("UPDATE playlists SET catalog_digest=CASE WHEN cardinality(catalog_digest)=3
                THEN ARRAY[catalog_digest[1],catalog_digest[2],''] END WHERE id=$1 AND catalog_digest IS NOT NULL
                AND NOT EXISTS(SELECT 1 FROM playlist_shows WHERE playlist=$1 AND ref=$2 AND modified IS NOT NULL)")
                .bind(id).bind(reference).execute(&mut *tx).await?;
        }
        Publication::Refresh(stamp, _) => {
            sqlx::query("UPDATE playlists SET catalog_digest=$2 WHERE id=$1 AND catalog_digest IS DISTINCT FROM $2")
                .bind(id).bind(stamp).execute(&mut *tx).await?;
        }
    }
    if append {
        sqlx::query(include_str!("sql/append-reconcile.sql"))
            .execute(&mut *tx)
            .await?;
    } else {
        let lost=sqlx::query_scalar::<_,i32>("SELECT m.id FROM affected a JOIN media m ON m.id=a.media WHERE m.owner=$1 AND m.content_ref IS NOT NULL AND (m.favorite OR m.progress_updated IS NOT NULL OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL) AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.media=m.id)").bind(owner).fetch_all(&mut *tx).await?;
        if !lost.is_empty() {
            sqlx::query(include_str!("sql/connection-retain.sql"))
                .bind(lost)
                .execute(&mut *tx)
                .await?;
        }
        reconcile(tx).await?;
    }
    sqlx::query(include_str!("sql/connection-reconnect.sql"))
        .bind(owner)
        .execute(&mut *tx)
        .await?;
    analyze_affected(tx).await?;
    Ok(())
}
