//! Portable sync rules frozen from the beta 4 client contract. Zod refinements
//! (unique items, safe labels and valid schedules) are checked separately.
use jsonschema::Validator;
use regex::Regex;
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    sync::LazyLock,
};

static SCHEMA: LazyLock<Value> =
    LazyLock::new(|| serde_json::from_str(include_str!("../portable.json")).unwrap());
static RULES: LazyLock<HashMap<String, Validator>> = LazyLock::new(|| {
    SCHEMA["rules"]
        .as_object()
        .unwrap()
        .iter()
        .map(|(name, rule)| (name.clone(), jsonschema::validator_for(rule).unwrap()))
        .collect()
});
pub fn portable(name: &str) -> bool {
    RULES.contains_key(name)
}
pub fn keys() -> Vec<String> {
    RULES.keys().cloned().collect()
}
pub fn sections() -> impl Iterator<Item = Vec<&'static str>> {
    SCHEMA["sections"].as_object().unwrap().values().map(|v| {
        v.as_array()
            .unwrap()
            .iter()
            .map(|s| s.as_str().unwrap())
            .collect()
    })
}
fn unique<'a>(items: impl Iterator<Item = &'a str>) -> bool {
    let mut seen = HashSet::new();
    items.into_iter().all(|s| seen.insert(s))
}
pub fn schedule(value: &Value) -> bool {
    static RULE: LazyLock<Validator> =
        LazyLock::new(|| jsonschema::validator_for(&SCHEMA["schedule"]).unwrap());
    if !RULE.is_valid(value) {
        return false;
    }
    if value.get("intervalMinutes").is_some() {
        return true;
    }
    if let Some(rules) = value["rules"].as_array() {
        return value["zone"]
            .as_str()
            .is_some_and(|s| s.parse::<chrono_tz::Tz>().is_ok())
            && unique(rules.iter().filter_map(Value::as_str))
            && rules
                .iter()
                .all(|s| s.as_str().and_then(crate::cron::Cron::parse).is_some());
    }
    if let Some(times) = week_minutes(value) {
        return value["zone"]
            .as_str()
            .is_some_and(|s| s.parse::<chrono_tz::Tz>().is_ok())
            && times.windows(2).all(|pair| pair[1] - pair[0] >= 15)
            && times
                .first()
                .zip(times.last())
                .is_some_and(|(a, b)| a + 10080 - b >= 15);
    }
    value["zone"]
        .as_str()
        .is_some_and(|s| s.parse::<chrono_tz::Tz>().is_ok())
        && value["cron"]
            .as_str()
            .and_then(crate::cron::Cron::parse)
            .is_some()
}
pub fn week_minutes(plan: &Value) -> Option<Vec<u32>> {
    let mut times = Vec::new();
    for slot in plan.get("slots")?.as_array()? {
        let minute = slot["minute"].as_u64()?;
        for day in slot["days"].as_array()? {
            times.push((day.as_u64()? * 1440 + minute) as u32);
        }
    }
    times.sort_unstable();
    Some(times)
}
fn safe(s: &str) -> bool {
    !s.contains("://") && !s.contains('\0')
}
fn label(v: &Value) -> bool {
    v.as_str()
        .is_some_and(|s| safe(s) && !s.trim().is_empty() && s.trim().encode_utf16().count() <= 80)
}
fn scope(v: &Value) -> bool {
    v["group"].as_str().is_none_or(safe)
}
fn refinements(name: &str, v: &Value) -> bool {
    let items = || v.as_array().unwrap().iter();
    match name {
        "sourceOrder" | "sourceReleaseOrder" | "subtitleTypeOrder" | "tabs" | "rows" => {
            unique(items().filter_map(Value::as_str))
        }
        "customThemes" => items().all(|i| label(&i["name"])),
        "startGroup" | "startChannel" => scope(v),
        "navigation" | "shelves" => {
            unique(items().filter_map(|i| i["id"].as_str()))
                && (name != "navigation"
                    || items().any(|i| i["page"] == "home" && i["hidden"] != true))
                && items().all(|i| {
                    label(&i["title"])
                        && scope(&i["scope"])
                        && i.get("genre").is_none_or(label)
                        && i["filter"].as_str().is_none_or(safe)
                        && i["filters"].as_object().is_none_or(|o| {
                            o.values()
                                .all(|x| x.as_object().is_some_and(|m| m.values().all(label)))
                        })
                })
        }
        _ => true,
    }
}
fn object(fields: Value, required: &[&str]) -> Validator {
    jsonschema::validator_for(&json!({"type":"object","additionalProperties":false,"properties":fields,"required":required})).unwrap()
}
static CARD: LazyLock<Validator> = LazyLock::new(|| {
    let s = json!({"type":"string","maxLength":512});
    let n =
        json!({"type":"integer","minimum":-9007199254740991_i64,"maximum":9007199254740991_i64});
    object(
        json!({"kind":{"enum":["SHOW","SEASON","MOVIE","EPISODE"]},"match":s,"title":s,"year":n,"season":n,"number":n}),
        &["kind", "match", "title"],
    )
});
static WATCH: LazyLock<Validator> = LazyLock::new(|| {
    let s = json!({"type":"string","maxLength":512});
    let n =
        json!({"type":"integer","minimum":-9007199254740991_i64,"maximum":9007199254740991_i64});
    let pos = json!({"type":"integer","minimum":0,"maximum":9007199254740991_i64});
    object(
        json!({"id":s,"title":s,"year":n,"tmdb":n,"video":s,"season":n,"episode":n,"name":s,"tvdb":n,
        "seconds":pos,"duration":pos,"media":pos,"watched":{"type":"boolean"}}),
        &["id", "title", "seconds", "duration", "media", "watched"],
    )
});
static PROVIDERS: LazyLock<Validator> = LazyLock::new(|| {
    jsonschema::validator_for(&json!({
    "type":"array","maxItems":500,"items":{"type":"object","additionalProperties":false,"required":["id","type","label","enabled"],
    "properties":{"id":{"type":"string","pattern":"^[a-fA-F0-9-]{36}$"},"type":{"enum":["addon","cloud","server","folder","metadata","playlist"]},
    "label":{"type":"string","maxLength":128},"enabled":{"type":"boolean"},"origin":{"type":"string","pattern":"^https://[a-zA-Z0-9.-]+(:[0-9]+)?$"}}}
})).unwrap()
});
static PROGRESS: LazyLock<Validator> = LazyLock::new(|| {
    object(
        json!({
            "revision":{"type":"integer","minimum":0,"maximum":9007199254740991_i64},
            "seconds":{"type":"number","minimum":0,"maximum":31536000},"watched":{"type":"boolean"}
        }),
        &["revision", "seconds", "watched"],
    )
});
static MATCH: LazyLock<Validator> = LazyLock::new(|| {
    object(
        json!({
            "id":{"type":"string","pattern":"^[A-Za-z0-9+/]{43}=$"},"episode":{"type":"boolean"},"value":{"type":"string","maxLength":100}
        }),
        &["id", "episode", "value"],
    )
});
pub fn uuid(s: &str) -> bool {
    static PATTERN: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new("(?i)^(?:[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}|00000000-0000-0000-0000-000000000000|ffffffff-ffff-ffff-ffff-ffffffffffff)$").unwrap()
    });
    PATTERN.is_match(s)
}
pub fn valid_record(name: &str, v: &Value) -> bool {
    if let Some(rule) = RULES.get(name) {
        return v.is_null() || rule.is_valid(v) && refinements(name, v);
    }
    let hash = |s: &str| {
        s.len() == 64
            && s.bytes()
                .all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase())
    };
    let collection = |s: &str| {
        s.len() == 36
            && s.bytes()
                .all(|c| c == b'-' || c.is_ascii_hexdigit() && !c.is_ascii_uppercase())
    };
    let (prefix, key) = name.split_once(':').unwrap_or((name, ""));
    let id = (1..=9).contains(&key.len())
        && !key.starts_with('0')
        && key.bytes().all(|c| c.is_ascii_digit());
    match prefix {
        "vault" if name == "vault" => {
            v.is_null()
                || v.as_str().is_some_and(|s| {
                    (64..=262144).contains(&s.len())
                        && s.bytes()
                            .all(|c| c.is_ascii_alphanumeric() || b"+/=".contains(&c))
                })
        }
        "providers" if name == "providers" => {
            v.is_null()
                || PROVIDERS.is_valid(v)
                    && v.as_array()
                        .unwrap()
                        .iter()
                        .all(|p| uuid(p["id"].as_str().unwrap()))
        }
        "collection" if collection(key) => {
            v.is_null()
                || v.as_str()
                    .is_some_and(|s| (1..=60).contains(&s.trim().encode_utf16().count()))
        }
        "pick"
            if key
                .split_once(':')
                .is_some_and(|(list, h)| (list == "watchlist" || collection(list)) && hash(h)) =>
        {
            v.is_null() || CARD.is_valid(v)
        }
        "watch" | "episode" if hash(key) => {
            v.is_null()
                || WATCH.is_valid(v)
                    && (v.get("video").is_none()
                        || ["season", "episode", "name"]
                            .iter()
                            .all(|n| v.get(*n).is_some()))
        }
        "dismissed" if hash(key) => v.is_null() || v.as_str().is_some_and(hash),
        "match" if hash(key) => v.is_null() || MATCH.is_valid(v),
        "favorite" if id => v.is_null() || v.is_boolean(),
        "progress" if id => v.is_null() || PROGRESS.is_valid(v),
        "refresh" if id => {
            v.is_null()
                || v.as_object().is_some_and(|o| {
                    o.keys().all(|k| {
                        matches!(
                            k.as_str(),
                            "playlist" | "guide" | "schedule" | "guideSchedule"
                        )
                    }) && ["guide", "playlist"]
                        .iter()
                        .all(|k| v[*k].as_u64().is_some_and(|n| n <= 24))
                        && ["schedule", "guideSchedule"]
                            .iter()
                            .all(|k| v.get(*k).is_none_or(schedule))
                })
        }
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejects_untrusted_fields_and_duplicate_keys() {
        assert!(valid_record("theme", &json!("dark")));
        assert!(!valid_record("unknown", &Value::Null));
        assert!(!valid_record("sourceOrder", &json!(["SERVER:", "SERVER:"])));
        assert!(!valid_record(
            "navigation",
            &json!([{"id":"ok","page":"home","title":"http://secret"}])
        ));
        assert!(valid_record(
            "navigation",
            &json!([{"id":"ok","page":"home","title":"Home"}])
        ));
        assert!(!valid_record("providers", &json!([{"password":"bad"}])));
        assert!(valid_record(
            "refresh:1",
            &json!({"playlist":1,"guide":2,"schedule":{"cron":"0 3 * * *","zone":"UTC"}})
        ));
        assert!(!valid_record(
            "refresh:1",
            &json!({"playlist":1,"guide":2,"schedule":{"cron":"0 3 * * 1,1","zone":"UTC"}})
        ));
    }
}
