use crate::{
    Shared,
    accounts::audit,
    api::*,
    auth::*,
    security::{hash, matches},
};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use nuvora_core::valid_pin;
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/profiles", "get", get(list));
    r.add("/api/profiles/{id}/unlock", "post", post(unlock));
    r.add("/api/profiles/lock", "post", post(lock));
    r.add("/api/admin/profiles", "get", get(directory));
    r.add("/api/admin/profiles", "post", post(create));
    r.add("/api/admin/profiles/{id}", "put", put(update));
    r.add("/api/admin/profiles/{id}", "delete", delete(remove));
    r.add("/api/admin/profiles/{id}/access", "put", put(grant));
}
const REVIEW: Error = Error(400, "Review profile details and permissions");
async fn list(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    let rows=sqlx::query_scalar::<_,Value>("SELECT row_to_json(p) FROM (SELECT p.id,p.name,p.avatar,p.pin IS NOT NULL AS protected,x.settings,x.sources FROM profile_access x JOIN profiles p ON x.profile=p.id WHERE x.account=$1 ORDER BY p.id) p").bind(uid).fetch_all(&app.db).await?;
    Ok(Json(rows).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Pin {
    #[serde(default, deserialize_with = "optional")]
    pin: Option<String>,
}
async fn unlock(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(profile): Path<i32>,
    Body(input): Body<Pin>,
) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    if profile <= 0 || input.pin.as_deref().is_some_and(|s| !valid_pin(s)) {
        return Err(REVIEW);
    }
    let denied = || Error(403, "Profile unavailable or incorrect PIN");
    let encoded=sqlx::query_scalar::<_,Option<String>>("SELECT p.pin FROM profiles p JOIN profile_access x ON x.profile=p.id WHERE p.id=$1 AND x.account=$2").bind(profile).bind(uid).fetch_optional(&app.db).await?.ok_or_else(denied)?;
    if let Some(secret) = &encoded {
        let key = format!("pin/{profile}");
        let stamp = app.budgets.reserve(&key, 10)?;
        if !matches(input.pin.as_deref().unwrap_or(""), secret).await? {
            return Err(denied());
        }
        app.budgets.success(&key, stamp);
    }
    let mut tx = app.db.begin().await?;
    let device=sqlx::query_scalar::<_,i32>("SELECT s.id FROM sessions s JOIN profile_access x ON x.account=s.account JOIN profiles p ON p.id=x.profile WHERE s.digest=$1 AND s.account=$2 AND p.id=$3 AND p.pin IS NOT DISTINCT FROM $4 AND s.access_expires>now() AND s.expires>now() FOR UPDATE OF p,x,s")
        .bind(access(&h)).bind(uid).bind(profile).bind(encoded).fetch_optional(&mut *tx).await?.ok_or(Error(403,"Profile changed"))?;
    sqlx::query("DELETE FROM playbacks WHERE device=$1")
        .bind(device)
        .execute(&mut *tx)
        .await?;
    sqlx::query("UPDATE sessions SET profile=$1 WHERE id=$2")
        .bind(profile)
        .bind(device)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(Json(current(&app, &h).await?).into_response())
}
async fn lock(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    current(&app, &h).await?;
    sqlx::query("WITH cleared AS (UPDATE sessions SET profile=NULL WHERE digest=$1 RETURNING id) DELETE FROM playbacks WHERE device IN (SELECT id FROM cleared)").bind(access(&h)).execute(&app.db).await?;
    Ok(Json(json!({"locked":true})).into_response())
}
async fn directory(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let rows=sqlx::query_scalar::<_,Value>(r#"SELECT row_to_json(p) FROM (SELECT p.id,p.name,p.avatar,p.revision,p.appearance_group AS "group",p.pin IS NOT NULL AS protected,
 coalesce((SELECT json_agg(json_build_object('account',x.account,'settings',x.settings,'sources',x.sources) ORDER BY account) FROM profile_access x WHERE profile=p.id),'[]') AS access FROM profiles p ORDER BY id) p"#).fetch_all(&app.db).await?;
    Ok(Json(rows).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Profile {
    name: String,
    #[serde(default, deserialize_with = "optional")]
    avatar: Option<String>,
    #[serde(default, deserialize_with = "optional")]
    pin: Option<Option<String>>,
    #[serde(default, deserialize_with = "optional")]
    group: Option<Option<i32>>,
    #[serde(default, deserialize_with = "optional")]
    revision: Option<i32>,
}
impl Profile {
    async fn validate(&mut self, editing: bool) -> ApiResult<Option<String>> {
        self.name = self.name.trim().to_owned();
        if !(1..=48).contains(&self.name.encode_utf16().count())
            || !matches!(
                self.avatar.as_deref().unwrap_or("violet"),
                "violet" | "sky" | "rose" | "amber" | "mint" | "blue"
            )
            || self.group.flatten().is_some_and(|id| id <= 0)
            || self.revision.is_some() != editing
            || self.revision.is_some_and(|r| r <= 0)
        {
            return Err(REVIEW);
        }
        match self.pin.as_ref().and_then(|p| p.as_deref()) {
            Some(pin) if valid_pin(pin) => Ok(Some(hash(pin).await?)),
            Some(_) => Err(REVIEW),
            None => Ok(None),
        }
    }
}
pub async fn release(db: &mut PgConnection, profile: i32, uid: Option<i32>) -> ApiResult<()> {
    sqlx::query("DELETE FROM playbacks WHERE device IN (SELECT id FROM sessions WHERE profile=$1 AND ($2::integer IS NULL OR account=$2) FOR UPDATE)").bind(profile).bind(uid).execute(&mut *db).await?;
    sqlx::query(
        "UPDATE sessions SET profile=null WHERE profile=$1 AND ($2::integer IS NULL OR account=$2)",
    )
    .bind(profile)
    .bind(uid)
    .execute(db)
    .await?;
    Ok(())
}
async fn create(State(app): State<Shared>, h: HeaderMap, Body(mut p): Body<Profile>) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let secret = p.validate(false).await?;
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE")
        .execute(&mut *tx)
        .await?;
    let row=sqlx::query_scalar::<_,Value>("WITH created AS (INSERT INTO profiles(name,avatar,pin,appearance_group) VALUES($1,$2,$3,$4) ON CONFLICT DO NOTHING RETURNING id,name,avatar,revision) SELECT row_to_json(created) FROM created")
        .bind(p.name).bind(p.avatar.as_deref().unwrap_or("violet")).bind(secret).bind(p.group.flatten()).fetch_optional(&mut *tx).await?.ok_or(Error(409,"Choose a different profile name"))?;
    sqlx::query("INSERT INTO profile_connections(profile,connection) SELECT $1,id FROM connections WHERE all_profiles ON CONFLICT DO NOTHING").bind(id(&row)).execute(&mut *tx).await?;
    audit(&mut tx, actor, "profile_created", actor, Some(id(&row))).await?;
    tx.commit().await?;
    Ok(Json(row).into_response())
}
async fn update(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(profile): Path<i32>,
    Body(mut p): Body<Profile>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let secret = p.validate(true).await?;
    let mut tx = app.db.begin().await?;
    let revision=sqlx::query_scalar::<_,i32>("UPDATE profiles SET name=$2,avatar=$3,pin=CASE WHEN $4 THEN $5 ELSE pin END,appearance_group=CASE WHEN $6 THEN $7 ELSE appearance_group END,revision=revision+1 WHERE id=$1 AND revision=$8 RETURNING revision")
        .bind(profile).bind(p.name).bind(p.avatar.as_deref().unwrap_or("violet")).bind(p.pin.is_some()).bind(secret).bind(p.group.is_some()).bind(p.group.flatten()).bind(p.revision).fetch_optional(&mut *tx).await?.ok_or(Error(409,"Reload profile"))?;
    if p.pin.is_some() {
        release(&mut tx, profile, None).await?
    }
    audit(&mut tx, actor, "profile_changed", actor, Some(profile)).await?;
    tx.commit().await?;
    Ok(Json(json!({"revision":revision})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Revision {
    revision: i32,
}
async fn remove(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(profile): Path<i32>,
    Query(q): Query<Revision>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if q.revision <= 0 || profile <= 0 {
        return Err(REVIEW);
    }
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE")
        .execute(&mut *tx)
        .await?;
    let revision =
        sqlx::query_scalar::<_, i32>("SELECT revision FROM profiles WHERE id=$1 FOR UPDATE")
            .bind(profile)
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(Error(404, "Profile unavailable"))?;
    if revision != q.revision {
        return Err(Error(
            409,
            "The profile changed. Review it before deleting.",
        ));
    }
    release(&mut tx, profile, None).await?;
    sqlx::query("DELETE FROM playlists WHERE owner=$1 AND connection IS NOT NULL")
        .bind(profile)
        .execute(&mut *tx)
        .await?;
    sqlx::query("DELETE FROM profiles WHERE id=$1")
        .bind(profile)
        .execute(&mut *tx)
        .await?;
    audit(&mut tx, actor, "profile_removed", actor, Some(profile)).await?;
    tx.commit().await?;
    Ok(Json(json!({"removed":true})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Access {
    watch: bool,
    settings: bool,
    sources: bool,
    account: i32,
    revision: i32,
}
async fn grant(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(profile): Path<i32>,
    Body(data): Body<Access>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if data.revision <= 0 || data.account <= 0 || profile <= 0 {
        return Err(REVIEW);
    }
    let mut tx = app.db.begin().await?;
    let revision=sqlx::query_scalar::<_,i32>("UPDATE profiles SET revision=revision+1 WHERE id=$1 AND revision=$2 AND EXISTS(SELECT 1 FROM accounts WHERE id=$3) RETURNING revision")
        .bind(profile).bind(data.revision).bind(data.account).fetch_optional(&mut *tx).await?.ok_or(Error(409,"Reload profiles and users"))?;
    sqlx::query("UPDATE accounts SET can_import=$1 WHERE id=$2 AND EXISTS(SELECT 1 FROM profiles WHERE id=$3 AND created_for=$2)").bind(data.watch&&data.sources).bind(data.account).bind(profile).execute(&mut *tx).await?;
    if data.watch {
        sqlx::query("INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$2,$3,$4) ON CONFLICT(account,profile) DO UPDATE SET settings=$3,sources=$4")
            .bind(data.account).bind(profile).bind(data.settings).bind(data.sources).execute(&mut *tx).await?;
    } else {
        sqlx::query("DELETE FROM profile_access WHERE account=$1 AND profile=$2")
            .bind(data.account)
            .bind(profile)
            .execute(&mut *tx)
            .await?;
    }
    release(&mut tx, profile, Some(data.account)).await?;
    audit(
        &mut tx,
        actor,
        "profile_access",
        data.account,
        Some(profile),
    )
    .await?;
    tx.commit().await?;
    Ok(Json(json!({"revision":revision})).into_response())
}
