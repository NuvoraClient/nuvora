//! Incremental M3U reader. HTTP addresses here are suitable for direct playback only.
//! Server fetches require separate provider and network authorization.
pub mod xmltv;
use regex::Regex;
use serde_json::{Value, json};
use std::{collections::HashMap, sync::LazyLock};
use url::Url;

pub fn direct(raw: &str) -> Option<Url> {
    if raw.encode_utf16().count() > 8192 || raw.chars().any(char::is_control) {
        return None;
    }
    let u = Url::parse(raw).ok()?;
    (matches!(u.scheme(), "http" | "https")
        && u.username().is_empty()
        && u.password().is_none()
        && u.as_str().len() <= 8192)
        .then_some(u)
}

fn clipped(s: &str, n: usize) -> String {
    if s.len() <= n {
        return s.into();
    }
    String::from_utf16_lossy(&s.encode_utf16().take(n).collect::<Vec<_>>())
}
fn digits(s: &str, n: usize) -> bool {
    !s.is_empty() && s.len() <= n && s.bytes().all(|c| c.is_ascii_digit())
}
fn classify(path: &str, radio: bool, duration: f64) -> &'static str {
    if radio {
        return "radio";
    }
    let lower = path.to_ascii_lowercase();
    let mut parts = lower.split('/').skip(1).peekable();
    while let Some(part) = parts.next() {
        if parts.peek().is_none() {
            break;
        }
        match part {
            "series" => return "episode",
            "live" => return "live",
            "movie" => return "vod",
            _ => (),
        }
    }
    if duration > 0.
        || ["mp4", "mkv", "webm", "mov", "avi"]
            .contains(&lower.rsplit_once('.').map_or("", |p| p.1))
    {
        "vod"
    } else {
        "live"
    }
}
#[derive(Default)]
struct Info {
    title: String,
    tags: HashMap<String, String>,
    duration: f64,
}
impl Info {
    fn parse(raw: &str) -> Option<Self> {
        static TAG: LazyLock<Regex> =
            LazyLock::new(|| Regex::new(r#"(?:^|\s)([a-zA-Z0-9_-]+)="([^"]*)""#).unwrap());
        static TIME: LazyLock<Regex> =
            LazyLock::new(|| Regex::new(r"^[0-9]+(?:\.[0-9]+)?$").unwrap());
        let mut quoted = false;
        let pos = raw.find(|c| {
            if c == '"' {
                quoted = !quoted
            }
            !quoted && c == ','
        })?;
        let fields = &raw[..pos];
        let tags: HashMap<String, String> = TAG
            .captures_iter(fields)
            .map(|m| (m[1].to_ascii_lowercase(), m[2].to_owned()))
            .collect();
        let seconds = fields.split_whitespace().next().unwrap_or("");
        let title = raw[pos + 1..].trim();
        Some(Self {
            duration: if TIME.is_match(seconds) {
                seconds.parse().unwrap_or(0.)
            } else {
                0.
            },
            title: if title.is_empty() {
                tags.get("tvg-name").cloned().unwrap_or_default()
            } else {
                title.into()
            },
            tags,
        })
    }
    fn tag(&self, key: &str) -> &str {
        self.tags.get(key).map_or("", String::as_str)
    }
    fn source(
        &self,
        raw: &str,
        group: &str,
        portal: bool,
        managed: bool,
    ) -> Result<Option<Value>, &'static str> {
        let tag = |k| self.tag(k);
        let category = if tag("group-title").is_empty() {
            group
        } else {
            tag("group-title")
        };
        if [&self.title, category, tag("tvg-id"), tag("tvg-name")]
            .iter()
            .any(|s| s.contains('\0'))
        {
            return Ok(None);
        }
        let mut item =
            json!({"title":clipped(&self.title,512),"group":clipped(category,256),"url":raw});
        if let Some(logo) = direct(tag("tvg-logo"))
            && (logo.scheme() == "https" || managed)
            && logo.fragment().is_none()
            && logo.port() != Some(0)
        {
            item["logo"] = json!(logo.as_str());
        }
        if digits(tag("nuvora-category"), 18) {
            item["categoryId"] = json!(tag("nuvora-category"))
        }
        if digits(tag("nuvora-order"), 4) {
            item["groupOrder"] = json!(tag("nuvora-order").parse::<u32>().unwrap())
        }
        let provider = tag("tvg-id");
        if portal {
            static PORTAL: LazyLock<Regex> =
                LazyLock::new(|| Regex::new(r"^nuvora-portal:[a-f0-9]{32}:[0-9]{1,18}$").unwrap());
            if !PORTAL.is_match(raw)
                || self.title.is_empty()
                || category.is_empty()
                || provider.is_empty()
            {
                return Err("Invalid portal channel");
            }
            item["kind"] = json!("live");
            item["providerId"] = json!(clipped(provider, 256));
            return Ok(Some(item));
        }
        if let Some(show) = raw.strip_prefix("nuvora-show:")
            && digits(show, 18)
            && !self.title.is_empty()
        {
            item["kind"] = json!("episode");
            item["showRef"] = json!(show);
            item["providerId"] = json!(if provider
                .strip_prefix("tmdb:")
                .is_some_and(|i| digits(i, 9) && !i.starts_with('0'))
            {
                provider
            } else {
                ""
            });
            return Ok(Some(item));
        }
        let Some(url) = direct(raw) else {
            return Ok(None);
        };
        let dash = matches!(
            tag("manifest_type").to_ascii_lowercase().as_str(),
            "mpd" | "dash"
        ) || tag("mimetype").eq_ignore_ascii_case("application/dash+xml");
        let mut formats = json!({"dash":dash});
        for fmt in ["mpd", "m3u8", "ts"] {
            if let Some(raw) = self.tags.get(&format!("nuvora-{fmt}")) {
                let Some(other) = direct(raw).filter(|u| u.origin() == url.origin()) else {
                    return Ok(None);
                };
                formats[fmt] = json!(other.as_str());
            }
        }
        if dash || formats.as_object().unwrap().len() > 1 {
            item["formats"] = formats
        }
        let mut kind = classify(url.path(), tag("radio") == "true", self.duration);
        if matches!(kind, "vod" | "episode") {
            let series = tag("series-id");
            if !series.is_empty()
                && series.len() <= 128
                && series
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || b"._-".contains(&c))
                && digits(tag("season"), 4)
                && digits(tag("episode"), 5)
            {
                item["series"] = json!(format!("{}/{series}", url.origin().ascii_serialization()));
                item["season"] = json!(tag("season").parse::<u32>().unwrap());
                item["episode"] = json!(tag("episode").parse::<u32>().unwrap());
                kind = "episode";
            }
            let seconds = self.duration.floor() as u64;
            if (1..=31536000).contains(&seconds) {
                item["duration"] = json!(seconds)
            }
        }
        if kind == "live"
            && tag("catchup") == "xc"
            && url.scheme() == "https"
            && url.query().is_none()
            && url.fragment().is_none()
        {
            static LIVE: LazyLock<Regex> =
                LazyLock::new(|| Regex::new(r"^/live/[^/]+/[^/]+/[0-9]+\.(ts|m3u8)$").unwrap());
            let days = tag("catchup-days");
            let zone = self.tags.get("nuvora-zone").map_or("UTC", String::as_str);
            if LIVE.is_match(url.path())
                && digits(days, 3)
                && let Ok(n @ 1..=365) = days.parse::<u32>()
                && zone.parse::<chrono_tz::Tz>().is_ok()
            {
                item["archiveDays"] = json!(n);
                item["archiveZone"] = json!(zone);
            }
        }
        let connections = tag("nuvora-connections");
        if digits(connections, 6) && !connections.starts_with('0') {
            item["connections"] = json!(connections.parse::<u32>().unwrap())
        }
        if self.title.is_empty() {
            item["title"] = json!(clipped(url.host_str().unwrap_or(""), 512))
        }
        item["url"] = json!(url.as_str());
        item["kind"] = json!(kind);
        item["providerId"] = json!(clipped(
            if provider.trim().is_empty() && kind == "live" {
                tag("tvg-name").trim()
            } else {
                provider.trim()
            },
            256
        ));
        Ok(Some(item))
    }
}

