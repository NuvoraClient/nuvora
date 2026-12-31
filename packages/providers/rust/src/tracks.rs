use crate::transport::Provider;
use anyhow::Result;
use regex::Regex;
use serde_json::{Value, json};
use std::sync::LazyLock;
use url::Url;
fn rows(v: &Value) -> &[Value] {
    v.as_array()
        .map(|a| &a[..a.len().min(512)])
        .unwrap_or_default()
}
fn field<'a>(v: &'a Value, keys: &[&str]) -> &'a Value {
    keys.iter()
        .find_map(|k| v.get(k).filter(|x| !x.is_null()))
        .unwrap_or(&Value::Null)
}
fn string(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}
fn number(v: &Value, max: u32) -> Option<u32> {
    let val = string(v).parse::<f64>().ok()?;
    (val > 0. && val <= max as f64 && val.fract() == 0.).then_some(val as u32)
}
fn token(v: &Value, re: &Regex) -> Option<String> {
    v.as_str()
        .filter(|s| re.is_match(s))
        .map(str::to_ascii_lowercase)
}
fn compact(mut v: Value) -> Value {
    if let Some(o) = v.as_object_mut() {
        o.retain(|_, v| !v.is_null())
    }
    v
}
fn merge(mut base: Value, extra: &Value) -> Value {
    if let Some(o) = extra.as_object() {
        base.as_object_mut().unwrap().extend(o.clone());
    }
    base
}
fn info(video: &Value, audio: &[Value]) -> Value {
    static VIDEO: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
            r"(?i)^(?:h\.?26[45]|avc1?|hevc|vp[89]|av0?1|mpeg[124]video|mpeg4|vc1|dvhe|dvh1)$",
        )
        .unwrap()
    });
    static AUDIO: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)^(?:aac|mp[23]|e?ac-?3(?:-joc)?|truehd|mlp|dts(?:-?hd(?:-?ma)?)?|dca|flac|opus|vorbis|alac|pcm(?:_[a-z0-9]{2,8})?)$").unwrap()
    });
    static RANGE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)^(?:sdr|hlg|hdr|hdr10(?:\+|plus)?|dolby ?vision|dovi(?:withhdr10(?:plus)?|withsdr|withhlg)?|dv)$").unwrap()
    });
    static PROFILE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new("(?i)^(?:dts[- ]hd (?:ma|hra|master audio)|atmos|e-ac-3 joc|truehd atmos)$")
            .unwrap()
    });
    static LANG: LazyLock<Regex> = LazyLock::new(|| Regex::new("(?i)^[a-z]{2,3}$").unwrap());
    let ratio = string(field(
        video,
        &[
            "RealFrameRate",
            "AverageFrameRate",
            "avg_frame_rate",
            "r_frame_rate",
            "frameRate",
            "fps",
        ],
    ));
    let mut ratio = ratio.split('/');
    let fps = ratio.next().unwrap_or("").parse::<f64>().unwrap_or(0.)
        / ratio.next().unwrap_or("1").parse::<f64>().unwrap_or(0.);
    let fps = (fps > 0. && fps <= 240.).then_some((fps * 1000.).round() / 1000.);
    let range = token(
        field(video, &["VideoRangeType", "VideoRange", "range"]),
        &RANGE,
    )
    .or_else(|| match video["color_transfer"].as_str() {
        Some("smpte2084") => Some("hdr".into()),
        Some("arib-std-b67") => Some("hlg".into()),
        _ => None,
    });
    let audio=audio.iter().take(16).map(|a|{
        let lang=field(a,&["Language","languageCode"]);
        compact(json!({"codec":token(field(a,&["Codec","codec_name","codec"]),&AUDIO),"channels":number(field(a,&["Channels","channels"]),32),"language":token(if lang.is_null(){&a["tags"]["language"]}else{lang},&LANG),"profile":token(field(a,&["Profile","profile"]),&PROFILE)}))
    }).collect::<Vec<_>>();
    json!({"video":compact(json!({"width":number(field(video,&["Width","width"]),16384),"height":number(field(video,&["Height","height"]),16384),"codec":token(field(video,&["Codec","codec_name","codec"]),&VIDEO),"range":range,"fps":fps})),"audio":audio})
}
fn unpack(v: &Value) -> Value {
    if let Some(s) = v.as_str().filter(|s| s.len() <= 131072) {
        serde_json::from_str(s).unwrap_or_default()
    } else {
        v.clone()
    }
}
pub(crate) fn xtream(row: &Value) -> Value {
    let fields = unpack(&row["info"]);
    let read = |k: &str| {
        let v = unpack(&fields[k]);
        if v.is_null() { unpack(&row[k]) } else { v }
    };
    let stream = read("streams");
    let video = read("video");
    let audio = read("audio");
    let mut tracks = if audio.is_array() {
        rows(&audio).to_vec()
    } else if audio.is_object() {
        vec![audio]
    } else {
        rows(&stream)
            .iter()
            .filter(|r| r["codec_type"] == "audio")
            .cloned()
            .collect()
    };
    let codec = |k: &str, alt: &str| {
        let v = field(&fields, &[k, alt]);
        if v.is_null() {
            row[k].clone()
        } else {
            v.clone()
        }
    };
    if tracks.is_empty() {
        tracks.push(
            json!({"codec":codec("audioCodec","audio_codec"),"channels":fields["audioChannels"]}),
        );
    }
    let mut base = json!({"codec":codec("videoCodec","video_codec"),"width":fields["width"],"height":fields["height"]});
    if let Some(v) = rows(&stream).iter().find(|s| s["codec_type"] == "video") {
        base = merge(base, v);
    }
    info(
        &merge(base, if video.is_array() { &video[0] } else { &video }),
        &tracks,
    )
}
static VIDEO_ID: LazyLock<Regex> =
    LazyLock::new(|| Regex::new("^/(?:emby/)?Videos/([a-zA-Z0-9_-]+)/stream$").unwrap());
