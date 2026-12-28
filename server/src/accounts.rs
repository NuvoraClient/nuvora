use crate::{
    Shared,
    api::*,
    auth::*,
    security::{hash, matches},
};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use nuvora_core::{valid_password, valid_pin, valid_username};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/users", "get", get(list));
    r.add("/api/users/page", "get", get(page));
    r.add("/api/users", "post", post(create));
    r.add("/api/users/{id}", "delete", delete(remove));
    r.add("/api/users/{id}", "put", put(update));
    r.add("/api/users/{id}/password", "put", put(reset));
    r.add("/api/users/{id}/device-limit", "put", put(device_limit));
    r.add("/api/users/{id}/playback-limit", "put", put(playback_limit));
}
const MISSING: Error = Error(404, "User not found");

pub async fn audit(
    db: &mut PgConnection,
    actor: i32,
    action: &str,
    subject: i32,
    resource: Option<i32>,
) -> ApiResult<()> {
    sqlx::query("INSERT INTO audit(actor,action,subject,resource) VALUES($1,$2,$3,$4)")
        .bind(actor)
        .bind(action)
        .bind(subject)
        .bind(resource)
        .execute(db)
        .await?;
    Ok(())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Profile {
    #[serde(default, deserialize_with = "optional")]
    name: Option<String>,
    #[serde(default, deserialize_with = "optional")]
    pin: Option<String>,
    #[serde(default, deserialize_with = "optional")]
    settings: Option<bool>,
    #[serde(default, deserialize_with = "optional")]
    sources: Option<bool>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Grant {
    profile: i32,
    revision: i32,
    #[serde(default)]
    settings: bool,
    #[serde(default)]
    sources: bool,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct NewUser {
    username: String,
    password: String,
    #[serde(default, deserialize_with = "optional")]
    new_profile: Option<Profile>,
    #[serde(default)]
    grants: Vec<Grant>,
}
async fn create(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(mut data): Body<NewUser>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if !valid_username(&data.username)
        || !valid_password(&data.password)
        || data.grants.len() > 100
        || data
            .grants
            .iter()
            .any(|g| g.profile <= 0 || g.revision <= 0)
    {
        return Err(INVALID);
    }
    let pin = match data.new_profile.as_ref().and_then(|p| p.pin.as_deref()) {
        Some(v) if valid_pin(v) => Some(hash(v).await?),
        Some(_) => return Err(INVALID),
        None => None,
    };
    let username = data.username.to_lowercase();
    let secret = hash(&data.password).await?;
    let mut tx = app.db.begin().await?;
    let uid = sqlx::query_scalar::<_, i32>(
        "INSERT INTO accounts(username,password) VALUES($1,$2) ON CONFLICT DO NOTHING RETURNING id",
    )
    .bind(&username)
    .bind(secret)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(Error(409, "Username already in use"))?;
    audit(&mut tx, actor, "created", uid, None).await?;
    if let Some(profile) = data.new_profile {
        let name = profile.name.as_deref().map(str::trim).unwrap_or(&username);
        if !(1..=48).contains(&name.encode_utf16().count()) {
            return Err(INVALID);
        }
        provision(
            &mut tx,
            uid,
            name,
            profile.name.is_none(),
            pin,
            profile.settings.unwrap_or(true),
            profile.sources.unwrap_or(true),
        )
        .await?;
    }
    if !data.grants.is_empty() {
        sqlx::query("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE")
            .execute(&mut *tx)
            .await?;
        data.grants.sort_by_key(|v| v.profile);
        for g in data.grants {
            if sqlx::query("UPDATE profiles SET revision=revision+1 WHERE id=$1 AND revision=$2")
                .bind(g.profile)
                .bind(g.revision)
                .execute(&mut *tx)
                .await?
                .rows_affected()
                == 0
            {
                return Err(Error(409, "Review the selected profiles and try again"));
            }
            sqlx::query(
                "INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$2,$3,$4)",
            )
            .bind(uid)
            .bind(g.profile)
            .bind(g.settings)
            .bind(g.sources)
            .execute(&mut *tx)
            .await?;
            audit(&mut tx, actor, "profile_access", uid, Some(g.profile)).await?;
        }
    }
    let user = account(&mut tx, uid).await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(user)).into_response())
}
async fn list(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let rows = sqlx::query_scalar::<_, Value>(&format!(
        "SELECT row_to_json(a) FROM (SELECT {FIELDS} FROM accounts ORDER BY id) a"
    ))
    .fetch_all(&app.db)
    .await?;
    Ok(Json(rows).into_response())
}
#[derive(Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Search {
    q: String,
    status: Option<String>,
    sort: Option<String>,
    page: Option<i32>,
}
async fn page(State(app): State<Shared>, h: HeaderMap, Query(search): Query<Search>) -> ApiResult {
    admin(&app, &h).await?;
    let filter = match search.status.as_deref().unwrap_or("all") {
        "all" => "true",
        "enabled" => "NOT disabled",
        "disabled" => "disabled",
        "restricted" => "NOT can_import",
        "locked" => "locked_theme IS NOT NULL",
        _ => return Err(INVALID),
    };
    let order = match search.sort.as_deref().unwrap_or("newest") {
        "newest" => "id DESC",
        "oldest" => "id",
        "name" => "username,id",
        "reverse" => "username DESC,id DESC",
        _ => return Err(INVALID),
    };
    let mut page = search.page.unwrap_or(1);
    if page < 1 || search.q.encode_utf16().count() > 48 {
        return Err(INVALID);
    }
    let sql = format!(
        "SELECT row_to_json(a) FROM (SELECT {FIELDS},count(*) OVER()::int AS total FROM accounts WHERE {filter} AND strpos(username,$1)>0 ORDER BY {order} LIMIT 10 OFFSET $2) a"
    );
    loop {
        let mut items = sqlx::query_scalar::<_, Value>(&sql)
            .bind(search.q.trim().to_lowercase())
            .bind(i64::from(page - 1) * 10)
            .fetch_all(&app.db)
            .await?;
        if page > 1 && items.is_empty() {
            page = 1;
            continue;
        }
        let total = items.first().and_then(|v| v["total"].as_i64()).unwrap_or(0);
        for row in &mut items {
            row.as_object_mut().unwrap().remove("total");
        }
        return Ok(Json(json!({"page":page,"total":total,"items":items})).into_response());
    }
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Update {
    disabled: bool,
    #[serde(default, deserialize_with = "optional")]
    can_import: Option<bool>,
}
async fn update(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(uid): Path<i32>,
    Body(data): Body<Update>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    if sqlx::query("UPDATE accounts SET can_import=coalesce($1,can_import),disabled=$2 WHERE id=$3 AND NOT admin").bind(data.can_import).bind(data.disabled).bind(uid).execute(&mut *tx).await?.rows_affected()!=1{return Err(MISSING)}
    let mut change = json!({});
    if let Some(sources) = data.can_import {
        sqlx::query("UPDATE profile_access SET sources=$1 WHERE profile=(SELECT id FROM profiles WHERE created_for=$2) AND account=$2").bind(sources).bind(uid).execute(&mut *tx).await?;
        change["canImport"] = json!(sources);
    }
    change["disabled"] = json!(data.disabled);
    if data.disabled {
        sqlx::query("DELETE FROM sessions WHERE account=$1")
            .bind(uid)
            .execute(&mut *tx)
            .await?;
    }
    audit(&mut tx, actor, &change.to_string(), uid, None).await?;
    let user = account(&mut tx, uid).await?;
    tx.commit().await?;
    Ok(Json(user).into_response())
}
async fn remove(State(app): State<Shared>, h: HeaderMap, Path(uid): Path<i32>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    let owner = sqlx::query_scalar::<_, bool>("SELECT admin FROM accounts WHERE id=$1 FOR UPDATE")
        .bind(uid)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(MISSING)?;
    if actor == uid || owner {
        return Err(Error(
            403,
            "Transfer ownership before deleting the administrator.",
        ));
    }
    sqlx::query("UPDATE profiles SET revision=revision+1 WHERE id IN (SELECT profile FROM profile_access WHERE account=$1)").bind(uid).execute(&mut *tx).await?;
    audit(&mut tx, actor, "account_removed", uid, None).await?;
    for sql in [
        "UPDATE audit SET removed_actor=actor,actor=NULL WHERE actor=$1",
        "UPDATE audit SET removed_subject=subject,subject=NULL WHERE subject=$1",
        "DELETE FROM accounts WHERE id=$1",
    ] {
        sqlx::query(sql).bind(uid).execute(&mut *tx).await?;
    }
    tx.commit().await?;
    Ok(Json(json!({"removed":true})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Reset {
    admin_password: String,
    new_password: String,
}
async fn reset(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(uid): Path<i32>,
    Body(data): Body<Reset>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if !valid_password(&data.admin_password) || !valid_password(&data.new_password) {
        return Err(INVALID);
    }
    let secret =
        sqlx::query_scalar::<_, String>("SELECT password FROM accounts WHERE id=$1 AND admin")
            .bind(actor)
            .fetch_optional(&app.db)
            .await?
            .ok_or(SIGN_IN)?;
    if !matches(&data.admin_password, &secret).await? {
        return Err(Error(403, "Check your administrator password"));
    }
    if data.admin_password == data.new_password {
        return Err(Error(
            400,
            "Choose a password different from the administrator password",
        ));
    }
    let next = hash(&data.new_password).await?;
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT 1 FROM accounts a JOIN sessions s ON a.id=s.account WHERE a.id=$1 AND a.admin AND NOT a.disabled AND a.password=$2 AND s.digest=$3 AND s.expires>now() AND s.access_expires>now() FOR SHARE")
        .bind(actor).bind(secret).bind(access(&h)).fetch_optional(&mut *tx).await?.ok_or(SIGN_IN)?;
    if sqlx::query("UPDATE accounts SET password=$1 WHERE id=$2 AND NOT admin")
        .bind(next)
        .bind(uid)
        .execute(&mut *tx)
        .await?
        .rows_affected()
        != 1
    {
        return Err(MISSING);
    }
    sqlx::query("DELETE FROM sessions WHERE account=$1")
        .bind(uid)
        .execute(&mut *tx)
        .await?;
    audit(&mut tx, actor, "password_reset", uid, None).await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn device_limit(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(uid): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    limit(&app, &h, uid, v, "deviceLimit", "device_limit").await
}
async fn playback_limit(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(uid): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    limit(&app, &h, uid, v, "playbackLimit", "playback_limit").await
}
async fn limit(
    app: &Shared,
    h: &HeaderMap,
    uid: i32,
    change: Value,
    key: &str,
    column: &str,
) -> ApiResult {
    let actor = admin(app, h).await?;
    if change
        .as_object()
        .is_none_or(|o| o.len() != 1 || !o.contains_key(key))
    {
        return Err(INVALID);
    }
    let value: Option<i32> = serde_json::from_value(change[key].clone()).map_err(|_| INVALID)?;
    if value.is_some_and(|v| v < 1) {
        return Err(INVALID);
    }
    let mut tx = app.db.begin().await?;
    if sqlx::query(&format!(
        "UPDATE accounts SET {column}=$1 WHERE id=$2 AND NOT admin"
    ))
    .bind(value)
    .bind(uid)
    .execute(&mut *tx)
    .await?
    .rows_affected()
        == 0
    {
        return Err(MISSING);
    }
    audit(&mut tx, actor, &change.to_string(), uid, None).await?;
    let user = account(&mut tx, uid).await?;
    tx.commit().await?;
    Ok(Json(user).into_response())
}
