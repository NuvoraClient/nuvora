//! Synthetic JSON responses for the Android HTTPS contract only.
//! No network fallback. Exercise live transport separately in rust-providers.sh.
use crate::transport::Provider;
use anyhow::{Result, bail, ensure};
use reqwest::header::HeaderMap;
use serde_json::{Value, json};
pub fn reply(p: &Provider, path: &str, headers: &HeaderMap, body: Option<&str>) -> Result<Value> {
    match p.kind.as_str() {
        "plex" => {
            ensure!(
                p.field("url") == "https://plex.tv"
                    && headers.contains_key("x-plex-client-identifier")
            );
            if path == "/api/v2/pins?strong=false" && body == Some("") {
                return Ok(json!({"id":42,"code":"C7VF","expiresIn":60}));
            }
            if path == "/api/v2/pins/42" {
                return Ok(json!({"authToken":"fixture-account-token"}));
            }
            if path.starts_with("/api/v2/resources?")
                && headers
                    .get("x-plex-token")
                    .is_some_and(|s| s == "fixture-account-token")
            {
                return Ok(
                    json!([{"name":"Shared","provides":"server","accessToken":"fixture-server-token","connections":[{"uri":"https://films.example:32400"},{"uri":"http://plain.example"},{"uri":"https://relay.example","relay":true},{"uri":"https://lan.example","local":true}]}]),
                );
            }
        }
        "jellyfin" if path == "/Users/AuthenticateByName" => {
            ensure!(
                serde_json::from_str::<Value>(body.unwrap_or_default())?["Pw"]
                    == "fixture-password"
            );
            return Ok(json!({"User":{"Id":"media-user"},"AccessToken":"fixture-session-token"}));
        }
        "omdb" if path.contains("i=tt1234567") && p.field("key") == "fixture-key" => {
            return Ok(
                json!({"Response":"True","Type":"movie","imdbID":"tt1234567","Title":"Mountain","Year":"2025","Plot":"A walk","imdbRating":"7.2"}),
            );
        }
        "addon" => {
            let name = match p.root()?.host_str() {
                Some("episodes.example") => "episodes",
                Some("captions.example") => "captions",
                _ => bail!("Unknown fixture"),
            };
            if path.ends_with("manifest.json") {
                let resources = if name == "captions" {
                    json!(["subtitles"])
                } else {
                    json!([{"name":"stream","types":["series"],"idPrefixes":["tt"]}])
                };
                return Ok(
                    json!({"id":format!("fixture.{name}"),"name":name,"version":"1.0.0","types":["movie","series"],"resources":resources,"catalogs":[]}),
                );
            }
            if path.starts_with("subtitles/") {
                return Ok(
                    json!({"subtitles":[{"id":"en","lang":"eng","url":"https://cdn.example/en.srt"}]}),
                );
            }
            if name == "episodes" && path.starts_with("stream/series/") {
                return Ok(
                    json!({"streams":[{"name":"HD","url":"https://cdn.example/episode.mp4"}]}),
                );
            }
        }
        _ => (),
    }
    bail!("Unexpected Android provider request")
}