/// Use exactly the same validation and classification for structured catalog
/// rows as for parsed extended M3U metadata, without synthesizing a text feed.
pub fn library_entry(
    raw: &str,
    title: &str,
    group: &str,
    duration: i64,
    provider: &str,
    coordinates: Option<(&str, i64, i64)>,
) -> Result<Option<Value>, &'static str> {
    let mut info = Info {
        title: title.trim().to_owned(),
        duration: duration.max(1) as f64,
        ..Default::default()
    };
    if !provider.is_empty() {
        info.tags.insert("tvg-id".into(), provider.into());
    }
    if let Some((series, season, episode)) = coordinates {
        info.tags.insert("series-id".into(), series.into());
        info.tags.insert("season".into(), season.to_string());
        info.tags.insert("episode".into(), episode.to_string());
    }
    info.source(raw, group, false, true)
}

#[derive(Default)]
pub struct Playlist {
    pub skipped: usize,
    pending: Option<Info>,
    invalid: bool,
    group: String,
    portal: bool,
    managed: bool,
}
impl Playlist {
    pub fn new(portal: bool, managed: bool) -> Self {
        Self {
            portal,
            managed,
            ..Self::default()
        }
    }
    pub fn line(&mut self, bytes: &[u8]) -> Result<Option<Value>, &'static str> {
        let text = String::from_utf8_lossy(bytes);
        if text.encode_utf16().count() > 16384 {
            return Err("Playlist line exceeds 16 KiB");
        }
        let line = text.trim_matches(|c: char| c.is_whitespace() || c == '\u{feff}');
        if line.is_empty() {
            return Ok(None);
        }
        if line.starts_with("#EXT-X-") {
            return Err("Select a channel list instead of an HLS manifest");
        }
        if let Some(raw) = line.strip_prefix("#EXTINF:") {
            self.skipped += usize::from(self.pending.is_some() || self.invalid);
            self.pending = Info::parse(raw);
            self.invalid = self.pending.is_none();
            self.group.clear();
            return Ok(None);
        }
        if line.starts_with('#') {
            if let Some(g) = line.strip_prefix("#EXTGRP:") {
                self.group = g.trim().into()
            }
            if let Some((key, v)) = line.split_once('=')
                && let Some(info) = &mut self.pending
                && !v.is_empty()
            {
                let key = key.to_ascii_lowercase();
                if let Some(k) = key.strip_prefix("#kodiprop:") {
                    let k = k.strip_prefix("inputstream.adaptive.").unwrap_or(k);
                    if matches!(k, "manifest_type" | "mimetype") {
                        info.tags.insert(k.into(), v.trim().into());
                    }
                }
            }
            return Ok(None);
        }
        let info = self.pending.take().unwrap_or_default();
        let group = std::mem::take(&mut self.group);
        let source = if std::mem::take(&mut self.invalid) {
            None
        } else {
            info.source(line, &group, self.portal, self.managed)?
        };
        if source.is_none() {
            if self.portal {
                return Err("Invalid portal channel");
            }
            self.skipped += 1;
        }
        Ok(source)
    }
    pub fn finish(self) -> Result<usize, &'static str> {
        let count = self.skipped + usize::from(self.invalid || self.pending.is_some());
        if self.portal && count > 0 {
            return Err("Incomplete portal import");
        }
        Ok(count)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn parses_quoted_tags_and_rejects_foreign_alternates() {
        let mut parser = Playlist::default();
        parser.line(br#"#EXTINF:4.5 group-title="City, suburbs" series-id="series" season="01" episode="2",A"#).unwrap();
        let v = parser
            .line(b"https://example.org/movie/live/1")
            .unwrap()
            .unwrap();
        assert_eq!(v["kind"], "episode");
        assert_eq!(v["duration"], 4);
        assert_eq!(v["group"], "City, suburbs");
        parser
            .line(br#"#EXTINF:-1 nuvora-ts="https://other.example/test.ts",B"#)
            .unwrap();
        assert!(parser.line(b"https://example.org/live").unwrap().is_none());
        assert_eq!(parser.finish(), Ok(1));
    }
    #[test]
    fn rejects_manifests_credentials_and_oversize_lines() {
        let mut parser = Playlist::default();
        assert!(direct("https://user:pass@host.invalid").is_none());
        assert!(parser.line(b"#EXT-X-VERSION:3").is_err());
        assert!(parser.line(&[b'a'; 16385]).is_err());
    }
}
