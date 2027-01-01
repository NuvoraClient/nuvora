use super::*;
use anyhow::{Context, Result, ensure};
use jsonschema::Validator;
use nuvora_core::sync::{portable, schedule, uuid, valid_record};
use nuvora_providers::{endpoint, proxy_only};
use std::{collections::HashSet, sync::LazyLock};
use url::Url;

pub const TABLES: &[(&str, &str)] = &[
    (
        "playlists",
        "id name enabled quick revision handle display_position parts connection",
    ),
    (
        "media",
        "id fingerprint address content_ref title kind category provider duration visible channel_name channel_number channel_position favorite seconds completed progress_updated live_watched",
    ),
    ("channel_groups", "id name"),
    (
        "playlist_items",
        "playlist media title kind category provider duration logo archive_days archive_zone series season episode connections usable",
    ),
    ("lineup", "playlist media kind code category"),
    ("lineup_selection", "playlist kind code"),
    ("group_order", "playlist kind category position"),
    ("preferred_groups", "playlist kind category position"),
    (
        "playlist_shows",
        "playlist ref title code category poster provider",
    ),
    ("guide_settings", "playlist media channel minutes"),
    ("hidden_channels", "name media"),
    ("channel_group_members", "group_id media"),
    ("channel_logos", "media revision pixels"),
];
static SCHEMA: LazyLock<Value> =
    LazyLock::new(|| serde_json::from_str(include_str!("schema.json")).unwrap());
static MODEL: LazyLock<Validator> = LazyLock::new(|| jsonschema::validator_for(&SCHEMA).unwrap());
// Extend the frozen v1/v2 compatibility schema without changing its contract.
static CONFIG: LazyLock<Validator> = LazyLock::new(|| {
    let mut schema = SCHEMA.clone();
    let root = &mut schema["properties"];
    root["version"] = json!({"const":3});
    root["sections"]["items"]["enum"] = json!(PARTS);
    root["users"] = json!({"type":"array","items":{"type":"object","required":["username","disabled","canImport","deviceLimit","playbackLimit"],"additionalProperties":false,"properties":{
        "username":{"type":"string"},"disabled":{"type":"boolean"},"canImport":{"type":"boolean"},
        "deviceLimit":{"type":["integer","null"],"minimum":1,"maximum":2147483647},
        "playbackLimit":{"type":["integer","null"],"minimum":1,"maximum":2147483647}
    }}});
    let member = &mut root["accounts"]["items"];
    member["required"] = json!([
        "username",
        "preferred_theme",
        "locked_theme",
        "records",
        "locks",
        "personal"
    ]);
    member["properties"]
        .as_object_mut()
        .unwrap()
        .remove("tables");
    member["properties"]["personal"] = json!({"type":"array"});
    member["properties"]["createdFor"] = json!({"type":"string","minLength":1,"maxLength":64});
    member["properties"]["connections"]["items"]["required"] =
        json!(["label", "kind", "id", "identity", "enabled", "personal"]);
    // The legacy schema only knows one weekly time. service() validates the
    // current schedule formats with the same rules as live connection edits.
    for name in ["schedule", "guideSchedule"] {
        member["properties"]["connections"]["items"]["properties"][name] =
            json!({"type":["object","null"]});
    }
    let services = member["properties"]["connections"].clone();
    root["unassigned"] = services;
    Validator::new(&schema).unwrap()
});
static BULK: LazyLock<HashMap<&str, Validator>> = LazyLock::new(|| {
    let account = &SCHEMA["properties"]["accounts"]["items"]["properties"];
    ["records", "direct", "retained"]
        .into_iter()
        .map(|k| {
            let mut schema = account[k].clone();
            schema["$defs"] = SCHEMA["$defs"].clone();
            (k, jsonschema::validator_for(&schema).unwrap())
        })
        .collect()
});