pub async fn read(p: &Provider, address: &str, key: &str, show: Option<&str>) -> Result<Value> {
    let source = Url::parse(address)?;
    if source.origin() != p.root()?.origin() {
        return Ok(json!({}));
    }
    let get = async |path: &str| p.api(path, Default::default(), None).await;
    match p.kind.as_str() {
        "jellyfin" | "emby" => {
            let Some(c) = VIDEO_ID.captures(source.path()) else {
                return Ok(json!({}));
            };
            let id = &c[1];
            let mut path = p.root()?.join("/Items")?;
            if p.kind == "emby" {
                path.path_segments_mut()
                    .map_err(|_| anyhow::anyhow!("Bad address"))?
                    .clear()
                    .extend(["emby", "Users", p.field("username"), "Items"]);
            }
            path.query_pairs_mut()
                .append_pair("UserId", p.field("username"))
                .append_pair("Ids", id)
                .append_pair("Fields", "MediaSources,MediaStreams")
                .append_pair("EnableImages", "false")
                .append_pair("Limit", "1");
            let result = get(path.as_str()).await?;
            if let Some(item) = rows(&result["Items"]).iter().find(|i| {
                i["Id"] == id && !matches!(i["PlayAccess"].as_str(), Some("None" | "Restricted"))
            }) {
                let sources = rows(&item["MediaSources"]);
                let media = sources
                    .iter()
                    .find(|s| s["Id"] == id)
                    .or_else(|| sources.first())
                    .unwrap_or(&Value::Null);
                let mut streams = rows(&media["MediaStreams"]);
                if streams.is_empty() {
                    streams = rows(&item["MediaStreams"])
                }
                let video = streams
                    .iter()
                    .find(|v| {
                        v["Type"] == "Video" && v["IsExternal"] != true && v["IsImage"] != true
                    })
                    .unwrap_or(&Value::Null);
                let audio = streams
                    .iter()
                    .filter(|v| v["Type"] == "Audio")
                    .take(16)
                    .cloned()
                    .collect::<Vec<_>>();
                return Ok(info(
                    &merge(
                        json!({"Width":media["Width"],"Height":media["Height"],"Codec":media["VideoCodec"]}),
                        video,
                    ),
                    &audio,
                ));
            }
        }
        "plex" if (1..=18).contains(&key.len()) && key.bytes().all(|c| c.is_ascii_digit()) => {
            let data = get(&format!("/library/metadata/{key}")).await?;
            for entry in rows(&data["MediaContainer"]["Metadata"])
                .iter()
                .filter(|v| string(&v["ratingKey"]) == key)
            {
                for media in rows(&entry["Media"]) {
                    if let Some(part) = rows(&media["Part"]).iter().find(|v| {
                        v["key"].as_str().and_then(|s| s.split('?').next()) == Some(source.path())
                    }) {
                        let streams = rows(&part["Stream"]);
                        let video = streams
                            .iter()
                            .find(|v| v["streamType"] == 1)
                            .unwrap_or(&Value::Null);
                        let mut audio = streams
                            .iter()
                            .filter(|v| v["streamType"] == 2)
                            .take(16)
                            .cloned()
                            .collect::<Vec<_>>();
                        if audio.is_empty() {
                            audio.push(json!({"codec":media["audioCodec"],"channels":media["audioChannels"]}));
                        }
                        return Ok(info(
                            &merge(
                                json!({"width":media["width"],"height":media["height"],"codec":media["videoCodec"]}),
                                video,
                            ),
                            &audio,
                        ));
                    }
                }
            }
        }
        "xtream" => {
            static MATCH: LazyLock<Regex> = LazyLock::new(|| {
                Regex::new(r"(?i)^/(movie|series)/[^/]+/[^/]+/([0-9]{1,15})\.[a-z0-9]{2,6}$")
                    .unwrap()
            });
            let Some(m) = MATCH.captures(source.path()) else {
                return Ok(json!({}));
            };
            let movie = &m[1] == "movie";
            let mut target = p.root()?.join("/player_api.php")?;
            if !movie && show.is_none() {
                return Ok(json!({}));
            }
            target
                .query_pairs_mut()
                .append_pair("username", p.field("username"))
                .append_pair("password", p.field("password"))
                .append_pair(
                    "action",
                    if movie {
                        "get_vod_info"
                    } else {
                        "get_series_info"
                    },
                )
                .append_pair(
                    if movie { "vod_id" } else { "series_id" },
                    if movie { &m[2] } else { show.unwrap() },
                );
            let data = get(target.as_str()).await?;
            if movie {
                return Ok(xtream(&data));
            }
            let seasons = &data["episodes"];
            for season in seasons
                .as_array()
                .into_iter()
                .flatten()
                .chain(seasons.as_object().into_iter().flat_map(|v| v.values()))
            {
                let group = season
                    .as_array()
                    .map_or(std::slice::from_ref(season), Vec::as_slice);
                if let Some(episode) = group.iter().find(|e| string(&e["id"]) == m[2]) {
                    return Ok(xtream(episode));
                }
            }
        }
        _ => (),
    }
    Ok(json!({}))
}
pub async fn report(
    p: &Provider,
    address: &str,
    key: &str,
    duration: i32,
    seconds: f64,
    watched: bool,
) -> Result<()> {
    let source = Url::parse(address)?;
    if source.origin() != p.root()?.origin() {
        return Ok(());
    }
    if p.kind == "plex" && !key.is_empty() && key.bytes().all(|b| b.is_ascii_digit()) {
        let mut target = p.root()?.join(if watched {
            "/:/scrobble"
        } else {
            "/:/timeline"
        })?;
        target
            .query_pairs_mut()
            .append_pair("identifier", "com.plexapp.plugins.library")
            .append_pair("key", key);
        if !watched {
            target
                .query_pairs_mut()
                .append_pair("ratingKey", key)
                .append_pair("time", &((seconds * 1000.).round() as u64).to_string())
                .append_pair("duration", &(duration as i64 * 1000).to_string())
                .append_pair("state", "paused");
        }
        p.get(target.as_str(), None).await?;
    } else if matches!(p.kind.as_str(), "jellyfin" | "emby")
        && let Some(m) = VIDEO_ID.captures(source.path())
    {
        let mut target = p.root()?;
        let body;
        {
            let mut path = target
                .path_segments_mut()
                .map_err(|_| anyhow::anyhow!("Bad address"))?;
            path.clear();
            if p.kind == "emby" {
                path.push("emby");
            }
            if watched {
                path.extend(["Users", p.field("username"), "PlayedItems", &m[1]]);
                body = String::new();
            } else {
                path.extend(["Sessions", "Playing", "Progress"]);
                body=json!({"ItemId":&m[1],"PositionTicks":(seconds*10000000.).round() as i64,"IsPaused":true}).to_string();
            }
        }
        let mut headers = reqwest::header::HeaderMap::new();
        headers.insert("content-type", "application/json".parse()?);
        p.api(target.as_str(), headers, Some(body)).await?;
    }
    Ok(())
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bounded_metadata() {
        let row = json!({"info":{"streams":r#"[{"codec_type":"video","width":1920,"codec_name":"HEVC","avg_frame_rate":"24000/1001","path":"secret"},{"codec_type":"audio","codec_name":"secret","channels":200}]"#}});
        assert_eq!(
            xtream(&row),
            json!({"video":{"width":1920,"codec":"hevc","fps":23.976},"audio":[{}]})
        );
    }
}
