pub(crate) mod delta;
mod personal;
mod uploads;
use crate::{
    Shared,
    api::*,
    auth::scoped,
    devices::display_name,
    imports::timer,
    ingest::{BULK_ROWS, lock, owner},
    library::pattern,
    managed::{
        manifest::Changes,
        snapshot::{self, Groups},
    },
};
use axum::{
    Json,
    extract::{DefaultBodyLimit, MatchedPath, Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{delete, get, post, put},
};
pub(crate) use personal::convert_personal;
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;
use std::collections::HashSet;
pub(crate) use uploads::identity as private_identity;

pub fn register(r: &mut Routes) {
    r.add(
        "/api/playlists/{id}/comparison",
        "post",
        post(delta::compare).layer(DefaultBodyLimit::max(2 * 1024 * 1024)),
    );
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

pub(crate) async fn reconcile(conn: &mut PgConnection) -> ApiResult<()> {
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
pub(crate) async fn refresh_groups(
    conn: &mut PgConnection,
    id: i32,
    groups: &Groups,
    kinds: &[&str],
) -> ApiResult<()> {
    let mut types = vec![];
    let mut names = vec![];
    let mut positions = vec![];
    for ((kind, name), pos) in groups {
        if kinds.contains(&kind.as_str()) {
            types.push(kind.as_str());
            names.push(name.as_str());
            positions.push(*pos);
        }
    }
    let moved = sqlx::query_as::<_, (String, String)>(include_str!("sql/refresh-groups.sql"))
        .bind(id)
        .bind(types)
        .bind(names)
        .bind(positions)
        .bind(kinds)
        .fetch_all(&mut *conn)
        .await?;
    if !moved.is_empty() {
        // Different category ids may share the same display name. Removing
        // the earliest one can change another stream's winning category.
        let (types, names): (Vec<_>, Vec<_>) = moved.into_iter().unzip();
        sqlx::query("INSERT INTO affected SELECT l.media FROM unnest($2::text[],$3::text[]) m(kind,category)
            JOIN current_lineup l USING(kind,category) WHERE l.playlist=$1 ON CONFLICT DO NOTHING")
            .bind(id).bind(types).bind(names).execute(&mut *conn).await?;
    }
    Ok(())
}
struct Patch<'a> {
    changes: &'a Changes,
    groups: &'a Groups,
    fresh: bool,
}

async fn publish(
    conn: &mut PgConnection,
    owner: i32,
    id: i32,
    upload: &str,
    append: bool,
    kinds: &[&str],
    patch: Option<&Patch<'_>>,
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
    } else if kinds.is_empty() {
        // The feed was unchanged or only reordered. In this case affected
        // contains just cached expansions without a modification stamp.
        sqlx::query("ANALYZE affected").execute(&mut *conn).await?;
        for sql in [
            "DELETE FROM lineup l USING affected a WHERE l.playlist=$1 AND l.media=a.media",
            "DELETE FROM playlist_items i USING affected a WHERE i.playlist=$1 AND i.media=a.media",
        ] {
            sqlx::query(sql)
                .bind(id)
                .persistent(false)
                .execute(&mut *conn)
                .await?;
        }
    } else {
        // A partial series catalog has shows only. Episodes are expanded on demand.
        if kinds != ["episode"] {
            let mut after = 0i64;
            while let Some(seq) =
                sqlx::query_scalar::<_, Option<i64>>(include_str!("sql/publish-media.sql"))
                    .bind(owner)
                    .bind(upload)
                    .bind(after)
                    .bind(patch.is_some_and(|p| p.fresh))
                    .fetch_one(&mut *conn)
                    .await?
            {
                after = seq;
            }
        }
        replace_memberships(conn, owner, id, upload, kinds, patch).await?;
        if !append && patch.is_none() {
            crate::backups::personal::reconnect(conn, owner).await?;
        }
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
    patch: Option<&Patch<'_>>,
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
    let incremental = patch.is_some_and(|p| !p.fresh && p.changes.full != snapshot::ALL);
    if incremental {
        sqlx::query("ANALYZE affected").execute(&mut *conn).await?;
        for sql in [
            "DELETE FROM playlist_items i USING affected a WHERE i.playlist=$1 AND i.media=a.media AND NOT EXISTS(SELECT 1 FROM incoming_groups n WHERE n.media=i.media)",
            "DELETE FROM lineup l USING affected a WHERE l.playlist=$1 AND l.media=a.media AND NOT EXISTS(SELECT 1 FROM incoming_groups n WHERE (n.media,n.kind,n.code,n.category)=(l.media,l.kind,l.code,l.category))",
        ] {
            sqlx::query(sql)
                .bind(id)
                .persistent(false)
                .execute(&mut *conn)
                .await?;
        }
    } else if !patch.is_some_and(|p| p.fresh) {
        for sql in [
            "DELETE FROM playlist_items i WHERE i.playlist=$1 AND i.kind=ANY($2) AND NOT EXISTS(SELECT 1 FROM incoming_groups n WHERE n.media=i.media)",
            "DELETE FROM lineup l WHERE l.playlist=$1 AND l.kind=ANY($2) AND NOT EXISTS(SELECT 1 FROM incoming_groups n WHERE (n.media,n.kind,n.code,n.category)=(l.media,l.kind,l.code,l.category))",
        ] {
            sqlx::query(sql)
                .bind(id)
                .bind(kinds)
                .persistent(false)
                .execute(&mut *conn)
                .await?;
        }
    }
    if shows {
        if let Some(p) = patch
            && !p.changes.full[2]
        {
            sqlx::query("DELETE FROM playlist_shows s WHERE s.playlist=$1 AND s.series=ANY($2) AND NOT EXISTS(SELECT 1 FROM incoming_shows n WHERE n.ref=s.ref)")
                .bind(id).bind(p.changes.names(2)).execute(&mut *conn).await?;
        } else {
            sqlx::query("DELETE FROM playlist_shows s WHERE s.playlist=$1 AND NOT EXISTS(SELECT 1 FROM incoming_shows n WHERE n.ref=s.ref)")
                .bind(id).execute(&mut *conn).await?;
        }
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
    if let Some(p) = patch {
        refresh_groups(conn, id, p.groups, kinds).await?;
    } else {
        sqlx::query("DELETE FROM group_order WHERE playlist=$1 AND kind=ANY($2)")
            .bind(id)
            .bind(kinds)
            .execute(&mut *conn)
            .await?;
        sqlx::query(include_str!("sql/group-order.sql"))
            .bind(id)
            .bind(upload)
            .execute(&mut *conn)
            .await?;
    }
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
        let stats = if series_only {
            "ANALYZE playlist_shows,group_order"
        } else {
            "ANALYZE playlist_items,playlist_shows,lineup,group_order"
        };
        sqlx::query(stats).execute(&mut *conn).await?;
    }
    if incremental {
        sqlx::query(
            "INSERT INTO affected SELECT media FROM incoming_groups ON CONFLICT DO NOTHING",
        )
        .execute(&mut *conn)
        .await?;
        sqlx::query("ANALYZE affected").execute(&mut *conn).await?;
        sqlx::query(include_str!("sql/changed-selection.sql"))
            .bind(id)
            .persistent(false)
            .execute(&mut *conn)
            .await?;
    } else {
        selection(conn, id, kinds).await?;
        sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind=ANY($2) ON CONFLICT DO NOTHING").bind(id).bind(kinds).persistent(false).execute(&mut *conn).await?;
    }
    if kinds.contains(&"live") {
        let prune = if incremental {
            "DELETE FROM guide_settings s USING affected a WHERE s.playlist=$1 AND s.media=a.media AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.playlist=s.playlist AND i.media=s.media AND i.kind='live')"
        } else {
            include_str!("sql/prune-guide.sql")
        };
        sqlx::query(prune).bind(id).execute(conn).await?;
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
    let _bulk = app.imports.bulk().await;
    let mut tx = app.db.begin().await?;
    lock(&mut tx, owner, &h).await?;
    sqlx::query(AFFECTED).execute(&mut *tx).await?;
    let id = sqlx::query_scalar("INSERT INTO playlists(owner,name) VALUES($1,$2) RETURNING id")
        .bind(owner)
        .bind(input.name)
        .fetch_one(&mut *tx)
        .await?;
    {
        replace(&app, &mut tx, owner, id, &input.upload, input.parts, false).await?;
    }
    finish(&app, tx, id, true, false).await
}
async fn overlaps(db: &mut PgConnection, owner: i32, upload: &str) -> ApiResult<()> {
    if sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM playlists WHERE owner=$1 AND generation IS NOT NULL AND connection IS NULL)").bind(owner).fetch_one(&mut *db).await? {
        sqlx::query("SELECT catalog_overlap($1,array_agg(fingerprint)) FROM playlist_stage WHERE upload=$2 AND fingerprint ~ '^[0-9a-f]{64}$' GROUP BY seq/1000").bind(owner).bind(upload).execute(db).await?;
    }
    Ok(())
}
async fn replace(
    app: &Shared,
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
    let (digest,frames)=sqlx::query_as::<_,(Option<String>,Option<i32>)>("SELECT upload_digest,frames FROM playlist_uploads WHERE token=$1 AND owner=$2 AND expires>now() FOR UPDATE")
        .bind(upload).bind(owner).fetch_optional(&mut *conn).await?.ok_or(Error(409,"Choose the playlist again"))?;
    if !append
        && let Some(hash) = &digest
        && sqlx::query_scalar::<_, bool>(
            "SELECT catalog_digest IS NOT DISTINCT FROM ARRAY[$2::text] FROM playlists WHERE id=$1",
        )
        .bind(id)
        .bind(hash)
        .fetch_one(&mut *conn)
        .await?
    {
        sqlx::query("UPDATE playlists SET comparison=(SELECT comparison FROM playlist_uploads WHERE token=$2)
            WHERE id=$1 AND generation IS NOT NULL AND feed_validator IS NOT NULL")
            .bind(id).bind(upload).execute(&mut *conn).await?;
        sqlx::query("DELETE FROM playlist_uploads WHERE token=$1")
            .bind(upload)
            .execute(conn)
            .await?;
        return Ok(());
    }
    sqlx::query("UPDATE playlists SET comparison=NULL WHERE id=$1 AND comparison IS NOT NULL")
        .bind(id)
        .execute(&mut *conn)
        .await?;
    if let Some(frames) = frames {
        let hash = digest.as_deref().ok_or(INVALID)?;
        return uploads::apply(app, conn, owner, id, upload, frames, append, hash).await;
    }
    crate::managed::storage::flatten(conn, &app.vault, None, Some(owner), Some(id)).await?;
    overlaps(conn, owner, upload).await?;
    sqlx::query("DELETE FROM refresh_buckets WHERE playlist=$1")
        .bind(id)
        .execute(&mut *conn)
        .await?;
    sqlx::query("UPDATE playlists SET refresh_revision=NULL,refresh_counts=NULL WHERE id=$1 AND refresh_revision IS NOT NULL").bind(id).execute(&mut *conn).await?;
    if !append {
        sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1")
            .bind(id)
            .execute(&mut *conn)
            .await?;
    }
    sqlx::query("UPDATE playlists SET catalog_digest=$2 WHERE id=$1")
        .bind(id)
        .bind(if append {
            None
        } else {
            digest.map(|d| vec![d])
        })
        .execute(&mut *conn)
        .await?;
    let _write = timer(&app.imports.publish);
    publish(conn, owner, id, upload, append, ALL_KINDS, None).await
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
    let _bulk = if matches!(edit, Edit::Replace { append: false, .. }) {
        Some(app.imports.bulk().await)
    } else {
        None
    };
    let mut tx = editing(
        &app,
        &h,
        owner,
        id,
        rev,
        matches!(edit, Edit::Replace { .. }),
    )
    .await?;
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
            replace(&app, &mut tx, owner, id, &upload, parts, append).await?;
        }
    }
    finish(&app, tx, id, upload, append).await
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
    finish(&app, tx, id, false, false).await
}
async fn analyze_affected(db: &mut PgConnection) -> ApiResult<()> {
    if sqlx::query("SELECT 1 FROM affected LIMIT 1 OFFSET $1")
        .bind((BULK_ROWS - 1) as i64)
        .fetch_optional(&mut *db)
        .await?
        .is_some()
    {
        sqlx::query(include_str!("sql/analyze-media.sql"))
            .execute(db)
            .await?;
    }
    Ok(())
}
async fn finish(
    app: &Shared,
    mut tx: sqlx::Transaction<'static, sqlx::Postgres>,
    id: i32,
    upload: bool,
    append: bool,
) -> ApiResult {
    let write = upload.then(|| timer(&app.imports.publish));
    if append {
        sqlx::query(include_str!("sql/append-reconcile.sql"))
            .execute(&mut *tx)
            .await?;
    } else {
        reconcile(&mut tx).await?;
    }
    drop(write);
    if upload {
        let _maintenance = timer(&app.imports.maintenance);
        analyze_affected(&mut tx).await?;
    }
    let result = sqlx::query_scalar::<_, Value>(
        "SELECT json_build_object('id',id,'handle',handle) FROM playlists WHERE id=$1",
    )
    .bind(id)
    .fetch_optional(&mut *tx)
    .await?
    .unwrap_or_else(|| json!({}));
    let _commit = upload.then(|| timer(&app.imports.commit));
    tx.commit().await?;
    if upload {
        app.imports.index_wake.notify_one();
    }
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
    let mut rows = if q.q.is_empty() {
        crate::catalog::rows(&app, query).await?
    } else {
        crate::catalog::substring_rows(&app, owner, Some(id), query).await?
    };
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
    if let Some(code) = &q.code {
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
    if let Some(code) = &q.code {
        sqlx::query("INSERT INTO affected SELECT media FROM current_lineup WHERE playlist=$1 AND kind=$2 AND code=$3")
            .bind(id).bind(kind).bind(code).execute(&mut *tx).await?;
        sqlx::query("ANALYZE affected").execute(&mut *tx).await?;
        sqlx::query(include_str!("sql/changed-selection.sql"))
            .bind(id)
            .persistent(false)
            .execute(&mut *tx)
            .await?;
    } else {
        sqlx::query(
            "INSERT INTO affected SELECT media FROM current_items WHERE playlist=$1 AND kind=$2",
        )
        .bind(id)
        .bind(kind)
        .execute(&mut *tx)
        .await?;
        selection(&mut tx, id, &[kind]).await?;
    }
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
    pub generation: Option<i32>,
    pub validator: Option<String>,
    pub comparable: bool,
    pub counts: Vec<i32>,
    pub owner: i32,
    pub id: Option<i32>,
    pub revision: Option<i32>,
    pub upload: String,
    pub catalog: Option<Vec<String>>,
}
pub enum Publication<'a> {
    Refresh(Option<&'a [String]>, &'a Changes, Option<&'a Groups>),
    Expand(&'a str, &'a crate::catalog::Lookups),
}
pub(crate) async fn assignment(
    tx: &mut PgConnection,
    service: &crate::managed::Service,
    owner: i32,
) -> ApiResult<bool> {
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR NO KEY UPDATE")
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(STALE)?;
    let enabled:bool=sqlx::query_scalar("SELECT x.enabled FROM profile_connections x JOIN connections c ON c.id=x.connection WHERE x.profile=$1 AND c.id=$2 AND c.revision=$3 FOR SHARE")
        .bind(owner).bind(service.id).bind(service.revision).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
    Ok(enabled)
}
pub async fn initial(
    tx: &mut PgConnection,
    service: &crate::managed::Service,
    owner: i32,
    stamp: &[String],
    groups: &Groups,
) -> ApiResult<(i32, bool)> {
    let enabled = assignment(tx, service, owner).await?;
    let id=sqlx::query_scalar("INSERT INTO playlists(owner,name,connection,enabled,parts,catalog_digest,canonical_search) VALUES($1,$2,$3,$4,$5,$6,true) RETURNING id")
        .bind(owner).bind(&service.label).bind(service.id).bind(enabled).bind(service.parts).bind(stamp).fetch_one(&mut *tx).await?;
    refresh_groups(tx, id, groups, ALL_KINDS).await?;
    Ok((id, enabled))
}
async fn analyze_initial(tx: &mut PgConnection, rows: usize) -> ApiResult<()> {
    if rows >= BULK_ROWS {
        crate::ingest::analyze_catalog(tx).await?;
        sqlx::query("ANALYZE lineup,group_order")
            .execute(&mut *tx)
            .await?;
    }
    Ok(())
}

pub async fn finish_initial(
    tx: &mut PgConnection,
    id: i32,
    owner: i32,
    rows: usize,
) -> ApiResult<()> {
    analyze_initial(tx, rows).await?;
    crate::backups::personal::reconnect(tx, owner).await?;
    if sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT FROM retained_activity WHERE owner=$1)")
        .bind(owner)
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::query(AFFECTED).execute(&mut *tx).await?;
        sqlx::query("INSERT INTO affected SELECT m.id FROM retained_activity a JOIN media m USING(owner,content_ref) JOIN playlist_items i ON i.playlist=$1 AND i.media=m.id WHERE a.owner=$2")
            .bind(id).bind(owner).execute(&mut *tx).await?;
        sqlx::query(include_str!("sql/connection-reconnect.sql"))
            .bind(owner)
            .execute(&mut *tx)
            .await?;
    }
    Ok(())
}
pub async fn managed(
    tx: &mut PgConnection,
    service: &crate::managed::Service,
    target: &Target,
    mode: Publication<'_>,
) -> ApiResult<i32> {
    let owner = target.owner;
    let enabled = assignment(tx, service, owner).await?;
    let append = matches!(mode, Publication::Expand(..));
    let mut patch = None;
    let mut full = vec![];
    let update = match mode {
        Publication::Refresh(_, change, groups) => {
            full = snapshot::kinds(change.full);
            patch = groups.map(|groups| Patch {
                changes: change,
                groups,
                fresh: target.id.is_none(),
            });
            snapshot::kinds(std::array::from_fn(|n| {
                change.mixed || change.full[n] || !change.keys[n].is_empty()
            }))
        }
        Publication::Expand(..) => vec!["episode"],
    };
    let kinds = update.as_slice();
    // Only reuse a published catalog after rechecking the profile grant,
    // service revision and stored digest under the same publication lock.
    if let Publication::Refresh(Some(stamp), _, _) = mode
        && kinds.is_empty()
        && target.catalog.as_deref() == Some(stamp)
        && !sqlx::query_scalar::<_, bool>(
            "SELECT EXISTS(SELECT 1 FROM unversioned_expansions WHERE playlist=$1)",
        )
        .bind(target.id)
        .fetch_one(&mut *tx)
        .await?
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
        return target.id.ok_or(STALE);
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
            .bind(full==ALL_KINDS).bind(&target.catalog).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
            if !full.is_empty() {
                sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind=ANY($2)").bind(id).bind(&full).persistent(false).execute(&mut *tx).await?;
            }
            if let Some(p) = &patch {
                let mut media = p.changes.names(0);
                media.extend(p.changes.names(1));
                sqlx::query(include_str!("sql/refresh-changes.sql"))
                    .bind(owner)
                    .bind(id)
                    .bind(media)
                    .bind(p.changes.names(2))
                    .persistent(false)
                    .execute(&mut *tx)
                    .await?;
            }
            sqlx::query(include_str!("sql/expire-expansions.sql"))
                .bind(id)
                .execute(&mut *tx)
                .await?;
        }
        id
    } else {
        sqlx::query_scalar("INSERT INTO playlists(owner,name,connection,enabled,parts) VALUES($1,$2,$3,$4,$5) RETURNING id")
            .bind(owner).bind(&service.label).bind(service.id).bind(enabled).bind(service.parts).fetch_one(&mut *tx).await?
    };
    publish(tx, owner, id, &target.upload, append, kinds, patch.as_ref()).await?;
    match mode {
        Publication::Expand(reference, _) => {
            sqlx::query("INSERT INTO playlist_shows(playlist,ref,title,code,category,poster,provider,series,source_revision,modified,art_key)
               SELECT * FROM catalog_series_rows WHERE playlist=$1 AND ref=$2 ON CONFLICT DO NOTHING")
                .bind(id).bind(reference).execute(&mut *tx).await?;
            sqlx::query("INSERT INTO unversioned_expansions SELECT playlist,ref FROM playlist_shows WHERE playlist=$1 AND ref=$2 AND modified IS NULL ON CONFLICT DO NOTHING")
                .bind(id).bind(reference).execute(&mut *tx).await?;
        }
        Publication::Refresh(stamp, _, _) => {
            sqlx::query("UPDATE playlists SET catalog_digest=$2 WHERE id=$1 AND catalog_digest IS DISTINCT FROM $2")
                .bind(id).bind(stamp).execute(&mut *tx).await?;
        }
    }
    let _reconciliation = match mode {
        Publication::Expand(_, counters) => Some(counters.reconciliation()),
        _ => None,
    };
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
    crate::backups::personal::reconnect(tx, owner).await?;
    analyze_affected(tx).await?;
    Ok(id)
}

