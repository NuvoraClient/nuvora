use crate::{Shared, accounts::audit, api::*, auth::*, devices::display_name};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/settings/defaults/appearance", "put", put(defaults));
    r.add("/api/settings/appearance", "put", put(preference));
    r.add("/api/users/{id}/appearance", "put", put(enforce));
    r.add("/api/users/{id}/appearance", "delete", delete(reset));
    r.add("/api/groups", "get", get(groups));
    r.add("/api/groups", "post", post(create_group));
    r.add("/api/groups/{id}", "put", put(edit_group));
    r.add("/api/groups/{id}", "delete", delete(delete_group));
    r.add("/api/users/{id}/group", "put", put(membership));
    r.add("/api/appearance-templates", "get", get(templates));
    r.add("/api/appearance-templates", "post", post(create_template));
    r.add("/api/appearance-templates/{id}", "put", put(edit_template));
    r.add(
        "/api/appearance-templates/{id}",
        "delete",
        delete(delete_template),
    );
    r.add("/api/appearance-templates/{id}/apply", "post", post(apply));
    r.add("/api/users/{id}/appearance/copy", "post", post(copy));
}
const MISSING: Error = Error(404, "User not found");
const NO_GROUP: Error = Error(404, "Group not found");
const STALE: Error = Error(
    409,
    "This template changed or was deleted. Reload templates and review it again.",
);

