use crate::{
    Shared,
    accounts::audit,
    api::*,
    auth::admin,
    security::digest,
    sync::{effective, set_policy},
};
use axum::{
    Json,
    extract::{DefaultBodyLimit, Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{get, post, put},
};
use nuvora_core::sync::{keys, portable, sections, valid_record};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/admin/profiles/{id}/options", "get", get(options));
    r.add("/api/admin/profiles/{id}/settings", "get", get(settings));
    r.add(
        "/api/admin/settings",
        "put",
        put(change).layer(DefaultBodyLimit::max(262144)),
    );
    r.add("/api/settings-templates", "get", get(templates));
    r.add("/api/settings-templates/member/{id}", "get", get(member));
    r.add("/api/settings-templates", "post", post(apply));
}
const UNKNOWN: Error = Error(404, "Unknown profile");
const BAD: Error = Error(400, "Invalid setting");
const REVIEW: Error = Error(400, "Check the selected values and members");
const STALE: Error = Error(409, "Reload templates and review the current revision");

#[derive(Deserialize)]
struct Options {
    #[serde(default)]
    q: String,
    playlist: Option<i32>,
}
async fn options(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Options>,
) -> ApiResult {
    admin(&app, &h).await?;
    if id <= 0
        || q.playlist.is_some_and(|n| n <= 0)
        || q.q.encode_utf16().count() > 128
        || q.q.contains('\0')
    {
        return Err(INVALID);
    }
    let mut playlists=sqlx::query_scalar::<_,Value>("SELECT row_to_json(t) FROM (SELECT p.id,p.name,coalesce(c.identity,p.handle)::text AS handle,c.kind FROM playlists p LEFT JOIN connections c ON c.id=p.connection WHERE p.owner=$1 AND p.enabled ORDER BY p.id) t").bind(id).fetch_all(&app.db).await?;
    let mut channels = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/settings-channels.sql"),
        ") t"
    ))
    .bind(id)
    .bind(q.playlist)
    .bind(q.q)
    .fetch_all(&app.db)
    .await?;
    let mut direct = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/settings-direct.sql"),
        ") t"
    ))
    .bind(id)
    .fetch_all(&app.db)
    .await?;
    for (rows, key) in [(&mut playlists, "handle"), (&mut direct, "identity")] {
        for row in rows {
            row["ref"] = json!(digest(row[key].as_str().ok_or(INTERNAL)?));
            row.as_object_mut().unwrap().remove(key);
        }
    }
    for row in &mut channels {
        row["identity"] = json!(digest(row["title"].as_str().ok_or(INTERNAL)?))
    }
    Ok(Json(json!({"direct":direct,"playlists":playlists,"channels":channels})).into_response())
}
async fn values(app: &Shared, id: i32) -> ApiResult<Value> {
    Ok(sqlx::query_scalar(concat!(
        "SELECT coalesce(jsonb_object_agg(name,data),'{}') FROM (",
        include_str!("sql/settings-values.sql"),
        ") t"
    ))
    .bind(id)
    .bind(keys())
    .fetch_one(&app.db)
    .await?)
}
async fn settings(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    admin(&app, &h).await?;
    if id <= 0 {
        return Err(INVALID);
    }
    let values = values(&app, id).await?;
    let (mut defaults, mut locks) = effective(&mut *app.db.acquire().await?, id).await?;
    let (base, enforced): (String, Option<String>) =
        sqlx::query_as(include_str!("sql/settings-theme.sql"))
            .bind(id)
            .fetch_one(&app.db)
            .await?;
    defaults["theme"] = json!(base);
    if let Some(theme) = enforced {
        locks["theme"] = json!(theme)
    }
    Ok(Json(json!({"defaults":defaults,"locks":locks,"values":values})).into_response())
}
async fn write(
    conn: &mut PgConnection,
    id: i32,
    name: &str,
    value: Option<&Value>,
    lock: bool,
) -> ApiResult<()> {
    if lock {
        if name == "theme" {
            sqlx::query("UPDATE profiles SET locked_theme=NULL WHERE id=$1")
                .bind(id)
                .execute(&mut *conn)
                .await?;
            sqlx::query("UPDATE accounts SET locked_theme=NULL WHERE id=(SELECT created_for FROM profiles WHERE id=$1)").bind(id).execute(&mut *conn).await?;
        }
        set_policy(conn, id, name, value).await?;
    } else {
        if name == "theme" {
            sqlx::query("UPDATE profiles SET preferred_theme=$1 WHERE id=$2")
                .bind(value.and_then(Value::as_str))
                .bind(id)
                .execute(&mut *conn)
                .await?;
        }
        sqlx::query(include_str!("sql/settings-change.sql"))
            .bind(id)
            .bind(name)
            .bind(value)
            .execute(conn)
            .await?;
    }
    Ok(())
}
async fn defaults(
    conn: &mut PgConnection,
    group: Option<i32>,
    lock: bool,
    name: &str,
    value: Option<&Value>,
) -> ApiResult<()> {
    let (table, condition) = if group.is_some() {
        ("appearance_groups", "id=$3")
    } else {
        ("server_settings", "singleton")
    };
    let col = if lock { "enforced" } else { "preferences" };
    let sql = format!(
        "UPDATE {table} SET {col}=CASE WHEN $2::jsonb IS NULL THEN {col} - $1::text ELSE jsonb_set({col},ARRAY[$1::text],$2::jsonb) END WHERE {condition} RETURNING 1"
    );
    let mut query = sqlx::query(&sql).bind(name).bind(value);
    if let Some(g) = group {
        query = query.bind(g)
    }
    query
        .fetch_optional(conn)
        .await?
        .ok_or(Error(404, "Unknown group"))?;
    Ok(())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Setting {
    #[serde(default, deserialize_with = "optional")]
    profile: Option<i32>,
    #[serde(default, deserialize_with = "optional")]
    group: Option<i32>,
    mode: String,
    name: String,
    value: Value,
}
async fn change(State(app): State<Shared>, h: HeaderMap, Body(q): Body<Setting>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if q.profile.is_some() && q.group.is_some()
        || q.profile.or(q.group).is_some_and(|n| n <= 0)
        || !portable(&q.name)
        || !valid_record(&q.name, &q.value)
        || !matches!(
            (q.mode.as_str(), q.profile),
            ("lock", _) | ("default", None) | ("value", Some(_))
        )
    {
        return Err(BAD);
    }
    let mut tx = app.db.begin().await?;
    let lock = q.mode == "lock";
    let value = (!q.value.is_null()).then_some(&q.value);
    if let Some(id) = q.profile {
        sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR UPDATE")
            .bind(id)
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(UNKNOWN)?;
        write(&mut tx, id, &q.name, value, lock).await?;
    } else {
        defaults(&mut tx, q.group, lock, &q.name, value).await?;
    }
    audit(&mut tx, actor, "profile_settings", actor, q.profile).await?;
    tx.commit().await?;
    Ok(Json(json!({"saved":true})).into_response())
}
async fn templates(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let rows = sqlx::query_scalar::<_, Value>(
        "SELECT row_to_json(t) FROM settings_templates t ORDER BY lower(name),id",
    )
    .fetch_all(&app.db)
    .await?;
    Ok(Json(rows).into_response())
}
async fn member(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    admin(&app, &h).await?;
    if id <= 0 {
        return Err(Error(400, "Invalid member"));
    }
    Ok(Json(values(&app, id).await?).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Version {
    id: i32,
    revision: i32,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Save {
    name: String,
    settings: Value,
    #[serde(default, deserialize_with = "optional")]
    version: Option<Version>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Members {
    id: i32,
    revision: i32,
    members: Vec<i32>,
    #[serde(default)]
    whole: bool,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Group {
    id: i32,
    revision: i32,
    #[serde(deserialize_with = "crate::channels::nullable")]
    group: Option<i32>,
}
fn parse<T: serde::de::DeserializeOwned>(v: Value) -> ApiResult<T> {
    serde_json::from_value(v).map_err(|_| REVIEW)
}
async fn save(conn: &mut PgConnection, input: Save) -> ApiResult<Value> {
    let name = input.name.trim();
    let fields = input.settings.as_object().ok_or(REVIEW)?;
    if !(1..=48).contains(&name.encode_utf16().count())
        || name.contains('\0')
        || fields
            .iter()
            .any(|(n, v)| !portable(n) || v.is_null() || !valid_record(n, v))
    {
        return Err(REVIEW);
    }
    if fields.is_empty() {
        return Err(Error(400, "Include at least one setting"));
    }
    let query = if let Some(v) = input.version {
        if v.id <= 0 || v.revision <= 0 {
            return Err(REVIEW);
        }
        sqlx::query_scalar::<_,Value>("UPDATE settings_templates t SET name=$1,settings=$2,revision=revision+1 WHERE id=$3 AND revision=$4 RETURNING row_to_json(t)")
            .bind(name).bind(&input.settings).bind(v.id).bind(v.revision)
    } else {
        sqlx::query_scalar("INSERT INTO settings_templates AS t(name,settings) VALUES($1,$2) RETURNING row_to_json(t)").bind(name).bind(&input.settings)
    };
    match query.fetch_optional(conn).await {
        Ok(item) => item.ok_or(STALE),
        Err(e)
            if e.as_database_error()
                .is_some_and(|d| d.is_unique_violation()) =>
        {
            Err(Error(409, "Choose another template name"))
        }
        Err(e) => Err(e.into()),
    }
}
async fn template(conn: &mut PgConnection, id: i32, revision: i32) -> ApiResult<Value> {
    if id <= 0 || revision <= 0 {
        return Err(REVIEW);
    }
    sqlx::query_scalar(
        "SELECT settings FROM settings_templates WHERE id=$1 AND revision=$2 FOR SHARE",
    )
    .bind(id)
    .bind(revision)
    .fetch_optional(conn)
    .await?
    .ok_or(STALE)
}
async fn apply(State(app): State<Shared>, h: HeaderMap, Body(mut body): Body<Value>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let op = body
        .as_object_mut()
        .and_then(|o| o.remove("action"))
        .ok_or(REVIEW)?;
    let action = op.as_str().ok_or(REVIEW)?;
    let mut tx = app.db.begin().await?;
    let mut details = json!({"action":action});
    let mut count = 1;
    let result = match action {
        "save" => {
            let result = save(&mut tx, parse(body)?).await?;
            details["settingsTemplate"] = result["id"].clone();
            details["revision"] = result["revision"].clone();
            result
        }
        "delete" => {
            let Version { id, revision } = parse(body)?;
            if id <= 0 || revision <= 0 {
                return Err(REVIEW);
            }
            sqlx::query("DELETE FROM settings_templates WHERE id=$1 AND revision=$2 RETURNING id")
                .bind(id)
                .bind(revision)
                .fetch_optional(&mut *tx)
                .await?
                .ok_or(STALE)?;
            details["settingsTemplate"] = json!(id);
            details["revision"] = json!(revision);
            json!({"id":id})
        }
        "preference" | "lock" | "release" | "reset" => {
            let Members {
                id,
                revision,
                members,
                whole,
            } = parse(body)?;
            if !(1..=100).contains(&members.len()) || members.iter().any(|n| *n <= 0) {
                return Err(REVIEW);
            }
            let mut data = template(&mut tx, id, revision).await?;
            let values = data.as_object_mut().ok_or(INTERNAL)?;
            let owners = sqlx::query_scalar::<_, i32>(
                "SELECT id FROM profiles WHERE id=ANY($1::integer[]) ORDER BY id FOR UPDATE",
            )
            .bind(&members)
            .fetch_all(&mut *tx)
            .await?;
            if owners.len() != members.len() {
                return Err(Error(409, "Review selected members"));
            }
            let lock = matches!(action, "lock" | "release");
            if whole && lock {
                for keys in sections() {
                    if keys.iter().any(|k| values.contains_key(*k)) {
                        for k in keys {
                            values.entry(k).or_insert(Value::Null);
                        }
                    }
                }
            }
            count = owners.len();
            for owner in owners {
                sqlx::query("INSERT INTO sync_state(owner) VALUES($1) ON CONFLICT DO NOTHING")
                    .bind(owner)
                    .execute(&mut *tx)
                    .await?;
                for (key, v) in values.iter() {
                    let value = matches!(action, "preference" | "lock").then_some(v);
                    write(&mut tx, owner, key, value, lock).await?;
                }
            }
            details["settingsTemplate"] = json!(id);
            details["revision"] = json!(revision);
            json!({"count":count})
        }
        "default" | "inherit" => {
            let Group {
                id,
                revision,
                group,
            } = parse(body)?;
            if group.is_some_and(|n| n <= 0) {
                return Err(REVIEW);
            }
            let data = template(&mut tx, id, revision).await?;
            for (name, v) in data.as_object().ok_or(INTERNAL)? {
                defaults(
                    &mut tx,
                    group,
                    false,
                    name,
                    (action == "default").then_some(v),
                )
                .await
                .map_err(|e| if e.0 == 404 { STALE } else { e })?;
            }
            details["settingsTemplate"] = json!(id);
            details["revision"] = json!(revision);
            details["group"] = json!(group);
            json!({"id":id})
        }
        _ => return Err(REVIEW),
    };
    for _ in 0..count {
        audit(&mut tx, actor, &details.to_string(), actor, None).await?
    }
    tx.commit().await?;
    Ok(Json(result).into_response())
}