// Live channels keep their physical media ids for guide, recording and
// channel customizations even when the video catalog is shared.
pub(crate) async fn publish_live(
    db: &mut PgConnection,
    target: &Target,
    id: i32,
    groups: &Groups,
    incremental: bool,
) -> ApiResult<()> {
    let change = Changes {
        full: if incremental {
            [false; 3]
        } else {
            snapshot::ALL
        },
        ..Default::default()
    };
    if incremental {
        sqlx::query("ALTER TABLE pg_temp.affected RENAME TO affected_video")
            .execute(&mut *db)
            .await?;
        sqlx::query(AFFECTED).execute(&mut *db).await?;
        sqlx::query("INSERT INTO affected SELECT m.id FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint WHERE s.upload=$2 ON CONFLICT DO NOTHING")
            .bind(target.owner).bind(&target.upload).execute(&mut *db).await?;
    } else {
        sqlx::query("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind IN ('live','radio') ON CONFLICT DO NOTHING").bind(id).execute(&mut *db).await?;
    }
    publish(
        db,
        target.owner,
        id,
        &target.upload,
        false,
        &["live", "radio"],
        Some(&Patch {
            changes: &change,
            groups,
            fresh: target.id.is_none(),
        }),
    )
    .await?;
    if incremental {
        sqlx::query("INSERT INTO affected SELECT * FROM affected_video ON CONFLICT DO NOTHING")
            .execute(&mut *db)
            .await?;
        sqlx::query("DROP TABLE pg_temp.affected_video")
            .execute(&mut *db)
            .await?;
    }
    sqlx::query("DROP TABLE pg_temp.incoming_shows,pg_temp.incoming_groups")
        .execute(db)
        .await?;
    Ok(())
}
