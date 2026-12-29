use crate::transport::Provider;
use anyhow::{Context, Result, ensure};
use regex::Regex;
use reqwest::header::HeaderMap;
use serde_json::{Value, json};
use std::{sync::LazyLock, time::Duration};
use tokio::time::timeout;

pub const KINDS: [&str; 5] = ["metadata", "tvdb", "imdb", "omdb", "fanart"];
fn text(v: &Value, n: usize) -> Option<String> {
    v.as_str()
        .filter(|s| *s != "N/A" && !s.trim().is_empty())
        .map(|s| s.trim().chars().take(n).collect())
}
fn art(v: &Value, host: &str) -> Option<String> {
    let raw = v.as_str().filter(|s| s.len() <= 2048)?;
    let url = nuvora_iptv::direct(raw)?;
    (url.origin().ascii_serialization() == format!("https://{host}")
        && url.fragment().is_none()
        && url.query().is_none())
    .then(|| url.into())
}
fn rating(v: &Value) -> Option<String> {
    let n = v.as_f64().or_else(|| v.as_str()?.parse().ok())?;
    (n > 0. && n <= 10.).then(|| format!("{n:.1}"))
}
fn year(v: &Value) -> Option<i32> {
    let year = v
        .as_str()
        .map(ToOwned::to_owned)
        .unwrap_or_else(|| v.to_string())
        .get(..4)?
        .parse()
        .ok()?;
    (1880..=2100).contains(&year).then_some(year)
}
fn headers() -> HeaderMap {
    let mut h = HeaderMap::new();
    h.insert("content-type", "application/json".parse().unwrap());
    h
}
async fn login(p: &Provider) -> Result<String> {
    let mut body = json!({"apikey":p.field("key")});
    if let Some(pin) = p.endpoint.get("pin") {
        body["pin"] = pin.clone();
    }
    let data = p
        .api("/v4/login", headers(), Some(body.to_string()))
        .await?;
    Ok(data["data"]["token"]
        .as_str()
        .filter(|s| (1..=8192).contains(&s.len()))
        .context("Missing token")?
        .to_owned())
}
fn tmdb(row: &Value) -> Result<Value> {
    static IMAGE: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^/[a-zA-Z0-9_-]+\.jpg$").unwrap());
    ensure!(
        row["id"]
            .as_u64()
            .is_some_and(|id| (1..=9007199254740991).contains(&id))
    );
    ensure!(
        row["overview"].is_null()
            || row["overview"]
                .as_str()
                .is_some_and(|s| s.encode_utf16().count() <= 6000)
    );
    for k in ["poster_path", "backdrop_path"] {
        ensure!(row[k].is_null() || row[k].as_str().is_some_and(|s| IMAGE.is_match(s)));
    }
    Ok(
        json!({"id":row["id"],"overview":row["overview"],"poster_path":row["poster_path"],"backdrop_path":row["backdrop_path"]}),
    )
}
async fn lookup(p: &Provider, id: &str, kind: Option<&str>) -> Result<Value> {
    let get = async |path: &str| p.api(path, HeaderMap::new(), None).await;
    let mut result = json!({});
    match p.kind.as_str() {
        "metadata" => {
            let data = get(&format!("/3/find/{id}?external_source=imdb_id")).await?;
            for (category, k) in [("movie", "movie_results"), ("series", "tv_results")] {
                let rows = data[k].as_array().context("Missing results")?;
                for (i, row) in rows.iter().enumerate() {
                    let row = tmdb(row)?;
                    if i == 0 {
                        result[category] = row;
                    }
                }
            }
            if let Some(category) = kind
                && let Some(key) = result[category]["id"].as_u64()
            {
                let path = if category == "movie" { "movie" } else { "tv" };
                if let Ok(Ok(images)) = timeout(
                    Duration::from_millis(1500),
                    get(&format!(
                        "/3/{path}/{key}/images?include_image_language=en,null"
                    )),
                )
                .await
                    && images["id"] == key
                    && let Some(logos) = images["logos"].as_array()
                {
                    static LOGO: LazyLock<Regex> =
                        LazyLock::new(|| Regex::new(r"^/[a-zA-Z0-9_-]+\.png$").unwrap());
                    for lang in [json!("en"), Value::Null] {
                        if let Some(path) = logos
                            .iter()
                            .filter(|row| row.get("iso_639_1") == Some(&lang))
                            .filter_map(|row| row["file_path"].as_str())
                            .find(|v| LOGO.is_match(v))
                        {
                            result[category]["logo"] =
                                json!(format!("https://image.tmdb.org/t/p/w500{path}"));
                            break;
                        }
                    }
                }
            }
        }
        "tvdb" => {
            let token = login(p).await?;
            let mut h = HeaderMap::new();
            h.insert("authorization", format!("Bearer {token}").parse()?);
            let data = p.api(&format!("/v4/search/remoteid/{id}"), h, None).await?;
            for category in ["movie", "series"] {
                let rows = data["data"]
                    .as_array()
                    .context("Expected rows")?
                    .iter()
                    .filter_map(|v| v.get(category))
                    .filter(|v| v.is_object())
                    .collect::<Vec<_>>();
                if let [row] = rows.as_slice() {
                    result[category] = json!({"title":text(&row["name"],300),"overview":text(&row["overview"],6000),"year":year(if row["year"].is_null(){&row["firstAired"]}else{&row["year"]}),"poster":art(&row["image"],"artworks.thetvdb.com")});
                }
            }
        }
        "imdb" => {
            let query=r#"query { title(id: "@") { id titleType { id } titleText { text } releaseYear { year } ratingsSummary { aggregateRating } } }"#.replace('@',id);
            let data = p
                .api(
                    "/graphql",
                    headers(),
                    Some(json!({"query":query}).to_string()),
                )
                .await?;
            let row = &data["data"]["title"];
            ensure!(row["id"] == id && row["titleText"].is_object());
            let category = match row["titleType"]["id"].as_str() {
                Some("tvSeries" | "tvMiniSeries") => "series",
                Some("movie" | "tvMovie" | "short" | "video") => "movie",
                _ => return Ok(result),
            };
            result[category] = json!({"title":text(&row["titleText"]["text"],300),"year":year(&row["releaseYear"]["year"]),"rating":rating(&row["ratingsSummary"]["aggregateRating"])});
        }
        "omdb" => {
            let mut url = p.root()?;
            url.query_pairs_mut()
                .append_pair("i", id)
                .append_pair("plot", "full")
                .append_pair("apikey", p.field("key"));
            let row = get(url.as_str()).await?;
            ensure!(row["Response"] == "True" && row["imdbID"] == id);
            let category = row["Type"]
                .as_str()
                .filter(|s| matches!(*s, "movie" | "series"))
                .context("Wrong type")?;
            result[category] = json!({"title":text(&row["Title"],300),"year":year(&row["Year"]),"overview":text(&row["Plot"],6000),"rating":rating(&row["imdbRating"]),"poster":art(&row["Poster"],"m.media-amazon.com")});
        }
        "fanart" if kind.is_some() => {
            let category = kind.unwrap();
            let movie = category == "movie";
            let path = if movie { "movies" } else { "tv" };
            let row = get(&format!("/v3.2/{path}/{id}?source=imdb")).await?;
            let image = |k: &str| {
                row[k].as_array()?.iter().find_map(|v| {
                    let link = v["url"].as_str()?;
                    let link = if let Some(rest) = link.strip_prefix("http://assets.fanart.tv/") {
                        format!("https://assets.fanart.tv/{rest}")
                    } else {
                        link.into()
                    };
                    art(&json!(link), "assets.fanart.tv")
                })
            };
            let poster = image(if movie { "movieposter" } else { "tvposter" });
            let background = image(if movie {
                "moviebackground"
            } else {
                "showbackground"
            });
            let logo = image(if movie { "hdmovielogo" } else { "hdtvlogo" })
                .or_else(|| image(if movie { "movielogo" } else { "clearlogo" }));
            if poster.is_some() || background.is_some() || logo.is_some() {
                result[category] = json!({"poster":poster,"background":background,"logo":logo});
            }
        }
        _ => (),
    }
    Ok(result)
}
pub async fn verify(p: &Provider) -> Result<()> {
    match p.kind.as_str() {
        "tvdb" => {
            login(p).await?;
        }
        "metadata" => {
            p.api("/3/configuration", HeaderMap::new(), None).await?;
        }
        _ => ensure!(lookup(p, "tt0137523", Some("movie")).await?["movie"].is_object()),
    }
    Ok(())
}
pub async fn enrich(services: &[Provider], id: &str, kind: Option<&str>) -> Value {
    let calls = services
        .iter()
        .map(|p| timeout(Duration::from_secs(6), lookup(p, id, kind)));
    let mut output = json!({});
    for (p, response) in services
        .iter()
        .zip(futures_util::future::join_all(calls).await)
    {
        let Ok(Ok(response)) = response else { continue };
        for category in ["movie", "series"] {
            if kind.is_some_and(|v| v != category) {
                continue;
            }
            let Some(details) = response[category].as_object() else {
                continue;
            };
            if output[category].is_null() {
                output[category] = json!({});
            }
            for (k, v) in details {
                if !v.is_null()
                    && v != ""
                    && (p.kind == "fanart" || output[category].get(k).is_none())
                {
                    output[category][k] = v.clone();
                }
            }
        }
    }
    output["available"] = json!(output["movie"].is_object() || output["series"].is_object());
    output
}
