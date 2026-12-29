use crate::transport::Provider;
use anyhow::{Context, Result, ensure};
use regex::Regex;
use serde_json::{Value, json};
use std::sync::LazyLock;

pub fn key(v: &str) -> bool {
    (1..=256).contains(&v.encode_utf16().count())
        && !matches!(v, "." | "..")
        && !v.chars().any(|c| c.is_control() || "\\/%".contains(c))
}
pub fn encode(v: &str) -> String {
    const SET: &percent_encoding::AsciiSet = &percent_encoding::NON_ALPHANUMERIC
        .remove(b'-')
        .remove(b'_')
        .remove(b'.')
        .remove(b'~')
        .remove(b'!')
        .remove(b'\'')
        .remove(b'(')
        .remove(b')')
        .remove(b'*');
    percent_encoding::utf8_percent_encode(v, SET).to_string()
}
pub fn feature(kind: &str) -> &'static str {
    match kind {
        "tv" => "live",
        "movie" => "movie",
        _ => "series",
    }
}
pub fn objects(v: &Value, max: usize) -> impl Iterator<Item = &Value> {
    v.as_array()
        .filter(|a| a.len() <= max)
        .into_iter()
        .flatten()
        .filter(|v| v.is_object())
}
pub fn allowed(info: &Value, resource: &str, kind: &str, id: Option<&str>) -> bool {
    let mut declared = false;
    for r in objects_or_strings(&info["resources"]) {
        let name = r.as_str().or_else(|| r["name"].as_str());
        if name != Some(resource) {
            continue;
        }
        declared = true;
        let src = if r.is_string() { info } else { r };
        if !contains(&src["types"], kind) {
            continue;
        }
        if resource == "catalog"
            || id.is_none()
            || src.get("idPrefixes").is_none()
            || objects_or_strings(&src["idPrefixes"])
                .filter_map(Value::as_str)
                .any(|prefix| id.unwrap().starts_with(prefix))
        {
            return true;
        }
    }
    resource == "catalog" && !declared && contains(&info["types"], kind)
}
fn objects_or_strings(v: &Value) -> impl Iterator<Item = &Value> {
    v.as_array().into_iter().flatten()
}
pub fn contains(v: &Value, s: &str) -> bool {
    objects_or_strings(v).any(|v| v == s)
}
pub fn clean(p: &Provider, text: &str) -> Option<String> {
    static SECRET: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)https?://|magnet:|(?:api[_-]?key|token|password|authorization)\s*[:=]")
            .unwrap()
    });
    static BIDI: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\p{Bidi_Control}").unwrap());
    if SECRET.is_match(text)
        || ["key", "url", "password", "playlist"]
            .iter()
            .map(|k| p.field(k))
            .any(|s| !s.is_empty() && text.contains(s))
        || p.root()
            .ok()?
            .path()
            .split('/')
            .any(|part| part.len() >= 12 && part != "manifest.json" && text.contains(part))
    {
        return None;
    }
    Some(BIDI.replace_all(text, "").chars().take(4096).collect())
}
pub fn blocked(text: &str) -> bool {
    static BLOCKED: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)\b(?:spammy ip|ip (?:address )?(?:blocked|banned)|blocked ip)\b").unwrap()
    });
    BLOCKED.is_match(text)
}
pub fn label(p: &Provider, text: &str) -> String {
    static HASH: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\b[a-f0-9]{32,}\b").unwrap());
    text.split(['\r', '\n'])
        .filter(|l| !HASH.is_match(l) && !l.is_empty())
        .filter_map(|l| clean(p, l))
        .collect::<Vec<_>>()
        .join("\n")
        .chars()
        .take(4096)
        .collect()
}
fn text(p: &Provider, v: &Value) -> Result<String> {
    let raw = v.as_str().context("Missing label")?.trim();
    ensure!((1..=256).contains(&raw.encode_utf16().count()) && !raw.chars().any(char::is_control));
    clean(p, raw).context("Unsafe label")
}
fn labels(p: &Provider, v: &Value, min: usize, max: usize) -> Result<Value> {
    let a = v.as_array().context("Missing labels")?;
    ensure!((min..=max).contains(&a.len()));
    Ok(Value::Array(
        a.iter()
            .map(|s| text(p, s).map(Value::String))
            .collect::<Result<_>>()?,
    ))
}
fn prefixes(p: &Provider, src: &Value, out: &mut Value) -> Result<()> {
    if let Some(v) = src.get("idPrefixes") {
        out["idPrefixes"] = labels(p, v, 0, 128)?
    }
    Ok(())
}
pub fn manifest(p: &Provider, data: &Value) -> Result<Value> {
    static ID: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)+$").unwrap());
    static VERSION: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^[0-9]+\.[0-9]+\.[0-9]+(?:[-+][a-zA-Z0-9_.+-]+)?$").unwrap());
    let id = text(p, &data["id"])?;
    let version = text(p, &data["version"])?;
    ensure!(ID.is_match(&id) && VERSION.is_match(&version) && version.len() <= 80);
    let mut info = json!({"id":id,"version":version,"name":text(p,&data["name"])?,"types":labels(p,&data["types"],1,128)?});
    prefixes(p, data, &mut info)?;
    let mut resources = vec![];
    for r in data["resources"]
        .as_array()
        .filter(|a| a.len() <= 128)
        .context("Missing resources")?
    {
        if r.is_string() {
            resources.push(json!(text(p, r)?));
        } else {
            let mut res = json!({"name":text(p,&r["name"])?,"types":labels(p,&r["types"],1,128)?});
            prefixes(p, r, &mut res)?;
            resources.push(res);
        }
    }
    let catalogs = data["catalogs"]
        .as_array()
        .filter(|a| a.len() <= 500)
        .context("Missing catalogs")?;
    ensure!(!resources.is_empty() || !catalogs.is_empty());
    info["resources"] = Value::Array(resources);
    let mut out = Vec::new();
    for c in catalogs {
        let (kind, id) = (text(p, &c["type"])?, text(p, &c["id"])?);
        ensure!(key(&kind) && key(&id));
        if !allowed(&info, "catalog", &kind, Some(&id)) {
            continue;
        }
        let mut cat = json!({"type":kind,"id":id});
        if let Some(name) = c["name"].as_str().and_then(|s| clean(p, s)) {
            cat["name"] = json!(name);
        }
        if let Some(extra) = c.get("extra") {
            let mut fields = vec![];
            for f in extra
                .as_array()
                .filter(|a| a.len() <= 32)
                .context("Invalid extras")?
            {
                let name = text(p, &f["name"])?;
                ensure!(key(&name));
                let mut field = json!({"name":name});
                if let Some(n) = f.get("optionsLimit") {
                    ensure!(n.is_i64());
                    field["optionsLimit"] = n.clone();
                }
                if let Some(b) = f.get("isRequired") {
                    ensure!(b.is_boolean());
                    field["isRequired"] = b.clone();
                }
                if let Some(v) = f.get("options") {
                    field["options"] = labels(p, v, 0, 500)?;
                }
                fields.push(field);
            }
            cat["extra"] = Value::Array(fields);
        }
        out.push(cat);
    }
    info["catalogs"] = Value::Array(out);
    if let Some(h) = data.get("behaviorHints") {
        let mut hints = json!({});
        for k in ["epgProvider", "configurationRequired", "configurable"] {
            if let Some(v) = h.get(k) {
                ensure!(v.is_boolean());
                hints[k] = v.clone();
            }
        }
        info["behaviorHints"] = hints;
    }
    Ok(info)
}
pub fn headers(input: Option<&Value>) -> Option<Value> {
    static TYPE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
            r"(?i)^(video/[a-z0-9_.+-]+|application/(vnd.apple.mpegurl|x-mpegurl|dash\+xml))$",
        )
        .unwrap()
    });
    let mut out = json!({"request":{}});
    let Some(v) = input else { return Some(out) };
    for (direction, fields) in v.as_object()? {
        for (name, value) in fields.as_object()? {
            let value = value.as_str()?;
            if direction == "request" {
                let canonical = ["User-Agent", "Referer", "Origin", "Accept-Language"]
                    .into_iter()
                    .find(|k| k.eq_ignore_ascii_case(name))?;
                if !(1..=2048).contains(&value.len())
                    || !value.bytes().all(|b| (32..=126).contains(&b))
                {
                    return None;
                }
                out["request"][canonical] = json!(value);
            } else if direction == "response" {
                if name.eq_ignore_ascii_case("access-control-allow-origin") {
                    continue;
                }
                if !name.eq_ignore_ascii_case("content-type") || !TYPE.is_match(value) {
                    return None;
                }
                out["contentType"] = json!(value);
            } else {
                return None;
            }
        }
    }
    Some(out)
}
pub fn accepts_extra(cat: &Value, extras: &Value) -> bool {
    let mut names = vec![];
    for field in objects(&cat["extra"], 32) {
        let Some(name) = field["name"].as_str() else {
            return false;
        };
        names.push(name);
        let value = extras[name].as_str().unwrap_or("");
        if value.is_empty() {
            if field["isRequired"] == true {
                return false;
            }
            continue;
        }
        let options = &field["options"];
        if options.as_array().is_none_or(Vec::is_empty) || contains(options, value) {
            continue;
        }
        if value.split(',').count() as i64 > field["optionsLimit"].as_i64().unwrap_or(1)
            || !value.split(',').all(|v| contains(options, v))
        {
            return false;
        }
    }
    extras
        .as_object()
        .is_some_and(|o| o.keys().all(|k| names.contains(&k.as_str())))
}
