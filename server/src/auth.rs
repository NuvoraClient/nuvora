use crate::{
    Shared,
    api::*,
    security::{digest, hash, matches, token},
};
use axum::{
    Json,
    extract::State,
    http::{HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use nuvora_core::{valid_password, valid_username};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/setup", "post", post(setup));
    r.add("/api/login", "post", post(login));
    r.add("/api/logout", "post", post(logout));
    r.add("/api/refresh", "post", post(refresh));
    r.add("/api/me", "get", get(me));
    r.add("/api/pairing", "post", post(pairing));
    r.add("/api/pairing/status", "post", post(pair_status));
    r.add("/api/pairing/cancel", "post", post(pair_cancel));
    r.add("/api/pairing/preview", "post", post(preview));
    r.add("/api/pairing/redeem", "post", post(redeem));
}
pub fn access(h: &HeaderMap) -> String {
    digest(cookie(h, "nuvora").unwrap_or(""))
}
fn refresh_digest(h: &HeaderMap) -> String {
    digest(cookie(h, "nuvora_refresh").unwrap_or(""))
}
pub const FIELDS: &str = r#"id,username,admin,can_import AS "canImport",disabled,device_limit AS "deviceLimit",playback_limit AS "playbackLimit",
coalesce(locked_theme,preferred_theme,(SELECT theme FROM appearance_groups WHERE id=appearance_group),(SELECT default_theme FROM server_settings),'dark') AS theme,
appearance_group AS "groupId",(SELECT theme FROM appearance_groups WHERE id=appearance_group) AS "groupTheme",
locked_theme AS "lockedTheme", preferred_theme AS "preferredTheme",coalesce((SELECT default_theme FROM server_settings),'dark') AS "defaultTheme""#;

pub async fn account(db: &mut PgConnection, id: i32) -> ApiResult<Value> {
    Ok(sqlx::query_scalar(&format!(
        "SELECT row_to_json(a) FROM (SELECT {FIELDS} FROM accounts WHERE id=$1) a"
    ))
    .bind(id)
    .fetch_one(db)
    .await?)
}
async fn signed_in(app: &Shared, access: &str) -> ApiResult<Value> {
    let user=sqlx::query_scalar::<_,Value>(r#"
    SELECT row_to_json(info) FROM (
    SELECT a.id,a.username,a.admin,a.disabled,a.device_limit AS "deviceLimit",a.playback_limit AS "playbackLimit",
    coalesce(v.default_theme,'dark') AS "defaultTheme",p.id AS "profileId",p.name AS "profileName",
    coalesce(x.settings,false) AS "canEdit",coalesce(x.sources,false) AS "canImport",p.appearance_group AS "groupId",
    p.preferred_theme AS "preferredTheme",coalesce(v.enforced->>'theme',l.data#>>'{}',p.locked_theme,g.enforced->>'theme') AS "lockedTheme",
    coalesce(g.preferences->>'theme',g.theme,v.preferences->>'theme') AS "groupTheme",
    coalesce(v.enforced->>'theme',l.data#>>'{}',p.locked_theme,g.enforced->>'theme',p.preferred_theme,
        g.preferences->>'theme',g.theme,v.preferences->>'theme',v.default_theme,'dark') AS theme,
    (SELECT count(*)::int FROM profile_access WHERE account=s.account) AS "profileCount"
    FROM sessions s JOIN accounts a ON a.id=s.account CROSS JOIN server_settings v
    LEFT JOIN profile_access x ON x.account=s.account AND x.profile=s.profile
    LEFT JOIN profiles p ON p.id=x.profile LEFT JOIN appearance_groups g ON g.id=p.appearance_group
    LEFT JOIN sync_policy l ON l.owner=p.id AND l.name='theme'
    WHERE s.digest=$1 AND s.expires>now() AND s.access_expires>now() AND NOT a.disabled
    ) info"#).bind(access).fetch_optional(&app.db).await?;
    user.ok_or(SIGN_IN)
}
pub async fn current(app: &Shared, h: &HeaderMap) -> ApiResult<Value> {
    let user = signed_in(app, &access(h)).await?;
    check_account(h, id(&user))?;
    Ok(user)
}
fn check_account(h: &HeaderMap, account: i32) -> ApiResult<()> {
    if header(h, "x-nuvora-account").is_some_and(|a| !a.is_empty() && a != account.to_string()) {
        return Err(Error(401, "Account changed. Sign in again."));
    }
    Ok(())
}
pub fn id(user: &Value) -> i32 {
    user["id"].as_i64().unwrap() as i32
}
pub async fn admin(app: &Shared, h: &HeaderMap) -> ApiResult<i32> {
    let user = current(app, h).await?;
    if user["admin"] != true {
        return Err(Error(403, "Administrator access required"));
    }
    Ok(id(&user))
}
pub async fn scoped(app: &Shared, h: &HeaderMap) -> ApiResult<(i32, Value)> {
    let user = current(app, h).await?;
    let id = check_profile(h, user["profileId"].as_i64().map(|n| n as i32))?;
    Ok((id, user))
}
// A library read needs the active grant, without the theme policy,
// appearance group, profile count or full account JSON. Never cache this
// decision across requests, including requests that share a picker read.
pub async fn profile_id(app: &Shared, h: &HeaderMap) -> ApiResult<i32> {
    let (account, profile) = sqlx::query_as::<_, (i32, Option<i32>)>(
        "SELECT s.account,x.profile FROM sessions s JOIN accounts a ON a.id=s.account
         LEFT JOIN profile_access x ON x.account=s.account AND x.profile=s.profile
         WHERE s.digest=$1 AND s.expires>now() AND s.access_expires>now() AND NOT a.disabled",
    )
    .bind(access(h))
    .fetch_optional(&app.db)
    .await?
    .ok_or(SIGN_IN)?;
    check_account(h, account)?;
    check_profile(h, profile)
}
fn check_profile(h: &HeaderMap, profile: Option<i32>) -> ApiResult<i32> {
    let fail = || Error(403, "Choose a profile");
    let id = profile.ok_or_else(fail)?;
    if header(h, "x-nuvora-profile").is_some_and(|p| !p.is_empty() && p != id.to_string()) {
        return Err(fail());
    }
    Ok(id)
}
async fn me(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let mut user = current(&app, &h).await?;
    for fields in [
        nuvora_core::compatibility(),
        json!({"watchPartyVersion":1,"familyVersion":2,"guideArtwork":true,"guideCountsVersion":1,"bufferedPause":true,"catalogVersion":4,"playlistDeltaVersion":1,"syncVersion":9}),
    ] {
        user.as_object_mut()
            .unwrap()
            .extend(fields.as_object().unwrap().clone());
    }
    Ok(Json(user).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Credentials {
    username: String,
    password: String,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Setup {
    username: String,
    password: String,
    #[serde(default, deserialize_with = "crate::api::optional")]
    code: Option<String>,
}

pub async fn provision(
    db: &mut PgConnection,
    id: i32,
    name: &str,
    automatic: bool,
    pin: Option<String>,
    settings: bool,
    sources: bool,
) -> ApiResult<()> {
    sqlx::query("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE")
        .execute(&mut *db)
        .await?;
    let created=sqlx::query("INSERT INTO profiles(id,name,created_for,pin) VALUES($1::integer,CASE WHEN $3 AND EXISTS(SELECT 1 FROM profiles WHERE lower(name)=lower($2)) THEN left($2,36)||' · '||($1::integer)::text ELSE $2 END,$1,$4) ON CONFLICT DO NOTHING")
        .bind(id).bind(name).bind(automatic).bind(pin).execute(&mut *db).await?;
    if created.rows_affected() == 0 {
        return Err(Error(409, "Choose a different profile name"));
    }
    sqlx::query("INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$1,$2,$3)")
        .bind(id)
        .bind(settings)
        .bind(sources)
        .execute(&mut *db)
        .await?;
    sqlx::query("INSERT INTO profile_connections(profile,connection) SELECT $1,id FROM connections WHERE all_profiles ON CONFLICT DO NOTHING").bind(id).execute(db).await?;
    Ok(())
}
async fn setup(State(app): State<Shared>, Body(input): Body<Setup>) -> ApiResult {
    if !valid_username(&input.username)
        || !valid_password(&input.password)
        || input.code.as_ref().is_some_and(|s| s.len() > 256)
    {
        return Err(INVALID);
    }
    if app.code.is_some() && app.code != input.code {
        return Err(Error(403, "Invalid setup code"));
    }
    let name = input.username.to_lowercase();
    let secret = hash(&input.password).await?;
    let mut tx = app.db.begin().await?;
    let uid=sqlx::query_scalar::<_,i32>("INSERT INTO accounts(username,password,admin) VALUES($1,$2,true) ON CONFLICT DO NOTHING RETURNING id").bind(&name).bind(secret).fetch_optional(&mut *tx).await?.ok_or(Error(409,"Server already configured"))?;
    provision(&mut tx, uid, &name, true, None, true, true).await?;
    let user = account(&mut tx, uid).await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(user)).into_response())
}
async fn login(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(input): Body<Credentials>,
) -> ApiResult {
    if !valid_username(&input.username) || !valid_password(&input.password) {
        return Err(INVALID);
    }
    let name = input.username.to_lowercase();
    let key = format!("login/{name}");
    let stamp = app.budgets.reserve(&key, 10)?;
    let (user, secret, disabled) = sqlx::query_as::<_, (i32, String, bool)>(
        "SELECT id,password,disabled FROM accounts WHERE username=$1",
    )
    .bind(name)
    .fetch_optional(&app.db)
    .await?
    .unwrap_or((0, String::new(), true));
    if !matches(&input.password, &secret).await? || disabled {
        return Err(Error(401, "Invalid username or password"));
    }
    app.budgets.success(&key, stamp);
    issue(&app, &h, user, secret, None).await
}
fn cookies(
    app: &Shared,
    mut response: Response,
    access: &str,
    refresh: &str,
    seconds: i32,
) -> Response {
    let secure = if app.origin.as_ref().is_some_and(|o| o.scheme() == "https") {
        "; Secure"
    } else {
        ""
    };
    for (name, value, path, age) in [
        ("nuvora", access, "/", seconds.min(900)),
        ("nuvora_refresh", refresh, "/api", seconds),
    ] {
        let field = format!(
            "{name}={value}; Max-Age={age}; Path={path}; HttpOnly{secure}; SameSite=Strict"
        );
        response
            .headers_mut()
            .append("set-cookie", field.parse().unwrap());
    }
    response
}
async fn issue(
    app: &Shared,
    h: &HeaderMap,
    user: i32,
    secret: String,
    pair: Option<String>,
) -> ApiResult {
    let access = token();
    let refresh = token();
    let device: String = header(h, "user-agent")
        .unwrap_or("Unknown device")
        .chars()
        .take(160)
        .collect();
    let installation = header(h, "x-nuvora-installation")
        .filter(|s| {
            s.len() == 32
                && s.bytes()
                    .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
        })
        .map(|s| digest(&format!("{user}/{s}")));
    sqlx::query("DELETE FROM sessions WHERE expires<=now()")
        .execute(&app.db)
        .await?;
    let mut tx = app.db.begin().await?;
    let (limit,admin)=sqlx::query_as::<_,(Option<i32>,bool)>("SELECT device_limit,admin FROM accounts WHERE id=$1 AND NOT disabled AND password=$2 FOR UPDATE").bind(user).bind(secret).fetch_optional(&mut *tx).await?.ok_or(Error(401,"Account unavailable"))?;
    let long = !admin
        && installation.is_some()
        && header(h, "x-nuvora-stay-signed-in") == Some("1")
        && !h.contains_key("origin")
        && !h.contains_key("sec-fetch-mode")
        && device.starts_with("Nuvora Android/");
    let seconds = if long { 30 * 86400 } else { 43200 };
    if let Some(code) = pair {
        let result=sqlx::query("DELETE FROM pairing p USING sessions s WHERE p.digest=$1 AND p.issuer=s.id AND s.account=$2 AND p.expires>clock_timestamp() AND s.expires>clock_timestamp()").bind(code).bind(user).execute(&mut *tx).await?;
        if result.rows_affected() == 0 {
            return Err(BAD_PAIR);
        }
    }
    if let Some(max) = limit {
        let count: i32 = sqlx::query_scalar(
            "SELECT count(*)::int FROM sessions WHERE account=$1 AND expires>clock_timestamp()",
        )
        .bind(user)
        .fetch_one(&mut *tx)
        .await?;
        if count >= max {
            return Err(Error(
                409,
                "Device limit reached. Sign out on another device or ask your administrator.",
            ));
        }
    }
    sqlx::query("INSERT INTO sessions(digest,account,expires,device,refresh_digest,access_expires,preference_key,profile)
        VALUES($1,$2,now()+make_interval(secs=>$5),$3,$4,now()+interval '15 minutes',$6,
        (SELECT CASE WHEN count(*)=1 AND count(p.pin)=0 THEN min(p.id) END FROM profile_access x JOIN profiles p ON p.id=x.profile WHERE x.account=$2))")
        .bind(digest(&access)).bind(user).bind(device).bind(digest(&refresh)).bind(f64::from(seconds)).bind(installation).execute(&mut *tx).await?;
    tx.commit().await?;
    let user = signed_in(app, &digest(&access)).await?;
    Ok(cookies(
        app,
        Json(user).into_response(),
        &access,
        &refresh,
        seconds,
    ))
}
async fn revoke_used(db: &mut PgConnection, old: String) -> ApiResult<()> {
    sqlx::query("DELETE FROM sessions WHERE id=(SELECT device FROM used_refresh WHERE digest=$1)")
        .bind(old)
        .execute(db)
        .await?;
    Ok(())
}
async fn refresh(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    if cookie(&h, "nuvora_refresh").is_none() {
        return Err(SIGN_IN);
    }
    let old = refresh_digest(&h);
    let access = token();
    let refresh = token();
    let mut tx = app.db.begin().await?;
    let row=sqlx::query_as::<_,(i32,i32)>("UPDATE sessions s SET digest=$1,refresh_digest=$2,access_expires=least(s.expires,now()+interval '15 minutes') FROM accounts a WHERE s.refresh_digest=$3 AND s.expires>now() AND a.id=s.account AND NOT a.disabled RETURNING s.id,ceil(extract(epoch from s.expires-now()))::integer")
        .bind(digest(&access)).bind(digest(&refresh)).bind(&old).fetch_optional(&mut *tx).await?;
    let Some((device, remaining)) = row else {
        revoke_used(&mut tx, old).await?;
        tx.commit().await?;
        return Err(SIGN_IN);
    };
    sqlx::query("INSERT INTO used_refresh(digest,device) VALUES($1,$2)")
        .bind(old)
        .bind(device)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(cookies(
        &app,
        StatusCode::NO_CONTENT.into_response(),
        &access,
        &refresh,
        remaining,
    ))
}
async fn logout(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let mut tx = app.db.begin().await?;
    sqlx::query("DELETE FROM sessions WHERE digest=$1 OR refresh_digest=$2")
        .bind(access(&h))
        .bind(refresh_digest(&h))
        .execute(&mut *tx)
        .await?;
    revoke_used(&mut tx, refresh_digest(&h)).await?;
    tx.commit().await?;
    Ok(cookies(
        &app,
        StatusCode::NO_CONTENT.into_response(),
        "",
        "",
        0,
    ))
}
const BAD_PAIR: Error = Error(401, "Invalid or expired pairing code");
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Pair {
    code: String,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Redeem {
    code: String,
    #[serde(default, deserialize_with = "crate::api::optional")]
    username: Option<String>,
}
fn pair_digest(code: &str) -> ApiResult<String> {
    if code.len() != 12 || !code.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(INVALID);
    }
    Ok(digest(&code.to_uppercase()))
}
async fn pairing(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    current(&app, &h).await?;
    let code = token()[..12].to_uppercase();
    if sqlx::query("INSERT INTO pairing(digest,issuer,expires) SELECT $1,id,now()+interval '2 minutes' FROM sessions WHERE digest=$2 AND expires>now() AND access_expires>now() ON CONFLICT(issuer) DO UPDATE SET digest=excluded.digest,expires=excluded.expires")
        .bind(digest(&code)).bind(access(&h)).execute(&app.db).await?.rows_affected()==0{return Err(SIGN_IN)}
    Ok(Json(json!({"code":code})).into_response())
}
async fn pair_status(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(input): Body<Pair>,
) -> ApiResult {
    current(&app, &h).await?;
    let remaining=sqlx::query_scalar::<_,i32>("SELECT ceil(extract(epoch FROM least(p.expires,s.expires)-now()))::int FROM pairing p,sessions s WHERE p.issuer=s.id AND s.digest=$1 AND p.digest=$2 AND p.expires>now() AND s.expires>now()")
        .bind(access(&h)).bind(pair_digest(&input.code)?).fetch_optional(&app.db).await?.unwrap_or(0);
    Ok(Json(json!({"remaining":remaining})).into_response())
}
async fn pair_cancel(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(input): Body<Pair>,
) -> ApiResult {
    current(&app, &h).await?;
    let result=sqlx::query("DELETE FROM pairing p USING sessions s WHERE p.issuer=s.id AND s.digest=$1 AND p.digest=$2 AND p.expires>now() AND s.expires>now()")
        .bind(access(&h)).bind(pair_digest(&input.code)?).execute(&app.db).await?;
    Ok(Json(json!({"cancelled":result.rows_affected()==1})).into_response())
}
async fn preview(State(app): State<Shared>, Body(input): Body<Pair>) -> ApiResult {
    let username=sqlx::query_scalar::<_,String>("SELECT a.username FROM pairing p,sessions s,accounts a WHERE p.digest=$1 AND p.issuer=s.id AND s.account=a.id AND NOT a.disabled AND s.expires>now() AND p.expires>now()").bind(pair_digest(&input.code)?).fetch_optional(&app.db).await?.ok_or(BAD_PAIR)?;
    Ok(Json(json!({"username":username})).into_response())
}
async fn redeem(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Redeem>) -> ApiResult {
    let code = pair_digest(&input.code)?;
    if input.username.as_ref().is_some_and(|s| !valid_username(s)) {
        return Err(INVALID);
    }
    if sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT 1 FROM sessions WHERE expires>now() AND (digest=$1 OR refresh_digest=$2))")
        .bind(access(&h)).bind(refresh_digest(&h)).fetch_one(&app.db).await?{return Err(Error(409,"Already signed in. Reload to continue with your account."))}
    let (user,secret)=sqlx::query_as::<_,(i32,String)>("SELECT a.id,a.password FROM pairing p,sessions s,accounts a WHERE p.digest=$1 AND p.issuer=s.id AND s.account=a.id AND NOT a.disabled AND s.expires>now() AND p.expires>now() AND ($2::text IS NULL OR a.username=$2)").bind(&code).bind(input.username).fetch_optional(&app.db).await?.ok_or(BAD_PAIR)?;
    issue(&app, &h, user, secret, Some(code)).await
}
