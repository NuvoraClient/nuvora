#[cfg(all(feature = "test-fixture", not(debug_assertions)))]
compile_error!("Test fixture responses require a debug build");
#[cfg(feature = "test-fixture")]
mod test_fixture;

pub mod addon;
mod catalog;
mod catalog_blocks;
pub mod cloud;
pub mod details;
pub mod feeds;
pub mod manifests;
pub mod portal;
pub mod share;
pub mod tracks;
pub mod transport;
pub mod xtream;
use jsonschema::Validator;
use regex::Regex;
use serde_json::Value;
use std::sync::LazyLock;
use url::Url;

static CONTRACT: LazyLock<Value> =
    LazyLock::new(|| serde_json::from_str(include_str!("../contract.json")).unwrap());
fn validator(name: &str) -> Validator {
    jsonschema::validator_for(&CONTRACT[name]).unwrap()
}
pub fn valid_endpoint(v: &Value) -> bool {
    static RULE: LazyLock<Validator> = LazyLock::new(|| {
        jsonschema::validator_for(&CONTRACT["connection"]["properties"]["endpoint"]).unwrap()
    });
    RULE.is_valid(v)
}
pub fn valid_layout(v: &Value) -> bool {
    static RULE: LazyLock<Validator> = LazyLock::new(|| validator("layout"));
    RULE.is_valid(v)
}
pub fn valid_filters(v: &Value) -> bool {
    static RULE: LazyLock<Validator> = LazyLock::new(|| validator("filters"));
    RULE.is_valid(v)
}
pub fn normalize(input: &mut Value) -> bool {
    static RULE: LazyLock<Validator> = LazyLock::new(|| validator("connection"));
    if let Some(label) = input["label"].as_str() {
        input["label"] = Value::String(label.trim().to_owned());
    }
    if let Some(mac) = input["endpoint"]["mac"].as_str() {
        input["endpoint"]["mac"] = Value::String(mac.trim().to_ascii_uppercase());
    }
    if !RULE.is_valid(input)
        || input["label"]
            .as_str()
            .is_none_or(|s| s.contains('\0') || s.encode_utf16().count() > 64)
        || ["schedule", "guideSchedule"]
            .iter()
            .any(|k| !input[*k].is_null() && !nuvora_core::sync::schedule(&input[*k]))
    {
        return false;
    }
    let o = input.as_object_mut().unwrap();
    for (k, v) in CONTRACT["connection"]["properties"].as_object().unwrap() {
        if let Some(default) = v.get("default") {
            o.entry(k).or_insert_with(|| default.clone());
        }
    }
    true
}
pub fn metadata(kind: &str) -> bool {
    matches!(kind, "metadata" | "tvdb" | "imdb" | "omdb" | "fanart")
}
pub fn playlist(kind: &str) -> bool {
    matches!(kind, "m3u" | "xtream" | "stalker")
}
pub fn proxy_only(kind: &str) -> bool {
    matches!(kind, "smb" | "webdav" | "stalker") || metadata(kind)
}
pub fn fixed(kind: &str) -> Option<&'static str> {
    match kind {
        "alldebrid" => Some("https://api.alldebrid.com"),
        "premiumize" => Some("https://www.premiumize.me"),
        "torbox" => Some("https://api.torbox.app"),
        "tvdb" => Some("https://api4.thetvdb.com"),
        "fanart" => Some("https://webservice.fanart.tv"),
        "omdb" => Some("https://www.omdbapi.com"),
        _ => None,
    }
}
pub fn share_path(raw: &str) -> Option<Vec<String>> {
    let (_, rest) = raw.split_once("://")?;
    let (_, path) = rest.split_once('/')?;
    let decoded = percent_encoding::percent_decode_str(path)
        .decode_utf8()
        .ok()?;
    let mut parts = vec![];
    for part in decoded.strip_suffix('/').unwrap_or(&decoded).split('/') {
        if part.is_empty()
            || part.ends_with(['.', ' '])
            || part
                .chars()
                .any(|c| c.is_control() || r#"\:*?"<>|"#.contains(c))
        {
            return None;
        }
        parts.push(part.to_owned());
    }
    Some(parts)
}
fn web(raw: &str) -> Result<Url, &'static str> {
    nuvora_iptv::direct(raw)
        .filter(|u| u.fragment().is_none() && u.port() != Some(0))
        .ok_or("Enter an HTTP or HTTPS address without embedded login details or a fragment.")
}
pub fn endpoint(kind: &str, mode: &str, data: &Value) -> Result<(), &'static str> {
    let get = |k: &str| data[k].as_str().unwrap_or_default();
    let (raw, user, password, key, mac, guide) = (
        get("url"),
        get("username"),
        get("password"),
        get("key"),
        get("mac"),
        get("guide"),
    );
    if data.get("playlist").is_some() && kind != "addon" {
        return Err("Playlist links require an addon.");
    }
    if kind == "smb" {
        let lower = raw.to_ascii_lowercase();
        if mode != "full"
            || user.trim().is_empty()
            || password.is_empty()
            || !key.is_empty()
            || !mac.is_empty()
            || !guide.is_empty()
            || data.get("pin").is_some()
            || data.get("device").is_some()
            || !lower.starts_with("smb://")
            || raw.contains('\\')
            || lower.contains("%2f")
            || lower.contains("%5c")
            || !Url::parse(raw).is_ok_and(|u| {
                u.host_str().is_some()
                    && u.port().is_none()
                    && u.username().is_empty()
                    && u.password().is_none()
                    && u.query().is_none()
                    && u.fragment().is_none()
            })
        {
            return Err("Enter smb://host/share, a username and password. Use Full proxy.");
        }
        if share_path(raw).is_none() {
            return Err("Enter a share and optional folder without relative paths.");
        }
        return Ok(());
    }
    let u = web(raw)?;
    for field in ["playlist", "guide"] {
        if let Some(link) = data[field].as_str() {
            web(link).map_err(
                |_| "Enter an HTTP or HTTPS feed URL without embedded login details or a fragment.",
            )?;
        }
    }
    if !guide.is_empty() && !playlist(kind) {
        return Err("Only live TV providers support an XMLTV guide.");
    }
    if data.get("mac").is_some() && kind != "stalker" {
        return Err("Only Stalker Portal uses a MAC address.");
    }
    if !key.bytes().all(|b| b.is_ascii_graphic()) {
        return Err("Enter the token without spaces or a Bearer prefix.");
    }
    let origin = u.path() == "/" && u.query().is_none();
    if data.get("pin").is_some() && kind != "tvdb" {
        return Err("Only TheTVDB supports a subscriber PIN.");
    }
    if data.get("password").is_some() && !matches!(kind, "xtream" | "webdav" | "jellyfin" | "emby")
    {
        return Err("This service does not use a password.");
    }
    if let Some(host) = fixed(kind)
        && (!origin || u.origin().ascii_serialization() != host || key.is_empty())
    {
        return Err("Use the provider API address and enter your API key.");
    }
    match kind {
        "stalker" => {
            static PATH: LazyLock<Regex> = LazyLock::new(|| {
                Regex::new(
                    r"^https?://[^/?#\\]+/(?:[a-zA-Z0-9._~-]+/)*(?:portal\.php|server/load\.php)$",
                )
                .unwrap()
            });
            static MAC: LazyLock<Regex> =
                LazyLock::new(|| Regex::new("^(?:[A-F0-9]{2}:){5}[A-F0-9]{2}$").unwrap());
            if !PATH.is_match(raw) || raw.contains("/../") || raw.contains("/./") {
                return Err("Use the full portal URL ending in /portal.php or /server/load.php.");
            }
            if !MAC.is_match(mac)
                || mac == "00:00:00:00:00:00"
                || u8::from_str_radix(&mac[..2], 16).unwrap() & 1 == 1
            {
                return Err("Enter the registered MAC address as six pairs separated by colons.");
            }
            if !user.is_empty() || !key.is_empty() {
                return Err("Use only the portal URL and registered MAC address to sign in.");
            }
        }
        "xtream" if !origin => {
            return Err("Enter the Xtream server address and port without a path or query.");
        }
        "xtream" if user.trim().is_empty() || password.is_empty() => {
            return Err("Enter the Xtream username and password.");
        }
        "plex" | "jellyfin" | "emby" if !origin => {
            return Err("Enter the media server address and port without a path or query.");
        }
        "plex" if key.is_empty() => return Err("Enter the Plex access token."),
        "jellyfin" | "emby"
            if user.trim().is_empty() || (key.is_empty() && password.is_empty()) =>
        {
            return Err("Enter a username and password or a media user ID and access token.");
        }
        "webdav" if user.trim().is_empty() != password.is_empty() || user.contains(':') => {
            return Err(
                "Enter a WebDAV username and password, or leave both blank for guest access.",
            );
        }
        "imdb" if !origin || key.is_empty() => {
            return Err(
                "Enter the HTTP or HTTPS origin and bearer token for your licensed IMDb gateway.",
            );
        }
        "metadata" if !origin || key.is_empty() => {
            return Err("Enter the TMDB API origin and API read access token.");
        }
        "addon" if !u.path().ends_with("/manifest.json") => {
            return Err("Enter the configured addon URL ending in /manifest.json.");
        }
        "addon" if mode == "direct" && !key.is_empty() => {
            return Err("Direct addons require a manifest without a separate bearer token.");
        }
        "debrid" if u.host_str() == Some("api.real-debrid.com") && key.is_empty() => {
            return Err("Enter your Real-Debrid API token.");
        }
        _ => (),
    }
    Ok(())
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn configuration_is_strict() {
        let mut input = json!({"kind":"m3u","label":"TV"});
        assert!(normalize(&mut input));
        assert_eq!(input["mode"], "full");
        assert!(
            endpoint(
                "m3u",
                "full",
                &json!({"url":"https://user:password@invalid.test"})
            )
            .is_err()
        );
        assert!(
            endpoint(
                "smb",
                "full",
                &json!({"url":"smb://files/share/%2e%2e/secret","username":"a","password":"b"})
            )
            .is_err()
        );
        assert!(valid_layout(&json!({"selected":{"live":[]}})));
        assert!(valid_filters(&json!(["a"])));
    }
}
