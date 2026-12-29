use crate::{Shared, accounts::audit, api::*, auth::*, security::digest};
use axum::{
    Json,
    extract::{Path, State},
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    r.add("/api/devices", "get", get(list));
    r.add("/api/devices/{id}", "delete", delete(revoke));
    r.add("/api/devices/{id}/name", "put", put(rename));
    r.add("/api/devices/sign-out-others", "post", post(sign_out));
    r.add("/api/users/{id}/devices", "get", get(member_list));
    r.add(
        "/api/users/{id}/devices/{device}",
        "delete",
        delete(member_revoke),
    );
    r.add("/api/devices/{id}/stop-playback", "post", post(stop));
    r.add(
        "/api/users/{id}/devices/{device}/stop-playback",
        "post",
        post(member_stop),
    );
    r.add("/api/devices/version", "post", post(report));
    r.add("/api/devices/remind-update", "post", post(remind));
}
const GONE: Error = Error(404, "Device unavailable");
async fn devices(
    db: &mut PgConnection,
    uid: i32,
    session: Option<String>,
) -> ApiResult<Vec<Value>> {
    let mut rows=sqlx::query_scalar::<_,Value>(r#"SELECT row_to_json(d) FROM (
    SELECT s.id,s.device,s.name,to_char(s.started AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"') AS started,
    to_char(s.expires AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"') AS expires,s.client,
    to_char(s.reported AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"') AS reported,s.reminder,
    s.digest=$2 AND s.access_expires>statement_timestamp() AS current,
    count(p.id)::int AS "activePlaybacks",max(p.id) AS "lastPlaybackId"
    FROM sessions s LEFT JOIN playbacks p ON p.device=s.id AND NOT p.paused AND p.expires>statement_timestamp()
    WHERE s.account=$1 AND s.expires>statement_timestamp()
    GROUP BY s.id,s.client,s.reported,s.reminder,s.device,s.name,s.started,s.expires,s.digest,s.access_expires
    ORDER BY s.started DESC,s.id DESC) d"#).bind(uid).bind(&session).fetch_all(db).await?;
    if session.is_none() {
        for row in &mut rows {
            row.as_object_mut().unwrap().remove("current");
        }
    } else {
        let index = rows
            .iter()
            .position(|row| row["current"] == true)
            .ok_or(SIGN_IN)?;
        if rows.len() > 1 {
            let others = rows
                .iter()
                .filter(|row| row["current"] != true)
                .map(|v| {
                    json!([
                        v["id"],
                        v["name"],
                        v["activePlaybacks"],
                        v["lastPlaybackId"]
                    ])
                })
                .collect::<Vec<_>>();
            rows[index]["signOutReview"] =
                json!(digest(&json!([uid, rows[index]["id"], others]).to_string()));
        }
    }
    Ok(rows)
}
async fn list(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    Ok(Json(devices(&mut *app.db.acquire().await?, uid, Some(access(&h))).await?).into_response())
}
async fn member_list(State(app): State<Shared>, h: HeaderMap, Path(uid): Path<i32>) -> ApiResult {
    admin(&app, &h).await?;
    let mut db = app.db.acquire().await?;
    sqlx::query("SELECT id FROM accounts WHERE id=$1 AND NOT admin")
        .bind(uid)
        .fetch_optional(&mut *db)
        .await?
        .ok_or(Error(404, "User not found"))?;
    Ok(Json(devices(&mut db, uid, None).await?).into_response())
}
async fn revoke(State(app): State<Shared>, h: HeaderMap, Path(device): Path<i32>) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    if sqlx::query("DELETE FROM sessions WHERE id=$1 AND account=$2 AND digest<>$3")
        .bind(device)
        .bind(uid)
        .bind(access(&h))
        .execute(&app.db)
        .await?
        .rows_affected()
        == 0
    {
        return Err(GONE);
    }
    Ok(StatusCode::NO_CONTENT.into_response())
}
async fn member_revoke(
    State(app): State<Shared>,
    h: HeaderMap,
    Path((uid, device)): Path<(i32, i32)>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if uid < 1 || device < 1 {
        return Err(INVALID);
    }
    let mut tx = app.db.begin().await?;
    if sqlx::query("DELETE FROM sessions s USING accounts a WHERE s.account=a.id AND NOT a.admin AND s.account=$1 AND s.id=$2 AND s.expires>now()").bind(uid).bind(device).execute(&mut *tx).await?.rows_affected()==0{return Err(GONE)}
    audit(
        &mut tx,
        actor,
        &json!({"action":"device_revoked","device":device}).to_string(),
        uid,
        None,
    )
    .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
pub fn display_name(name: &str) -> bool {
    static NAME: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
        regex::Regex::new(r"^[\p{L}\p{N}][\p{L}\p{M}\p{N} ._'()-]*$").unwrap()
    });
    name.encode_utf16().count() <= 48 && NAME.is_match(name)
}
async fn rename(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(device): Path<i32>,
    Body(data): Body<Value>,
) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    if data
        .as_object()
        .is_none_or(|o| o.len() != 1 || !o.contains_key("name"))
    {
        return Err(INVALID);
    }
    let name: Option<String> = serde_json::from_value(data["name"].clone()).map_err(|_| INVALID)?;
    let name = name.as_deref().map(str::trim);
    if name.is_some_and(|v| !display_name(v)) {
        return Err(INVALID);
    }
    if sqlx::query("UPDATE sessions SET name=$1 WHERE id=$2 AND account=$3 AND expires>now()")
        .bind(name)
        .bind(device)
        .bind(uid)
        .execute(&app.db)
        .await?
        .rows_affected()
        == 0
    {
        return Err(GONE);
    }
    Ok(Json(json!({"name":name})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Review {
    review: String,
}
async fn sign_out(State(app): State<Shared>, h: HeaderMap, Body(data): Body<Review>) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    if data.review.len() != 64
        || !data
            .review
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
    {
        return Err(INVALID);
    }
    let session = access(&h);
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT id FROM accounts WHERE id=$1 AND NOT disabled FOR UPDATE")
        .bind(uid)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(SIGN_IN)?;
    sqlx::query("SELECT id FROM sessions WHERE account=$1 ORDER BY id FOR UPDATE")
        .bind(uid)
        .execute(&mut *tx)
        .await?;
    sqlx::query("SELECT p.id FROM playbacks p JOIN sessions s ON p.device=s.id WHERE s.account=$1 AND s.digest<>$2 ORDER BY p.id FOR UPDATE OF p").bind(uid).bind(&session).execute(&mut *tx).await?;
    let rows = devices(&mut tx, uid, Some(session.clone())).await?;
    if !rows
        .iter()
        .any(|v| v["current"] == true && v["signOutReview"] == data.review)
    {
        return Err(Error(409, "Devices changed. Review the list again."));
    }
    let targets = rows
        .iter()
        .filter(|v| v["current"] != true)
        .map(id)
        .collect::<Vec<_>>();
    sqlx::query("DELETE FROM sessions WHERE account=$1 AND digest<>$2 AND id=ANY($3::int[])")
        .bind(uid)
        .bind(session)
        .bind(targets)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Players {
    active_playbacks: i32,
    last_playback_id: i32,
}
async fn stop(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(device): Path<i32>,
    Body(data): Body<Players>,
) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    stop_for(&app, uid, device, data, None).await
}
async fn member_stop(
    State(app): State<Shared>,
    h: HeaderMap,
    Path((uid, device)): Path<(i32, i32)>,
    Body(data): Body<Players>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    stop_for(&app, uid, device, data, Some(actor)).await
}
async fn stop_for(
    app: &Shared,
    uid: i32,
    device: i32,
    data: Players,
    actor: Option<i32>,
) -> ApiResult {
    if uid < 1 || device < 1 || data.active_playbacks < 1 || data.last_playback_id < 1 {
        return Err(INVALID);
    }
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT s.id FROM sessions s JOIN accounts a ON s.account=a.id WHERE s.id=$1 AND s.account=$2 AND s.expires>now() AND NOT a.disabled AND ($3 OR NOT a.admin) FOR UPDATE OF s").bind(device).bind(uid).bind(actor.is_none()).fetch_optional(&mut *tx).await?.ok_or(GONE)?;
    let (count,last)=sqlx::query_as::<_,(i32,Option<i32>)>("WITH removed AS (DELETE FROM playbacks WHERE device=$1 AND NOT paused AND expires>statement_timestamp() RETURNING id) SELECT count(*)::int,max(id) FROM removed").bind(device).fetch_one(&mut *tx).await?;
    if count != data.active_playbacks || last != Some(data.last_playback_id) {
        return Err(Error(
            409,
            "Playback changed. Reload devices before stopping playback.",
        ));
    }
    if let Some(actor) = actor {
        audit(
            &mut tx,
            actor,
            &json!({"action":"playback_stopped","device":device,"count":count}).to_string(),
            uid,
            None,
        )
        .await?
    }
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
fn valid_version(value: &Value) -> bool {
    static VERSION: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
        regex::Regex::new(r"^[0-9]+\.[0-9]+\.[0-9]+(-beta\.[0-9]+)?$").unwrap()
    });
    value
        .as_str()
        .is_some_and(|s| s.len() <= 48 && VERSION.is_match(s))
}
fn number(v: &Value) -> bool {
    v.as_i64().is_some_and(|n| (1..=2147483647).contains(&n))
}
async fn report(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(mut client): Body<Value>,
) -> ApiResult {
    let uid = id(&current(&app, &h).await?);
    if !valid_version(&client["version"]) {
        return Err(INVALID);
    }
    let obj = client.as_object_mut().ok_or(INVALID)?;
    let ack = match obj.remove("acknowledge") {
        Some(v) => {
            let raw = v.as_str().ok_or(INVALID)?;
            let uuid = uuid::Uuid::parse_str(raw).map_err(|_| INVALID)?;
            if uuid.to_string() != raw {
                return Err(INVALID);
            }
            Some(uuid)
        }
        None => None,
    };
    let web = client["platform"] == "web";
    if web {
        if ack.is_some() || client.as_object().unwrap().len() != 2 {
            return Err(INVALID);
        }
    } else {
        let latest = &client["latest"];
        if client["platform"] != "android"
            || !number(&client["build"])
            || !number(&client["protocol"])
            || client.as_object().unwrap().len() != 7
            || !client.as_object().unwrap().contains_key("latest")
            || !client.as_object().unwrap().contains_key("checkedAt")
            || !(latest.is_null()
                || latest.as_object().is_some_and(|o| {
                    o.len() == 2 && valid_version(&latest["version"]) && number(&latest["build"])
                }))
            || !(client["checkedAt"].is_null()
                || client["checkedAt"]
                    .as_u64()
                    .is_some_and(|v| v <= 9007199254740991))
            || !matches!(
                client["result"].as_str(),
                Some(
                    "unknown"
                        | "checked"
                        | "check-failed"
                        | "download-failed"
                        | "install-failed"
                        | "cancelled"
                        | "installed"
                )
            )
        {
            return Err(INVALID);
        }
        if header(&h, "x-nuvora-client")
            != Some(format!("android/{}/{}", client["build"], client["protocol"]).as_str())
        {
            return Err(Error(400, "Mismatched client build"));
        }
    }
    let clear = web
        || client["latest"]["build"]
            .as_i64()
            .is_some_and(|build| Some(build) <= client["build"].as_i64());
    let reminder=sqlx::query_scalar::<_,Option<String>>("UPDATE sessions SET client=$1,reported=now(),reminder=CASE WHEN reminder=$2 OR $3 THEN NULL ELSE reminder END WHERE digest=$4 AND account=$5 AND expires>now() AND access_expires>now() RETURNING reminder::text")
        .bind(client).bind(ack).bind(clear).bind(access(&h)).bind(uid).fetch_optional(&app.db).await?.ok_or(SIGN_IN)?;
    Ok(Json(json!({"reminder":reminder})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Selection {
    devices: Vec<i32>,
}
async fn remind(
    State(app): State<Shared>,
    h: HeaderMap,
    Body(mut data): Body<Selection>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if !(1..=200).contains(&data.devices.len()) || data.devices.iter().any(|v| *v < 1) {
        return Err(INVALID);
    }
    data.devices.sort_unstable();
    data.devices.dedup();
    let mut tx = app.db.begin().await?;
    let rows=sqlx::query_as::<_,(i32,i32,Option<Value>,bool)>("SELECT id,account,client,reminder IS NULL FROM sessions WHERE id=ANY($1::int[]) AND expires>now() ORDER BY id FOR UPDATE")
        .bind(&data.devices).fetch_all(&mut *tx).await?;
    let stale = || Error(409, "Device status changed. Refresh and try again.");
    if rows.len() != data.devices.len() {
        return Err(stale());
    }
    for (device, account, client, available) in rows {
        let v = client.ok_or_else(stale)?;
        let build = v["build"].as_i64().unwrap_or(0);
        if !available
            || v["platform"] != "android"
            || v["protocol"] != 4
            || build < 4
            || v["latest"]["build"].as_i64().unwrap_or(0) <= build
        {
            return Err(stale());
        }
        sqlx::query("UPDATE sessions SET reminder=$1 WHERE id=$2")
            .bind(uuid::Uuid::new_v4())
            .bind(device)
            .execute(&mut *tx)
            .await?;
        audit(
            &mut tx,
            actor,
            &json!({"action":"update_reminder","device":device}).to_string(),
            account,
            None,
        )
        .await?;
    }
    tx.commit().await?;
    Ok(Json(json!({"queued":data.devices.len()})).into_response())
}