pub fn category(name: &str) -> &'static str {
    if name.starts_with("pick:") || name.starts_with("collection:") {
        "lists"
    } else if name.starts_with("watch:") || name.starts_with("episode:") {
        "activity"
    } else if matches!(name, "vault" | "providers")
        || name.starts_with("refresh:")
        || name.starts_with("match:")
    {
        "providers"
    } else {
        "settings"
    }
}
pub fn allowed(name: &str, config: &Value) -> bool {
    has(config, category(name)) && (name != "vault" || config["secrets"] == true)
}
fn preferences(value: &Value) -> bool {
    value.as_object().is_none_or(|o| {
        o.iter()
            .all(|(k, v)| portable(k) && !v.is_null() && valid_record(k, v))
    })
}
fn address(raw: &str, member: &Value) -> Result<()> {
    static PORTAL: LazyLock<regex::Regex> =
        LazyLock::new(|| regex::Regex::new(r"^nuvora-portal:[a-f0-9]{32}:[0-9]{1,18}$").unwrap());
    if PORTAL.is_match(raw) {
        return Ok(());
    }
    if raw.starts_with("nuvora-cloud:") {
        return nuvora_providers::cloud::validate_address(raw);
    }
    let parsed: Value;
    let url = if raw.starts_with('{') {
        parsed = serde_json::from_str(raw)?;
        Url::parse(parsed["url"].as_str().context("Missing url")?)?
    } else {
        Url::parse(raw)?
    };
    ensure!(url.username().is_empty() && url.password().is_none());
    ensure!(
        url.scheme() == "https"
            || url.scheme() == "http"
                && array(&member["connections"]).iter().any(|c| {
                    c["endpoint"]["url"]
                        .as_str()
                        .and_then(|s| Url::parse(s).ok())
                        .is_some_and(|origin| origin.origin() == url.origin())
                })
    );
    Ok(())
}
fn service(row: &mut Value, scoped: bool, secrets: bool) -> Result<()> {
    let fields = &SCHEMA["properties"]["accounts"]["items"]["properties"]["connections"]["items"]["properties"];
    for (key, rule) in fields.as_object().unwrap() {
        if let Some(v) = rule.get("default") {
            row.as_object_mut()
                .unwrap()
                .entry(key)
                .or_insert_with(|| v.clone());
        }
    }
    ensure!(uuid(text(&row["identity"])));
    for name in ["schedule", "guideSchedule"] {
        ensure!(row[name].is_null() || schedule(&row[name]));
    }
    let kind = text(&row["kind"]);
    let mode = text(&row["mode"]);
    ensure!(row["allProfiles"] != true || (!scoped && row["personal"] != true));
    ensure!(mode == "full" || (!proxy_only(kind) && row["expose"] == true));
    ensure!(kind != "stalker" || row["capacity"] == 1);
    ensure!(
        !matches!(kind, "jellyfin" | "emby" | "plex") || row["endpoint"].get("password").is_none()
    );
    if secrets {
        ensure!(endpoint(kind, mode, &row["endpoint"]).is_ok());
    } else {
        ensure!(row.get("endpoint").is_none());
    }
    Ok(())
}
pub fn check(data: &mut Value, store: &mut stage::Store) -> Result<()> {
    let modern = data["version"] == 3;
    if modern {
        ensure!(CONFIG.is_valid(data));
        let mut names = HashSet::new();
        for user in array(&data["users"]) {
            let login = text(&user["username"]);
            ensure!(nuvora_core::valid_username(login) && names.insert(login.to_lowercase()));
        }
        ensure!(data.get("users").is_none() || has(data, "settings"));
        ensure!(data.get("unassigned").is_none() || has(data, "providers"));
        let secrets = data["secrets"] == true;
        if let Some(rows) = data.get_mut("unassigned").and_then(Value::as_array_mut) {
            for c in rows {
                ensure!(c["personal"] == false);
                service(c, false, secrets)?;
            }
        }
    } else {
        ensure!(MODEL.is_valid(data));
    }
    let mut config = data.take();
    let scoped = config["username"].is_string();
    let secrets = config["secrets"] == true;
    let library = has(&config, "library");
    if scoped {
        for field in [
            "preferences",
            "enforced",
            "settingsTemplates",
            "groups",
            "templates",
            "defaultTheme",
            "addons",
            "users",
            "unassigned",
        ] {
            ensure!(config.get(field).is_none());
        }
    }
    for group in array(&config["groups"]).iter().chain([&config]) {
        ensure!(preferences(&group["preferences"]) && preferences(&group["enforced"]));
    }
    for template in array(&config["settingsTemplates"]) {
        ensure!(
            preferences(&template["settings"])
                && template["settings"]
                    .as_object()
                    .unwrap()
                    .keys()
                    .all(|k| nuvora_core::sync::sections().flatten().any(|v| v == k))
        );
    }
    let mut members = config["accounts"].take();
    let mut names = HashSet::new();
    for (i, m) in members.as_array_mut().unwrap().iter_mut().enumerate() {
        ensure!(names.insert(text(&m["username"]).to_owned()));
        ensure!(!scoped || config["username"] == m["username"]);
        ensure!(m["identity"].as_str().is_none_or(uuid));
        ensure!(
            m["display"]
                .as_str()
                .is_none_or(|v| v.to_lowercase() == m["username"])
        );
        if let Some(grants) = m.get_mut("grants").and_then(Value::as_array_mut) {
            for row in grants {
                row.as_object_mut().unwrap().remove("record");
            }
        }
        if let Some(connections) = m.get_mut("connections").and_then(Value::as_array_mut) {
            ensure!(modern || secrets || connections.is_empty());
            for c in connections {
                service(c, scoped, secrets)?;
            }
        }
        for r in array(&m["locks"]) {
            let name = text(&r["name"]);
            ensure!(portable(name) && valid_record(name, &r["data"]));
        }
        for (field, validator) in BULK.iter() {
            for batch in store.batches(i, field) {
                let rows = Value::Array(batch.map_err(|_| anyhow::anyhow!("Stage"))?);
                ensure!(validator.is_valid(&rows));
                for r in array(&rows) {
                    if *field == "records" {
                        let name = text(&r["name"]);
                        ensure!(allowed(name, &config) && valid_record(name, &r["data"]));
                    } else if *field == "direct" {
                        ensure!(uuid(text(&r["service"])));
                    }
                }
            }
        }
        if modern {
            for batch in store.batches(i, "personal") {
                ensure!(
                    batch
                        .map_err(|_| anyhow::anyhow!("Stage"))?
                        .iter()
                        .all(personal::valid)
                );
            }
            continue;
        }
        let tables = m["tables"].as_object().unwrap();
        ensure!(!library || TABLES.iter().all(|(t, _)| tables.contains_key(*t)));
        ensure!(!has(&config, "activity") || tables.contains_key("media"));
        for table in tables.keys() {
            let (_, fields) = TABLES
                .iter()
                .find(|(t, _)| *t == table)
                .context("Unknown table")?;
            for batch in store.batches(i, &format!("tables/{table}")) {
                for row in batch.map_err(|_| anyhow::anyhow!("Stage"))? {
                    for (k, v) in row.as_object().context("Invalid row")? {
                        ensure!(!v.is_object() && !v.is_array());
                        ensure!(
                            fields.split_whitespace().any(|s| k == s)
                                || table == "playlist_items" && k == "recordable"
                        );
                    }
                    if table == "media" && library && secrets {
                        ensure!(!text(&row["address"]).is_empty());
                    }
                    for k in ["address", "poster", "logo"] {
                        if !row[k].is_null() {
                            ensure!(secrets && row[k].is_string());
                        }
                    }
                    if let Some(raw) = row["address"].as_str() {
                        address(raw, m)?;
                    }
                }
            }
        }
    }
    config["accounts"] = members;
    *data = config;
    Ok(())
}
