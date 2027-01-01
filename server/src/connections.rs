use crate::{
    Shared,
    accounts::audit,
    api::*,
    auth::{admin, id as account_id, scoped},
    security::matches,
};
use axum::{
    Json,
    extract::{DefaultBodyLimit, MatchedPath, Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use chrono::{DateTime, Datelike, Timelike, Utc};
use nuvora_providers::{endpoint, metadata, normalize, playlist, proxy_only};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;

pub fn register(r: &mut Routes) {
    for base in ["/api/connections", "/api/admin/connections"] {
        r.add(base, "get", get(list));
        r.add(
            base,
            "post",
            post(create).layer(DefaultBodyLimit::max(524288)),
        );
        let path = format!("{base}/{{id}}");
        r.add(
            &path,
            "put",
            put(update).layer(DefaultBodyLimit::max(524288)),
        );
        r.add(&path, "delete", delete(remove));
    }
    r.add("/api/admin/connections/{id}/reveal", "post", post(reveal));
    r.add("/api/connections/{id}/enabled", "put", put(enabled));
    r.add("/api/admin/setting-sources", "get", get(options));
}
pub const UNAVAILABLE: Error = Error(404, "Connection unavailable");
const CHECK: Error = Error(400, "Check the name, address and routing options");
const ADDRESS: Error = Error(
    400,
    "Check the provider and guide addresses. SMB requires administrator LAN approval.",
);

pub(crate) fn schedule_version(headers: &HeaderMap) -> u8 {
    match headers
        .get("X-Nuvora-Schedules")
        .and_then(|v| v.to_str().ok())
    {
        Some("4") => 4,
        Some("3") => 3,
        Some("2") => 2,
        _ => 1,
    }
}
pub(crate) fn required(plan: &Value) -> u8 {
    if plan.get("rules").is_some() {
        4
    } else if plan["cron"]
        .as_str()
        .is_some_and(|s| !nuvora_core::cron::simple(s))
    {
        3
    } else if plan.get("slots").is_some() || plan.get("intervalMinutes").is_some() {
        2
    } else {
        1
    }
}
pub(crate) fn unsupported(row: &Value, version: u8) -> bool {
    required(&row["schedule"]) > version || required(&row["guideSchedule"]) > version
}
async fn guard_schedule(tx: &mut PgConnection, id: i32, version: u8) -> ApiResult<()> {
    if version < 4 {
        let old:Value=sqlx::query_scalar("SELECT jsonb_build_object('schedule',refresh_schedule,'guideSchedule',guide_schedule) FROM connections WHERE id=$1").bind(id).fetch_one(tx).await?;
        if unsupported(&old, version) {
            return Err(Error(
                409,
                "Update the client to edit this refresh schedule",
            ));
        }
    }
    Ok(())
}
// Old devices interpret the numeric marker as a repeating hourly refresh.
pub(crate) fn legacy(row: &mut Value, sync: bool, version: u8) {
    for (key, hours) in [
        ("schedule", if sync { "playlist" } else { "hours" }),
        ("guideSchedule", if sync { "guide" } else { "guideHours" }),
    ] {
        if required(&row[key]) > version {
            if sync {
                row.as_object_mut().unwrap().remove(key);
            } else {
                row[key] = Value::Null;
            }
            row[hours] = json!(0);
        }
    }
}

async fn list(State(app): State<Shared>, h: HeaderMap, path: MatchedPath) -> ApiResult {
    let version = schedule_version(&h);
    if path.as_str().starts_with("/api/admin/") {
        admin(&app, &h).await?;
        let mut rows = sqlx::query_scalar::<_, Value>(concat!(
            "SELECT row_to_json(t) FROM (",
            include_str!("sql/connection-admin.sql"),
            ") t"
        ))
        .fetch_all(&app.db)
        .await?;
        if version < 4 {
            for row in &mut rows {
                legacy(row, false, version);
            }
        }
        return Ok(Json(rows).into_response());
    }
    let owner = scoped(&app, &h).await?.0;
    let mut rows = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/connection-list.sql"),
        ") t"
    ))
    .bind(owner)
    .fetch_all(&app.db)
    .await?;
    if version < 4 {
        for row in &mut rows {
            if version < 2 {
                for key in ["libraryDue", "guideDue", "finishedAt"] {
                    row.as_object_mut().unwrap().remove(key);
                }
            }
            legacy(row, false, version);
        }
    }
    Ok(Json(json!({"items":rows})).into_response())
}
#[derive(Deserialize)]
struct Filter {
    profile: Option<i32>,
}
async fn options(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Filter>) -> ApiResult {
    admin(&app, &h).await?;
    if q.profile.is_some_and(|n| n <= 0) {
        return Err(UNAVAILABLE);
    }
    let rows = sqlx::query_as::<_, (i32, String, String, String, i32, Value)>(include_str!(
        "sql/connection-options.sql"
    ))
    .bind(q.profile)
    .fetch_all(&app.db)
    .await?;
    let mut items = vec![];
    for (id, kind, label, mode, parts, disabled) in rows {
        let k = kind.as_str();
        if metadata(k) {
            items.push(json!({"label":label,"metadata":format!("managed:{id}")}));
        } else if k == "addon" {
            items.push(json!({"label":label,"addon":id,"disabled":disabled}));
        } else {
            if playlist(k) && parts & 6 == 0 {
                continue;
            }
            let origin = match k {
                "stalker" | "xtream" | "m3u" => "PLAYLIST",
                "debrid" | "premiumize" | "alldebrid" | "torbox" => "CLOUD",
                "smb" | "webdav" => "FOLDER",
                _ => "SERVER",
            };
            let prefix = if mode == "direct" {
                "direct"
            } else {
                "connection"
            };
            items.push(json!({"label":label,"order":format!("{origin}:{prefix}-{id}")}));
        }
    }
    if let Some(profile) = q.profile {
        let lists=sqlx::query_as::<_,(i32,String)>("SELECT id,name FROM playlists WHERE owner=$1 AND enabled AND connection IS NULL ORDER BY id").bind(profile).fetch_all(&app.db).await?;
        for (id, name) in lists {
            items.push(json!({"label":name,"order":format!("PLAYLIST:playlist-{id}")}))
        }
    }
    Ok(Json(items).into_response())
}
async fn create(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Body(data): Body<Value>,
) -> ApiResult {
    save(
        &app,
        &h,
        path.as_str().starts_with("/api/admin/"),
        None,
        data,
    )
    .await
}
async fn update(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Path(id): Path<i32>,
    Body(data): Body<Value>,
) -> ApiResult {
    if id <= 0 {
        return Err(CHECK);
    }
    if data["scheduleOnly"] == true
        && schedule_version(&h) >= 2
        && path.as_str() == "/api/connections/{id}"
    {
        return update_schedule(&app, &h, id, data).await;
    }
    save(
        &app,
        &h,
        path.as_str().starts_with("/api/admin/"),
        Some(id),
        data,
    )
    .await
}
// A personal schedule edit must not replace credentials, detach players,
// or make the current catalog look like it has never been refreshed.
async fn update_schedule(app: &Shared, h: &HeaderMap, id: i32, data: Value) -> ApiResult {
    let (actor, profile) = actor(app, h, false).await?;
    let mut tx = app.db.begin().await?;
    let (revision,kind,cipher,refreshed,guided)=sqlx::query_as::<_,(i32,String,String,Option<DateTime<Utc>>,Option<DateTime<Utc>>)>(
        "SELECT revision,kind,secret,refreshed,guided FROM connections
         WHERE id=$1 AND owner=$2 AND mode='full' AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE")
        .bind(id).bind(profile).fetch_optional(&mut *tx).await?.ok_or(UNAVAILABLE)?;
    if data["revision"] != revision {
        return Err(Error(409, "Reload connection before editing"));
    }
    if metadata(&kind)
        || kind == "addon"
        || !data.as_object().ok_or(CHECK)?.keys().all(|k| {
            matches!(
                k.as_str(),
                "scheduleOnly" | "revision" | "hours" | "guideHours" | "schedule" | "guideSchedule"
            )
        })
    {
        return Err(CHECK);
    }
    guard_schedule(&mut tx, id, schedule_version(h)).await?;
    let pair = |hours: &str, key: &str, last: Option<DateTime<Utc>>| {
        let n = data[hours]
            .as_i64()
            .filter(|v| (0..=24).contains(v))
            .ok_or(CHECK)? as i32;
        let plan = data.get(key).filter(|v| !v.is_null());
        if plan.is_some_and(|p| n == 0 || !nuvora_core::sync::schedule(p)) {
            return Err(CHECK);
        }
        let now = Utc::now();
        let base = if plan.is_some_and(|p| p.get("intervalMinutes").is_some()) {
            last.unwrap_or(now)
        } else {
            now
        };
        Ok((n, plan, after(plan, base)?))
    };
    let (hours, plan, next) = pair("hours", "schedule", refreshed)?;
    let (guide_hours, guide, guide_next) = pair("guideHours", "guideSchedule", guided)?;
    if guide_hours > 0 && kind != "xtream" && decrypt(app, &cipher)?.get("guide").is_none() {
        return Err(CHECK);
    }
    sqlx::query("UPDATE connections SET hours=$2,refresh_schedule=$3,guide_hours=$4,guide_schedule=$5,
      refresh_due=CASE WHEN hours=$2 AND refresh_schedule IS NOT DISTINCT FROM $3 THEN refresh_due ELSE $6 END,
      guide_due=CASE WHEN guide_hours=$4 AND guide_schedule IS NOT DISTINCT FROM $5 THEN guide_due ELSE $7 END,
      catalog_revision=coalesce(catalog_revision,revision),revision=revision+1 WHERE id=$1")
        .bind(id).bind(hours).bind(plan).bind(guide_hours).bind(guide).bind(next).bind(guide_next)
        .execute(&mut *tx).await?;
    audit(&mut tx, actor, "connection_changed", actor, Some(id)).await?;
    tx.commit().await?;
    Ok(Json(json!({"id":id,"revision":revision+1})).into_response())
}

pub fn due(plan: Option<&Value>) -> ApiResult<Option<DateTime<Utc>>> {
    after(plan, Utc::now())
}
pub fn after(plan: Option<&Value>, now: DateTime<Utc>) -> ApiResult<Option<DateTime<Utc>>> {
    let Some(plan) = plan else { return Ok(None) };
    if let Some(minutes) = plan["intervalMinutes"].as_i64() {
        return Ok(Some(now + chrono::Duration::minutes(minutes)));
    }
    let zone = plan["zone"]
        .as_str()
        .and_then(|v| v.parse::<chrono_tz::Tz>().ok())
        .ok_or(CHECK)?;
    if let Some(times) = nuvora_core::sync::week_minutes(plan) {
        let first = *times.first().ok_or(CHECK)?;
        let mut time = DateTime::from_timestamp(now.timestamp() / 60 * 60 + 60, 0).ok_or(CHECK)?;
        for _ in 0..48 * 16 {
            let at = time.with_timezone(&zone);
            let current = at.weekday().num_days_from_sunday() * 1440 + at.hour() * 60 + at.minute();
            let next = times
                .get(times.partition_point(|m| *m < current))
                .copied()
                .unwrap_or(first + 10080);
            if next == current {
                return Ok(Some(time));
            }
            time += chrono::Duration::minutes((next - current).min(30 - current % 30).into());
        }
        return Err(CHECK);
    }
    if let Some(rules) = plan["rules"].as_array() {
        // Select the earliest instant. Overlapping rules produce one job.
        let mut earliest = None;
        for expression in rules {
            let next = next_cron(expression, zone, now)?;
            if earliest.is_none_or(|old| next < old) {
                earliest = Some(next);
            }
        }
        return earliest.map(Some).ok_or(CHECK);
    }
    next_cron(&plan["cron"], zone, now).map(Some)
}

fn next_cron(
    expression: &Value,
    zone: chrono_tz::Tz,
    now: DateTime<Utc>,
) -> ApiResult<DateTime<Utc>> {
    let rule = nuvora_core::cron::Cron::parse(expression.as_str().ok_or(CHECK)?).ok_or(CHECK)?;
    let first = DateTime::from_timestamp(now.timestamp() / 60 * 60 + 60, 0).ok_or(CHECK)?;
    let mut day = first.with_timezone(&zone).date_naive();
    // Two 28-year calendar cycles cover the longest leap-day/weekday gap
    // (40 years at a century). Do not search centuries beyond zone transitions.
    for _ in 0..=56 * 366 {
        if rule.date(day.month(), day.day(), day.weekday().num_days_from_sunday()) {
            // Compare absolute instants from both sides of a repeated hour.
            let midnight = day.and_hms_opt(0, 0, 0).ok_or(CHECK)?.and_utc();
            let mut time = first.max(midnight - chrono::Duration::hours(14));
            let end = midnight + chrono::Duration::hours(38);
            while time < end {
                let at = time.with_timezone(&zone);
                let step = 30 - at.minute() % 30;
                if at.date_naive() == day {
                    for i in 0..step {
                        if rule.time(at.hour(), at.minute() + i) {
                            return Ok(time + chrono::Duration::minutes(i.into()));
                        }
                    }
                }
                time += chrono::Duration::minutes(step.into());
            }
        }
        day = day.succ_opt().ok_or(CHECK)?;
    }
    Err(CHECK)
}
pub fn decrypt(app: &Shared, cipher: &str) -> ApiResult<Value> {
    serde_json::from_str(&app.vault.open(cipher)?).map_err(|_| INTERNAL)
}
async fn actor(app: &Shared, h: &HeaderMap, global: bool) -> ApiResult<(i32, Option<i32>)> {
    if global {
        return Ok((admin(app, h).await?, None));
    }
    let (profile, user) = scoped(app, h).await?;
    if user["canImport"] != true {
        return Err(Error(403, "Profile-only connections require full proxy"));
    }
    Ok((account_id(&user), Some(profile)))
}
async fn save(
    app: &Shared,
    h: &HeaderMap,
    global: bool,
    id: Option<i32>,
    mut v: Value,
) -> ApiResult {
    let (actor, personal) = actor(app, h, global).await?;
    if !normalize(&mut v) {
        return Err(CHECK);
    }
    let kind = v["kind"].as_str().ok_or(CHECK)?;
    let mode = v["mode"].as_str().ok_or(CHECK)?;
    let all = v["allProfiles"] == true;
    let members = v["profiles"].as_array().ok_or(CHECK)?;
    let expose = v["expose"] == true;
    let lan = v["lan"] == true;
    if !global && (lan || expose || all || !members.is_empty() || mode != "full") {
        return Err(Error(403, "Profile-only connections require full proxy"));
    }
    if proxy_only(kind) && mode != "full" {
        return Err(Error(400, "This provider requires Full proxy"));
    }
    if mode != "full" && !expose {
        return Err(Error(400, "Approve direct credential exposure first"));
    }
    let mut data = v["endpoint"].clone();
    if matches!(kind, "emby" | "jellyfin")
        && data["password"].as_str().is_some_and(|s| !s.is_empty())
        && data["key"].as_str().is_none_or(str::is_empty)
    {
        endpoint(kind, mode, &data).map_err(|m| Error(400, m))?;
        let service = nuvora_providers::transport::Provider {
            media: None,
            kind: kind.into(),
            lan,
            endpoint: data,
        };
        data=service.login(&uuid::Uuid::new_v4().simple().to_string()).await.map_err(|_|Error(400,"Could not sign in. Check the server address, username, password and network access."))?;
        if self::actor(app, h, global).await? != (actor, personal) {
            return Err(UNAVAILABLE);
        }
    }
    if let Some(ticket) = v["plexSelection"].as_str() {
        if kind != "plex" || !data.is_null() {
            return Err(Error(400, "Choose one Plex sign-in method"));
        }
        data = crate::plex::selection(app, h, global, personal.unwrap_or(actor), ticket)?;
    }
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE")
        .execute(&mut *tx)
        .await?;

    let mut owner = personal;
    let mut old_parts = None;
    let mut same_source = false;
    if let Some(id) = id {
        let (previous,revision,service,cipher,parts)=sqlx::query_as::<_,(Option<i32>,i32,String,String,i32)>("SELECT owner,revision,kind,secret,parts FROM connections WHERE id=$1 AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE")
            .bind(id).fetch_optional(&mut *tx).await?.ok_or(UNAVAILABLE)?;
        if !global && previous != personal {
            return Err(UNAVAILABLE);
        }
        if v["revision"] != revision || kind != service {
            return Err(Error(409, "Reload connection before editing"));
        }
        guard_schedule(&mut tx, id, schedule_version(h)).await?;
        owner = previous;
        old_parts = Some(parts);
        let old = decrypt(app, &cipher)?;
        same_source = data.is_null() || data == old;
        if data.is_null() {
            data = old;
        }
    }
    if data.is_null() {
        return Err(Error(400, "Enter a provider address"));
    }
    endpoint(kind, mode, &data).map_err(|m| Error(400, m))?;
    if kind == "smb" && (!global || !lan) {
        return Err(ADDRESS);
    }
    if matches!(kind, "jellyfin" | "emby") && v.get("endpoint").is_some() {
        if data["key"].as_str().is_none_or(str::is_empty) {
            return Err(Error(
                400,
                "Could not sign in. Check the server address, username, password and network access.",
            ));
        }
        if let Some(obj) = data.as_object_mut() {
            obj.remove("password");
        }
    }
    if all && owner.is_some() {
        return Err(Error(400, "Profile-only connections cannot be shared"));
    }
    let progress = v["providerProgress"] == true;
    if progress && (owner.is_none() || !matches!(kind, "jellyfin" | "emby" | "plex")) {
        return Err(Error(
            400,
            "Progress sharing requires a profile-only media server",
        ));
    }
    let mut selected = if let Some(owner) = owner {
        vec![owner]
    } else {
        members
            .iter()
            .map(|n| n.as_i64().and_then(|n| i32::try_from(n).ok()).ok_or(CHECK))
            .collect::<ApiResult<Vec<_>>>()?
    };
    selected.sort_unstable();
    selected.dedup();
    let profiles = sqlx::query_scalar::<_, i32>(
        "SELECT id FROM profiles WHERE $1 OR id=ANY($2::int[]) ORDER BY id",
    )
    .bind(all)
    .bind(&selected)
    .fetch_all(&mut *tx)
    .await?;
    if !all && profiles != selected {
        return Err(Error(400, "Unknown profile"));
    }
    let hours = if kind != "addon" && !metadata(kind) {
        v["hours"].as_i64().ok_or(CHECK)? as i32
    } else {
        0
    };
    let guide_hours = if kind == "xtream" || data.get("guide").is_some() {
        v["guideHours"].as_i64().ok_or(CHECK)? as i32
    } else {
        0
    };
    let plan = v.get("schedule").filter(|val| hours > 0 && !val.is_null());
    let guide = v
        .get("guideSchedule")
        .filter(|val| guide_hours > 0 && !val.is_null());
    let parts = if matches!(kind, "xtream" | "m3u") {
        v["parts"].as_i64().ok_or(CHECK)? as i32
    } else {
        15
    };
    let capacity = if kind == "stalker" {
        Some(1)
    } else if metadata(kind) {
        None
    } else {
        v["capacity"].as_i64().map(|n| n as i32)
    };
    let label = v["label"].as_str().ok_or(CHECK)?;
    let sql = if id.is_some() {
        include_str!("sql/connection-update.sql")
    } else {
        include_str!("sql/connection-create.sql")
    };
    let mut query = sqlx::query_as::<_, (i32, i32)>(sql)
        .bind(label)
        .bind(kind)
        .bind(app.vault.seal(&data.to_string())?)
        .bind(mode)
        .bind(mode != "full" && expose)
        .bind(lan)
        .bind(capacity)
        .bind(owner)
        .bind(hours)
        .bind(guide_hours)
        .bind(all)
        .bind(parts)
        .bind(progress)
        .bind(plan)
        .bind(guide)
        .bind(due(plan)?)
        .bind(due(guide)?);
    if let Some(id) = id {
        query = query.bind(id).bind(same_source)
    }
    let (id, revision) = query.fetch_one(&mut *tx).await?;
    if kind == "addon"
        && let Some(filters) = v.get("addonDisabled")
    {
        sqlx::query("UPDATE connections SET addon_disabled=$2::jsonb WHERE id=$1")
            .bind(id)
            .bind(filters)
            .execute(&mut *tx)
            .await?;
    }
    sqlx::query("DELETE FROM playbacks WHERE connection=$1")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    detach(
        &mut tx,
        id,
        if mode == "direct" || old_parts.is_some_and(|n| n != parts) {
            &[]
        } else {
            &profiles
        },
    )
    .await?;
    sqlx::query("UPDATE playlists SET name=$2 WHERE connection=$1 AND name<>$2")
        .bind(id)
        .bind(label)
        .execute(&mut *tx)
        .await?;
    sqlx::query(
        "DELETE FROM profile_connections WHERE connection=$1 AND NOT(profile=ANY($2::int[]))",
    )
    .bind(id)
    .bind(&profiles)
    .execute(&mut *tx)
    .await?;
    sqlx::query("INSERT INTO profile_connections(profile,connection) SELECT unnest($1::int[]), $2 ON CONFLICT DO NOTHING").bind(&profiles).bind(id).execute(&mut *tx).await?;
    crate::managed::storage::assign_profiles(app, &mut tx, id).await?;
    visibility(&mut tx, id).await?;
    audit(&mut tx, actor, "connection_changed", actor, Some(id)).await?;
    tx.commit().await?;
    Ok(Json(json!({"id":id,"revision":revision})).into_response())
}

async fn detach(conn: &mut PgConnection, id: i32, keep: &[i32]) -> ApiResult<()> {
    let ids = sqlx::query_scalar::<_, i32>(
        "SELECT id FROM playlists WHERE connection=$1 AND NOT(owner=ANY($2::int[])) FOR UPDATE",
    )
    .bind(id)
    .bind(keep)
    .fetch_all(&mut *conn)
    .await?;
    if ids.is_empty() {
        return Ok(());
    }
    let old=sqlx::query_scalar::<_,i32>("SELECT i.media FROM playlist_items i JOIN media m ON m.id=i.media WHERE i.playlist=ANY($1::int[]) AND (m.favorite OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL) FOR UPDATE OF m")
        .bind(&ids).fetch_all(&mut *conn).await?;
    sqlx::query(include_str!("sql/connection-retain.sql"))
        .bind(old)
        .execute(&mut *conn)
        .await?;
    sqlx::query("DELETE FROM media m WHERE m.id IN(SELECT media FROM playlist_items WHERE playlist=ANY($1::int[]))
        AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.media=m.id AND NOT(i.playlist=ANY($1::int[])))").bind(&ids).execute(&mut *conn).await?;
    sqlx::query("DELETE FROM playlists WHERE id=ANY($1::int[])")
        .bind(ids)
        .execute(conn)
        .await?;
    Ok(())
}
async fn visibility(conn: &mut PgConnection, id: i32) -> ApiResult<()> {
    let changed = sqlx::query_scalar::<_,i32>("UPDATE playlists p SET enabled=x.enabled
        FROM profile_connections x WHERE p.connection=$1 AND x.connection=p.connection AND x.profile=p.owner
        AND p.enabled IS DISTINCT FROM x.enabled RETURNING p.id").bind(id).fetch_all(&mut *conn).await?;
    if !changed.is_empty() {
        sqlx::query(include_str!("sql/connection-visibility.sql"))
            .bind(changed)
            .execute(conn)
            .await?;
    }
    Ok(())
}
#[derive(Deserialize)]
struct Enabled {
    enabled: bool,
}
async fn enabled(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Enabled>,
) -> ApiResult {
    let (profile, user) = scoped(&app, &h).await?;
    if user["canEdit"] != true {
        return Err(Error(403, "Profile settings are locked"));
    }
    let mut tx = app.db.begin().await?;
    sqlx::query(
        "UPDATE profile_connections SET enabled=$3 WHERE profile=$1 AND connection=$2 RETURNING 1",
    )
    .bind(profile)
    .bind(id)
    .bind(q.enabled)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(UNAVAILABLE)?;
    visibility(&mut tx, id).await?;
    if !q.enabled {
        sqlx::query("DELETE FROM playbacks WHERE connection=$1 AND device IN(SELECT id FROM sessions WHERE profile=$2)").bind(id).bind(profile).execute(&mut *tx).await?;
    }
    tx.commit().await?;
    Ok(Json(json!({"enabled":q.enabled})).into_response())
}
#[derive(Deserialize)]
struct Revision {
    revision: i32,
}
async fn remove(
    State(app): State<Shared>,
    path: MatchedPath,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Revision>,
) -> ApiResult {
    if q.revision < 1 {
        return Err(Error(400, "Review the connection before deleting it"));
    }
    let global = path.as_str().starts_with("/api/admin/");
    let (actor, profile) = actor(&app, &h, global).await.map_err(|e| {
        if !global && e.0 == 403 {
            UNAVAILABLE
        } else {
            e
        }
    })?;
    let mut tx = app.db.begin().await?;
    let owner=sqlx::query_scalar::<_,Option<i32>>("SELECT owner FROM connections WHERE id=$1 AND revision=$2 AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE")
        .bind(id).bind(q.revision).fetch_optional(&mut *tx).await?.ok_or(UNAVAILABLE)?;
    if !global && owner != profile {
        return Err(UNAVAILABLE);
    }
    sqlx::query("DELETE FROM playbacks WHERE connection=$1")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    detach(&mut tx, id, &[]).await?;
    sqlx::query("DELETE FROM connections WHERE id=$1")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    audit(&mut tx, actor, "connection_removed", actor, Some(id)).await?;
    tx.commit().await?;
    Ok(Json(json!({"removed":true})).into_response())
}
async fn reveal(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(v): Body<Value>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    let denied = || Error(403, "Confirm administrator password");
    let password = v["password"]
        .as_str()
        .filter(|s| s.encode_utf16().count() <= 256)
        .ok_or_else(denied)?;
    let hash =
        sqlx::query_scalar::<_, String>("SELECT password FROM accounts WHERE id=$1 AND admin")
            .bind(actor)
            .fetch_optional(&app.db)
            .await?
            .ok_or_else(denied)?;
    if !matches(password, &hash).await? {
        return Err(denied());
    }
    let mut tx = app.db.begin().await?;
    let cipher=sqlx::query_scalar::<_,String>("SELECT c.secret FROM connections c JOIN accounts a ON a.id=$2 JOIN sessions s ON s.account=a.id
        WHERE c.id=$1 AND a.admin AND NOT a.disabled AND a.password=$3 AND s.digest=$4 AND s.access_expires>now() AND s.expires>now()")
        .bind(id).bind(actor).bind(hash).bind(crate::auth::access(&h)).fetch_optional(&mut *tx).await?.ok_or(UNAVAILABLE)?;
    let data = decrypt(&app, &cipher)?;
    audit(&mut tx, actor, "connection_reveal", actor, Some(id)).await?;
    tx.commit().await?;
    Ok(Json(data).into_response())
}

#[test]
fn fractional_dst_preserves_the_next_matching_minute() {
    for (cron, from, expected) in [
        ("45 2 * * *", "2026-10-03T15:15:00Z", "2026-10-03T15:45:00Z"),
        ("45 1 * * *", "2026-04-04T14:45:00Z", "2026-04-04T15:15:00Z"),
    ] {
        let plan = json!({"cron":cron,"zone":"Australia/Lord_Howe"});
        assert_eq!(
            after(Some(&plan), from.parse().unwrap()).unwrap(),
            Some(expected.parse().unwrap())
        );
    }
}

#[test]
fn weekly_times_cover_fractional_dst_and_interval_limits() {
    for (minute, from, expected) in [
        (165, "2026-10-03T15:15:00Z", "2026-10-03T15:45:00Z"),
        (105, "2026-04-04T14:45:00Z", "2026-04-04T15:15:00Z"),
    ] {
        let plan = json!({"zone":"Australia/Lord_Howe","slots":[{"days":[0,1],"minute":minute}]});
        assert!(nuvora_core::sync::schedule(&plan));
        assert_eq!(
            after(Some(&plan), from.parse().unwrap()).unwrap(),
            Some(expected.parse().unwrap())
        );
    }
    for n in [14, 15, 43200, 43201] {
        assert_eq!(
            nuvora_core::sync::schedule(&json!({"intervalMinutes":n})),
            (15..=43200).contains(&n)
        );
    }
    assert!(!nuvora_core::sync::schedule(
        &json!({"zone":"UTC","slots":[{"days":[6],"minute":1439},{"days":[0],"minute":2}]})
    ));
}

#[test]
fn cron_handles_calendar_steps_names_and_folds() {
    for (expr, zone, from, to) in [
        (
            "*/10 8-18/2 * JAN,MAR MON-FRI",
            "UTC",
            "2027-01-01T08:50:00Z",
            "2027-01-01T10:00:00Z",
        ),
        (
            "0 0 29 FEB */7",
            "UTC",
            "2032-03-01T00:00:00Z",
            "2060-02-29T00:00:00Z",
        ),
        (
            "0 0 29 2 *",
            "UTC",
            "2096-03-01T00:00:00Z",
            "2104-02-29T00:00:00Z",
        ),
        (
            "30 2 * * SUN",
            "Europe/Oslo",
            "2026-10-25T00:30:00Z",
            "2026-10-25T01:30:00Z",
        ),
        (
            "30 2 * * Sun",
            "Europe/Oslo",
            "2026-03-28T00:00:00Z",
            "2026-04-05T00:30:00Z",
        ),
        (
            "@monthly",
            "Asia/Kathmandu",
            "2027-01-14T00:00:00Z",
            "2027-01-31T18:15:00Z",
        ),
        (
            "* * * * *",
            "UTC",
            "2027-01-01T23:59:42Z",
            "2027-01-02T00:00:00Z",
        ),
    ] {
        let plan = json!({"cron":expr,"zone":zone});
        assert!(nuvora_core::sync::schedule(&plan));
        assert_eq!(
            after(Some(&plan), from.parse().unwrap()).unwrap(),
            Some(to.parse().unwrap())
        );
    }
}

#[test]
fn overlapping_rules_fire_once_and_keep_weekend_times_separate() {
    let plan = json!({"zone":"UTC","rules":["15 7 * * MON-FRI","15 7 * * FRI","30 9 * * SAT,SUN"]});
    assert!(nuvora_core::sync::schedule(&plan));
    let friday = after(Some(&plan), "2027-01-01T07:14:00Z".parse().unwrap())
        .unwrap()
        .unwrap();
    assert_eq!(
        friday,
        "2027-01-01T07:15:00Z".parse::<DateTime<Utc>>().unwrap()
    );
    assert_eq!(
        after(Some(&plan), friday).unwrap(),
        Some("2027-01-02T09:30:00Z".parse().unwrap())
    );
}
