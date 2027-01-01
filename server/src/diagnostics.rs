use crate::{Shared, api::*, auth::admin};
use axum::{
    Json,
    extract::{Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::get,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::time::{Duration, Instant};

pub fn register(r: &mut Routes) {
    r.add("/api/audit", "get", get(history));
    r.add("/api/overview", "get", get(overview));
}
pub struct Metrics {
    start: Instant,
    reading: tokio::sync::Mutex<Option<(Instant, Value)>>,
    home: std::path::PathBuf,
}
impl Metrics {
    pub fn new(home: std::path::PathBuf) -> Self {
        Self {
            start: Instant::now(),
            reading: Default::default(),
            home,
        }
    }
}
fn cpu() -> f64 {
    let t = rustix::time::clock_gettime(rustix::time::ClockId::ProcessCPUTime);
    t.tv_sec as f64 + t.tv_nsec as f64 / 1e9
}
async fn overview(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let start = Instant::now();
    let mut pending = app.metrics.reading.lock().await;
    if let Some((completed, value)) = &*pending
        && *completed >= start
    {
        return Ok(Json(value.clone()).into_response());
    }
    let begin = cpu();
    let query = sqlx::query_scalar::<_, Value>(
        r#"SELECT row_to_json(counts) FROM (WITH devices AS (
        SELECT count(DISTINCT s.account) AS signed_in,count(*) AS sessions
        FROM sessions s JOIN accounts a ON a.id=s.account
        WHERE NOT a.disabled AND s.expires>now()
      )
      SELECT pg_database_size(current_database())::float8 AS "databaseBytes",
        (SELECT count(*)::int FROM playbacks p JOIN sessions s ON p.device=s.id
          JOIN accounts a ON a.id=s.account
          WHERE NOT a.disabled AND NOT p.paused AND p.expires>now() AND s.expires>now()) AS "activePlaybacks",
        json_build_object(
          'total', (SELECT count(*) FROM accounts),
          'disabled', (SELECT count(*) FROM accounts WHERE disabled),
          'signedIn', (SELECT signed_in FROM devices),
          'devices', (SELECT sessions FROM devices)
        ) AS accounts,
        json_build_object(
          'live', coalesce(sum(entries) FILTER (WHERE kind='live'),0),
          'vod', coalesce(sum(entries) FILTER (WHERE kind='vod'),0),
          'episode', coalesce(sum(entries) FILTER (WHERE kind='episode'),0),
          'radio', coalesce(sum(entries) FILTER (WHERE kind='radio'),0)
        ) AS library, (SELECT count(*) FROM playlists WHERE generation IS NOT NULL) AS "compactAssignments"
        FROM (SELECT kind,entries FROM media_stats UNION ALL
           SELECT kind,-entries FROM catalog_retired UNION ALL
           SELECT 'vod',movies FROM catalog_generations g JOIN playlists p ON p.generation=g.id UNION ALL
           SELECT 'episode',episodes FROM catalog_generations g JOIN playlists p ON p.generation=g.id UNION ALL
           SELECT m.kind,-count(*) FROM catalog_pins k JOIN media m ON m.id=k.media GROUP BY m.kind
        ) totals) counts"#,
    );
    let (row, _) = tokio::join!(
        query.fetch_one(&app.db),
        tokio::time::sleep(Duration::from_millis(250))
    );
    let mut stats = row?;
    stats["sourceChecks"] = app.lookups.counters();
    stats["libraryImports"] = app.imports.counters();
    stats["libraryImports"]["pendingIndexes"] = json!(
        sqlx::query_scalar::<_, i64>("SELECT count(*) FROM catalog_index_jobs")
            .fetch_one(&app.db)
            .await?
    );
    stats["libraryUpgrade"]=sqlx::query_scalar::<_,Value>("SELECT json_build_object(
       'total',count(*),'completed',count(*) FILTER(WHERE state='done'),
       'running',count(*) FILTER(WHERE state='running'),'pending',count(*) FILTER(WHERE state='queued'),
       'retrying',count(*) FILTER(WHERE state='retry'),'failed',count(*) FILTER(WHERE state='failed'),
       'nextRetry',min(due) FILTER(WHERE state='retry'),
       'checkpointEntries',0,'cleanupEntries',(SELECT coalesce(sum(entries),0) FROM catalog_retired))
       FROM catalog_jobs WHERE version=$1 AND NOT requested").bind(crate::managed::upgrade::VERSION).fetch_one(&app.db).await?;
    stats["cpuPercent"] =
        json!(((cpu() - begin) * 1000.0 / start.elapsed().as_secs_f64()).round() / 10.0);
    stats["sampledAt"] =
        json!(chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Millis, true));
    stats["uptimeSeconds"] = json!(app.metrics.start.elapsed().as_secs());
    stats["memoryBytes"] = json!(
        tokio::fs::read_to_string("/proc/self/status")
            .await
            .ok()
            .and_then(|v| v.lines().find_map(|s| s
                .strip_prefix("VmRSS:")?
                .split_whitespace()
                .next()?
                .parse::<u64>()
                .ok()))
            .map(|kb| kb * 1024)
    );
    stats["storage"] = rustix::fs::statvfs(&app.metrics.home)
        .ok()
        .map(|v| json!({"totalBytes":v.f_blocks*v.f_frsize,"availableBytes":v.f_bavail*v.f_frsize}))
        .unwrap_or(Value::Null);
    *pending = Some((Instant::now(), stats.clone()));
    Ok(Json(stats).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Cursor {
    before: Option<i32>,
}
async fn history(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Cursor>) -> ApiResult {
    admin(&app, &h).await?;
    if q.before.is_some_and(|n| n <= 0) {
        return Err(INVALID);
    }
    let rows=sqlx::query_scalar::<_,Value>(r#"SELECT row_to_json(row) FROM (
       SELECT e.id,to_char(e.created AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"') AS created,e.action,coalesce(u.username,'Deleted user #'||e.removed_subject::text) AS username,
       coalesce(a.username,'Deleted user #'||e.removed_actor::text) AS actor,
       CASE WHEN e.action IN ('profile_created','profile_access','profile_changed','profile_settings','profile_removed') THEN
         coalesce((SELECT 'Profile ' || name FROM profiles WHERE id=e.resource),'Deleted profile #' || e.resource::text)
       WHEN e.action IN ('connection_changed','connection_reveal','connection_removed') THEN
         'Connection #' || e.resource::text END AS resource
       FROM audit e LEFT JOIN accounts u ON e.subject=u.id
       LEFT JOIN accounts a ON e.actor=a.id
       WHERE ($1::integer IS NULL OR e.id < $1) ORDER BY e.id DESC LIMIT 50) row"#).bind(q.before).fetch_all(&app.db).await?;
    Ok(Json(rows.into_iter().map(entry).collect::<Vec<_>>()).into_response())
}
fn entry(mut row: Value) -> Value {
    let mut target = row["username"].clone();
    let resource = row
        .as_object_mut()
        .unwrap()
        .remove("resource")
        .unwrap_or(Value::Null);
    let action = row["action"].as_str().unwrap_or_default();
    let title = match action {
        "account_removed" => "Deleted user",
        "profile_removed" => "Deleted profile",
        "backup_removed" => "Deleted backup",
        "profile_created" => "Created profile",
        "profile_changed" => "Changed profile",
        "profile_access" => "Changed profile access",
        "profile_settings" => "Changed profile settings",
        "connection_reveal" => "Revealed provider credential",
        "connection_removed" => "Removed provider connection",
        "connection_changed" => "Changed provider connection",
        "backup_restore" => "Restored a backup",
        "backup_created" => "Created a backup",
        "backup_schedule" => "Changed automatic backups",
        "sync_policy" => "Changed synchronized settings policy",
        "created" => "Created account",
        "addon_policy" => "Changed Nuvora Addons policy",
        "password_reset" => "Reset password and signed out devices",
        "owner_recovery" => "Recovered owner password",
        "ownership_transfer" => "Transferred ownership",
        "appearance_reset" => "Reset all theme choices",
        _ => "",
    };
    if !title.is_empty() {
        if let Some(name) = resource.as_str() {
            target = if action == "profile_access" {
                json!(format!("{} · {name}", target.as_str().unwrap_or("null")))
            } else {
                resource
            };
        }
        row["description"] = json!(title);
    } else if let Some((raw, label)) = details(action, &mut target) {
        row["action"] = json!(raw);
        row["description"] = json!(label);
    } else {
        row["action"] = json!("unknown");
        row["description"] = json!("Unrecognized change");
    }
    row["target"] = target;
    row
}
fn theme(v: &Value) -> Option<&'static str> {
    match v.as_str()? {
        "dark" => Some("Dark"),
        "light" => Some("Light"),
        "oled" => Some("OLED"),
        _ => None,
    }
}
fn change(v: &Value) -> Option<String> {
    let mode = v["mode"].as_str()?;
    let style = v.get("theme")?;
    Some(match (mode, style.is_null()) {
        ("lock", true) => "Release theme lock".into(),
        ("preference", true) => "Use group or server default".into(),
        ("lock", false) => format!("Lock to {}", theme(style)?),
        ("preference", false) => format!("Set account theme to {}", theme(style)?),
        _ => return None,
    })
}
// Only echo recognized historical fields. Older or unexpected data stays private.
fn details(raw: &str, target: &mut Value) -> Option<(String, String)> {
    let v: Value = serde_json::from_str(raw).ok()?;
    let o = v.as_object()?;
    let n = o.len();
    let id = |k: &str| v[k].as_i64().filter(|x| (1..=i32::MAX as i64).contains(x));
    let act = v["action"].as_str().unwrap_or("");
    let mut dest = target.clone();
    let text = if let Some(device) = id("device") {
        match (act, n) {
            ("device_revoked", 2) => format!("Revoked device #{device}"),
            ("update_reminder", 2) => format!("Sent an update reminder to device #{device}"),
            ("playback_stopped", 3) => {
                let count = id("count")?;
                format!(
                    "Stopped {count} {} on device #{device}",
                    if count == 1 { "player" } else { "players" }
                )
            }
            _ => return None,
        }
    } else if let Some(t) = id("template") {
        let label = format!("Template #{t} v{}", id("revision")?);
        if act != "applied" {
            dest = json!(label)
        }
        match (act, n) {
            ("deleted", 3) => "Deleted template".into(),
            ("applied", 5) => format!("{label} · {}", change(&v)?),
            ("created" | "updated", 5) => format!(
                "{} template · {}",
                if act == "created" {
                    "Created"
                } else {
                    "Updated"
                },
                change(&v)?
            ),
            _ => return None,
        }
    } else if let Some(t) = id("settingsTemplate") {
        if n != 3
            && !(n == 4
                && o.contains_key("group")
                && (v["group"].is_null() || id("group").is_some()))
        {
            return None;
        }
        dest = json!(format!("Settings template #{t} v{}", id("revision")?));
        match act {
            "save" => "Saved settings template",
            "delete" => "Deleted settings template",
            "preference" => "Applied profile preferences",
            "lock" => "Enforced profile settings",
            "release" => "Released profile locks",
            "reset" => "Cleared profile preferences",
            "default" => "Set inherited defaults",
            "inherit" => "Cleared inherited defaults",
            _ => return None,
        }
        .into()
    } else if let Some(g) = id("group") {
        dest = json!(format!("Appearance group #{g}"));
        match (act, n) {
            ("deleted", 2) => "Deleted group".into(),
            ("created" | "updated", 3) => format!(
                "{} group · {}",
                if act == "created" {
                    "Created"
                } else {
                    "Updated"
                },
                theme(&v["theme"])?
            ),
            _ => return None,
        }
    } else if act == "copied" && n == 4 && v["mode"] == "preference" {
        format!("Copied from member #{} · {}", id("source")?, change(&v)?)
    } else if let Some(disabled) = v["disabled"].as_bool() {
        let suffix = match (n, v["canImport"].as_bool()) {
            (1, _) => "",
            (2, Some(true)) => " · Playlist imports allowed",
            (2, Some(false)) => " · Playlist imports blocked",
            _ => return None,
        };
        format!(
            "Account {}{suffix}",
            if disabled { "disabled" } else { "enabled" }
        )
    } else if n == 1 {
        let key = o.keys().next()?;
        let val = &v[key];
        match key.as_str() {
            "deviceLimit" | "playbackLimit" => {
                let item = if key == "deviceLimit" {
                    "device"
                } else {
                    "playback"
                };
                if val.is_null() {
                    format!("Removed {item} limit")
                } else {
                    format!("Set {item} limit to {}", id(key)?)
                }
            }
            "lockedTheme" => {
                if val.is_null() {
                    "Released theme lock".into()
                } else {
                    format!("Locked theme to {}", theme(val)?)
                }
            }
            "defaultTheme" => {
                dest = json!("Server");
                format!("Set default theme to {}", theme(val)?)
            }
            "groupId" => {
                if val.is_null() {
                    "Removed group membership".into()
                } else {
                    format!("Assigned appearance group #{}", id(key)?)
                }
            }
            _ => return None,
        }
    } else {
        return None;
    };
    *target = dest;
    Some((v.to_string(), text))
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn unexpected_audit_data_is_never_returned() {
        for action in [
            "secret",
            r#"{"device":1,"action":"device_revoked","password":"secret"}"#,
            r#"{"template":1,"revision":2,"action":"applied","mode":"lock","extra":"secret"}"#,
        ] {
            let row = entry(json!({"username":"member","action":action}));
            assert_eq!(row["action"], "unknown");
            assert!(!row.to_string().contains("secret"));
        }
    }
}

mod requests;
pub use requests::{cancelled, database_error, init, measure, pool_wait, provider_error};