fn theme<'a>(v: &'a Value, key: &str) -> ApiResult<Option<&'a str>> {
    match v.get(key) {
        Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if matches!(s.as_str(), "dark" | "oled" | "light") => Ok(Some(s)),
        _ => Err(INVALID),
    }
}
fn size(v: &Value, n: usize) -> ApiResult<()> {
    if v.as_object().is_some_and(|o| o.len() == n) {
        Ok(())
    } else {
        Err(INVALID)
    }
}
async fn defaults(State(app): State<Shared>, h: HeaderMap, Body(v): Body<Value>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    size(&v, 1)?;
    let value = theme(&v, "defaultTheme")?.ok_or(INVALID)?;
    let mut tx = app.db.begin().await?;
    sqlx::query("UPDATE server_settings SET default_theme=$1")
        .bind(value)
        .execute(&mut *tx)
        .await?;
    audit(&mut tx, actor, &v.to_string(), actor, None).await?;
    tx.commit().await?;
    Ok(Json(current(&app, &h).await?).into_response())
}
async fn preference(State(app): State<Shared>, h: HeaderMap, Body(v): Body<Value>) -> ApiResult {
    let (profile, user) = scoped(&app, &h).await?;
    size(&v, 1)?;
    let value = theme(&v, "theme")?;
    if user["canEdit"] != true || !user["lockedTheme"].is_null() {
        return Err(Error(403, "Appearance is managed by your administrator"));
    }
    let mut tx = app.db.begin().await?;
    let updated=sqlx::query("UPDATE profiles p SET preferred_theme=$1 FROM sessions s,profile_access x,server_settings v
        WHERE p.id=$2 AND s.digest=$3 AND s.profile=p.id AND s.account=x.account AND x.profile=p.id AND x.settings AND s.expires>now() AND s.access_expires>now()
        AND p.locked_theme IS NULL AND v.enforced->>'theme' IS NULL AND NOT EXISTS(SELECT 1 FROM sync_policy WHERE owner=p.id AND name='theme' AND data#>>'{}' IS NOT NULL)
        AND NOT EXISTS(SELECT 1 FROM appearance_groups WHERE id=p.appearance_group AND enforced->>'theme' IS NOT NULL)")
        .bind(value).bind(profile).bind(access(&h)).execute(&mut *tx).await?;
    if updated.rows_affected() != 1 {
        return Err(Error(403, "Appearance is managed by your administrator"));
    }
    sqlx::query("UPDATE accounts SET preferred_theme=$1 WHERE id=(SELECT created_for FROM profiles WHERE id=$2)").bind(value).bind(profile).execute(&mut *tx).await?;
    tx.commit().await?;
    Ok(Json(current(&app, &h).await?).into_response())
}
async fn enforce(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(uid): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    size(&v, 1)?;
    let locked = theme(&v, "lockedTheme")?;
    change_lock(&app, &h, uid, locked, false).await
}
async fn reset(State(app): State<Shared>, h: HeaderMap, Path(uid): Path<i32>) -> ApiResult {
    change_lock(&app, &h, uid, None, true).await
}
async fn change_lock(
    app: &Shared,
    h: &HeaderMap,
    uid: i32,
    locked: Option<&str>,
    reset: bool,
) -> ApiResult {
    let actor = admin(app, h).await?;
    let mut tx = app.db.begin().await?;
    let preferred=sqlx::query_scalar::<_,Option<String>>("UPDATE accounts SET locked_theme=$1,preferred_theme=CASE WHEN $3 THEN NULL ELSE preferred_theme END WHERE id=$2 AND NOT admin RETURNING preferred_theme").bind(locked).bind(uid).bind(reset).fetch_optional(&mut *tx).await?.ok_or(MISSING)?;
    sqlx::query("UPDATE profiles SET locked_theme=$1,preferred_theme=$2 WHERE created_for=$3 AND EXISTS(SELECT 1 FROM profile_access x WHERE x.profile=profiles.id AND x.account=$3)").bind(locked).bind(preferred).bind(uid).execute(&mut *tx).await?;
    let event = if reset {
        sqlx::query("DELETE FROM device_preferences WHERE account=$1")
            .bind(uid)
            .execute(&mut *tx)
            .await?;
        "appearance_reset".to_owned()
    } else {
        json!({"lockedTheme":locked}).to_string()
    };
    audit(&mut tx, actor, &event, uid, None).await?;
    let user = account(&mut tx, uid).await?;
    tx.commit().await?;
    Ok(Json(user).into_response())
}
async fn groups(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let rows=sqlx::query_scalar::<_,Value>("SELECT row_to_json(g) FROM (SELECT id,name,theme FROM appearance_groups ORDER BY lower(name),id) g").fetch_all(&app.db).await?;
    Ok(Json(rows).into_response())
}
async fn create_group(State(app): State<Shared>, h: HeaderMap, Body(v): Body<Value>) -> ApiResult {
    save_group(&app, &h, None, v).await
}
async fn edit_group(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(group): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    save_group(&app, &h, Some(group), v).await
}
fn conflict(e: sqlx::Error, msg: &'static str) -> Error {
    if e.as_database_error()
        .is_some_and(|db| db.is_unique_violation())
    {
        Error(409, msg)
    } else {
        e.into()
    }
}
async fn save_group(app: &Shared, h: &HeaderMap, group: Option<i32>, v: Value) -> ApiResult {
    let actor = admin(app, h).await?;
    size(&v, 2)?;
    let name = v["name"]
        .as_str()
        .filter(|n| display_name(n))
        .ok_or(INVALID)?;
    let theme = theme(&v, "theme")?.ok_or(INVALID)?;
    let mut tx = app.db.begin().await?;
    let query = if let Some(group) = group {
        sqlx::query_scalar::<_,Value>("UPDATE appearance_groups SET name=$1,theme=$2 WHERE id=$3 RETURNING row_to_json(appearance_groups)").bind(name).bind(theme).bind(group)
    } else {
        sqlx::query_scalar::<_,Value>("INSERT INTO appearance_groups(name,theme) VALUES($1,$2) RETURNING row_to_json(appearance_groups)").bind(name).bind(theme)
    };
    let row = query
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| conflict(e, "Choose a different group name"))?
        .ok_or(NO_GROUP)?;
    let event = json!({"group":id(&row),"action":if group.is_some(){"updated"}else{"created"},"theme":theme});
    audit(&mut tx, actor, &event.to_string(), actor, None).await?;
    tx.commit().await?;
    Ok((
        if group.is_some() {
            StatusCode::OK
        } else {
            StatusCode::CREATED
        },
        Json(row),
    )
        .into_response())
}
async fn delete_group(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(group): Path<i32>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    if sqlx::query("DELETE FROM appearance_groups WHERE id=$1")
        .bind(group)
        .execute(&mut *tx)
        .await?
        .rows_affected()
        == 0
    {
        return Err(NO_GROUP);
    }
    audit(
        &mut tx,
        actor,
        &json!({"group":group,"action":"deleted"}).to_string(),
        actor,
        None,
    )
    .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn membership(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(uid): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    size(&v, 1)?;
    let group: Option<i32> =
        serde_json::from_value(v.get("groupId").ok_or(INVALID)?.clone()).map_err(|_| INVALID)?;
    let mut tx = app.db.begin().await?;
    if let Some(group) = group {
        if group <= 0 {
            return Err(INVALID);
        }
        sqlx::query("SELECT id FROM appearance_groups WHERE id=$1 FOR KEY SHARE")
            .bind(group)
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(NO_GROUP)?;
    }
    if sqlx::query("UPDATE accounts SET appearance_group=$1 WHERE id=$2 AND NOT admin")
        .bind(group)
        .bind(uid)
        .execute(&mut *tx)
        .await?
        .rows_affected()
        == 0
    {
        return Err(MISSING);
    }
    sqlx::query("UPDATE profiles SET appearance_group=$1 WHERE created_for=$2 AND EXISTS(SELECT 1 FROM profile_access x WHERE x.profile=profiles.id AND x.account=$2)").bind(group).bind(uid).execute(&mut *tx).await?;
    audit(&mut tx, actor, &v.to_string(), uid, None).await?;
    let user = account(&mut tx, uid).await?;
    tx.commit().await?;
    Ok(Json(user).into_response())
}
async fn templates(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let rows = sqlx::query_scalar::<_, Value>(
        "SELECT row_to_json(t) FROM appearance_templates t ORDER BY lower(name),id",
    )
    .fetch_all(&app.db)
    .await?;
    Ok(Json(rows).into_response())
}
async fn create_template(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(v): Body<Value>,
) -> ApiResult {
    save_template(&app, &h, None, v).await
}
async fn edit_template(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(t): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    save_template(&app, &h, Some(t), v).await
}
async fn save_template(app: &Shared, h: &HeaderMap, t: Option<i32>, v: Value) -> ApiResult {
    let actor = admin(app, h).await?;
    size(&v, if t.is_some() { 4 } else { 3 })?;
    let name = v["name"]
        .as_str()
        .filter(|n| display_name(n))
        .ok_or(INVALID)?;
    if name.trim() != name {
        return Err(Error(400, "Remove spaces at the ends of the template name"));
    }
    let mode = v["mode"]
        .as_str()
        .filter(|s| matches!(*s, "preference" | "lock"))
        .ok_or(INVALID)?;
    let theme = theme(&v, "theme")?;
    let mut tx = app.db.begin().await?;
    let query = if let Some(t) = t {
        let revision = positive(&v["revision"])?;
        sqlx::query_scalar::<_,Value>("UPDATE appearance_templates SET name=$1,mode=$2,theme=$3,revision=revision+1 WHERE id=$4 AND revision=$5 RETURNING row_to_json(appearance_templates)").bind(name).bind(mode).bind(theme).bind(t).bind(revision)
    } else {
        sqlx::query_scalar::<_,Value>("INSERT INTO appearance_templates(name,mode,theme) VALUES($1,$2,$3) RETURNING row_to_json(appearance_templates)").bind(name).bind(mode).bind(theme)
    };
    let row = query
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| conflict(e, "Choose a different template name"))?
        .ok_or(STALE)?;
    let event = json!({"template":id(&row),"revision":row["revision"],"action":if t.is_some(){"updated"}else{"created"},"mode":mode,"theme":theme});
    audit(&mut tx, actor, &event.to_string(), actor, None).await?;
    tx.commit().await?;
    Ok((
        if t.is_some() {
            StatusCode::OK
        } else {
            StatusCode::CREATED
        },
        Json(row),
    )
        .into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Version {
    revision: i32,
}
async fn delete_template(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(t): Path<i32>,
    Query(q): Query<Version>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if q.revision <= 0 {
        return Err(INVALID);
    }
    let mut tx = app.db.begin().await?;
    if sqlx::query("DELETE FROM appearance_templates WHERE id=$1 AND revision=$2")
        .bind(t)
        .bind(q.revision)
        .execute(&mut *tx)
        .await?
        .rows_affected()
        == 0
    {
        return Err(STALE);
    }
    audit(
        &mut tx,
        actor,
        &json!({"template":t,"revision":q.revision,"action":"deleted"}).to_string(),
        actor,
        None,
    )
    .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
fn positive(v: &Value) -> ApiResult<i32> {
    v.as_i64()
        .and_then(|n| i32::try_from(n).ok())
        .filter(|n| *n > 0)
        .ok_or(INVALID)
}
async fn apply(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(t): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    size(&v, 2)?;
    let revision = positive(&v["revision"])?;
    let mut tx = app.db.begin().await?;
    let (mode, theme) = sqlx::query_as::<_, (String, Option<String>)>(
        "SELECT mode,theme FROM appearance_templates WHERE id=$1 AND revision=$2 FOR SHARE",
    )
    .bind(t)
    .bind(revision)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(STALE)?;
    let change =
        json!({"template":t,"revision":revision,"action":"applied","mode":mode,"theme":theme});
    let result = apply_change(&mut tx, actor, &v["members"], change, None).await?;
    tx.commit().await?;
    Ok(Json(result).into_response())
}
async fn copy(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(source): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    size(&v, 2)?;
    let change = json!({"source":source,"action":"copied","mode":"preference","theme":theme(&v,"preferredTheme")?});
    let mut tx = app.db.begin().await?;
    let result = apply_change(&mut tx, actor, &v["members"], change, Some(source)).await?;
    tx.commit().await?;
    Ok(Json(result).into_response())
}
async fn apply_change(
    db: &mut PgConnection,
    actor: i32,
    members: &Value,
    change: Value,
    source: Option<i32>,
) -> ApiResult<Vec<Value>> {
    let mut members = members
        .as_array()
        .ok_or(INVALID)?
        .iter()
        .map(positive)
        .collect::<ApiResult<Vec<_>>>()?;
    if !(1..=100).contains(&members.len()) {
        return Err(INVALID);
    }
    members.sort_unstable();
    if members.windows(2).any(|p| p[0] == p[1]) {
        return Err(Error(400, "Select each member only once"));
    }
    let mut ids = members.clone();
    if let Some(source) = source {
        if ids.contains(&source) {
            return Err(Error(400, "Exclude the source account from the selection"));
        }
        ids.push(source);
    }
    let locked=sqlx::query_as::<_,(i32,Option<String>)>("SELECT id,preferred_theme FROM accounts WHERE id=ANY($1) AND NOT admin ORDER BY id FOR UPDATE").bind(&ids).fetch_all(&mut *db).await?;
    if locked.len() != ids.len() {
        return Err(Error(404, "Select only existing regular members"));
    }
    let theme = change["theme"].as_str();
    if locked
        .iter()
        .any(|(id, t)| Some(*id) == source && t.as_deref() != theme)
    {
        return Err(Error(
            409,
            "The source preference changed. Reload templates and review it again.",
        ));
    }
    let field = if change["mode"] == "lock" {
        "locked_theme"
    } else {
        "preferred_theme"
    };
    let rows=sqlx::query_scalar::<_,Value>(&format!("WITH updated AS (UPDATE accounts SET {field}=$1 WHERE id=ANY($2) AND NOT admin RETURNING {FIELDS}) SELECT row_to_json(updated) FROM updated"))
        .bind(theme).bind(&members).fetch_all(&mut *db).await?;
    sqlx::query("INSERT INTO audit(actor,action,subject) SELECT $1,$2,id FROM accounts WHERE id=ANY($3) ORDER BY id").bind(actor).bind(change.to_string()).bind(&members).execute(&mut *db).await?;
    sqlx::query(&format!("UPDATE profiles SET {field}=$1 WHERE created_for=ANY($2) AND EXISTS(SELECT 1 FROM profile_access x WHERE x.profile=profiles.id AND x.account=profiles.created_for)")).bind(theme).bind(&members).execute(db).await?;
    Ok(rows)
}
