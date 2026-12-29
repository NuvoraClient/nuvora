use crate::{
    share::Share,
    transport::{Provider, bounded},
};
use anyhow::{Context, Result, anyhow, ensure};
use async_compression::tokio::bufread::GzipDecoder;
use futures_util::{Stream, StreamExt, TryStreamExt};
use nuvora_iptv::Playlist;
use regex::Regex;
use roxmltree::Document;
use serde_json::Value;
use std::{
    collections::{HashMap, HashSet, VecDeque},
    pin::Pin,
    sync::LazyLock,
};
use tokio::io::{AsyncBufRead, AsyncBufReadExt, AsyncReadExt, BufReader};
use tokio_util::io::StreamReader;
use url::Url;

pub type Input = Pin<Box<dyn AsyncBufRead + Send>>;
pub async fn feed(p: &Provider, url: &Url) -> Result<Input> {
    let response = p.get(url.as_str(), None).await?;
    let gzip = url.path().ends_with(".gz")
        || response
            .headers()
            .get("content-encoding")
            .is_some_and(|h| h == "gzip");
    let stream = StreamReader::new(response.bytes_stream().map_err(std::io::Error::other));
    if gzip {
        Ok(Box::pin(BufReader::new(GzipDecoder::new(stream))))
    } else {
        Ok(Box::pin(stream))
    }
}
pub fn feed_url(p: &Provider, guide: bool) -> Result<Option<Url>> {
    if guide && !p.field("guide").is_empty() {
        return Ok(Some(p.field("guide").parse()?));
    }
    if p.kind != "xtream" {
        return Ok(if guide { None } else { Some(p.root()?) });
    }
    let mut url = p
        .root()?
        .join(if guide { "/xmltv.php" } else { "/get.php" })?;
    url.query_pairs_mut()
        .append_pair("username", p.field("username"))
        .append_pair("password", p.field("password"));
    if !guide {
        url.query_pairs_mut()
            .append_pair("type", "m3u_plus")
            .append_pair("output", "ts");
    }
    Ok(Some(url))
}
fn downloads(p: &Provider) -> Result<Url> {
    let mut url = p.root()?;
    if url.host_str() == Some("api.real-debrid.com") && url.path() == "/" {
        url.set_path("/rest/1.0/downloads");
    }
    Ok(url)
}
fn page(p: &Provider, start: usize, limit: usize, types: &str) -> Result<Url> {
    let mut url = p.root()?.join("/Items")?;
    if p.kind == "emby" {
        url.path_segments_mut()
            .map_err(|_| anyhow!("Bad path"))?
            .clear()
            .extend(["emby", "Users", p.field("username"), "Items"]);
    }
    url.query_pairs_mut()
        .append_pair("UserId", p.field("username"))
        .append_pair("Recursive", "true")
        .append_pair("IncludeItemTypes", types)
        .append_pair("Fields", "ProviderIds")
        .append_pair("StartIndex", &start.to_string())
        .append_pair("Limit", &limit.to_string());
    Ok(url)
}
pub async fn verify(p: &Provider) -> Result<()> {
    let url = match p.kind.as_str() {
        "smb" => {
            let share = Share::connect(&p.endpoint, p.lan).await?;
            let mut stream = std::pin::pin!(share.files(true));
            while let Some(item) = stream.next().await {
                item?;
            }
            return Ok(());
        }
        "webdav" => {
            p.list(p.field("url")).await?;
            return Ok(());
        }
        "debrid" => downloads(p)?,
        "jellyfin" | "emby" => page(p, 0, 1, "Movie,Episode")?,
        "plex" => p.root()?.join("/library/sections")?,
        kind if crate::metadata(kind) => return crate::details::verify(p).await,
        kind if crate::cloud::kind(kind) => return crate::cloud::verify(p).await,
        "stalker" => {
            crate::portal::Session::login(p).await?;
            return Ok(());
        }
        "xtream" => {
            if crate::xtream::account(p).await?.is_some() {
                return Ok(());
            }
            let mut source = feed(p, &feed_url(p, false)?.context("Missing feed")?)
                .await?
                .take(512);
            let mut prefix = Vec::new();
            source.read_to_end(&mut prefix).await?;
            let text = std::str::from_utf8(&prefix)
                .unwrap_or("")
                .trim_start_matches(|c: char| c.is_whitespace() || c == '\u{feff}');
            ensure!(
                text.starts_with("#EXTM3U") || text.starts_with("#EXTINF:"),
                "Invalid Xtream playlist"
            );
            return Ok(());
        }
        "m3u" | "addon" => p.root()?,
        _ => anyhow::bail!("No probe"),
    };
    p.get(url.as_str(), None).await?;
    Ok(())
}
pub fn playlist(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    parse_feed(p, p.field("playlist").parse::<Url>().map_err(Into::into))
}
pub(crate) fn m3u(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    parse_feed(
        p,
        feed_url(p, false).and_then(|u| u.context("Missing feed")),
    )
}
fn parse_feed(p: &Provider, url: Result<Url>) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let mut input=feed(p,&url?).await?;
        let mut parser=Playlist::new(false,true);
        let mut size=0;
        let mut line=vec![];
        loop{
            line.clear();
            let read=(&mut input).take(65538).read_until(b'\n',&mut line).await?;
            if read==0{break}
            size+=read;
            if size>512<<20||read>65537{Err(anyhow!("Feed too large"))?;}
            if line.last()==Some(&b'\n'){line.pop();}
            if let Some(item)=parser.line(&line).map_err(anyhow::Error::msg)?{yield item}
        }
        parser.finish().map_err(anyhow::Error::msg)?;
    }
}
struct Episode<'a> {
    series: &'a str,
    season: i64,
    episode: i64,
}
fn entry(
    name: &str,
    url: &Url,
    group: &str,
    seconds: i64,
    episode: Option<Episode<'_>>,
    id: &str,
) -> Result<Value> {
    static ID: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"^(?:[0-9]+|tvdb:[1-9][0-9]{0,8}|(?:tt[0-9]{7,10}|tmdb:[1-9][0-9]{0,8})(?::[0-9]{1,4}:[0-9]{1,5})?)$").unwrap()
    });
    let clean = |s: &str| {
        s.replace(['\n', '\r', '"'], " ")
            .chars()
            .take(250)
            .collect::<String>()
    };
    let mut tags = String::new();
    if let Some(Episode {
        series,
        season,
        episode,
    }) = episode
        && (1..=128).contains(&series.len())
        && series
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
    {
        tags = format!(r#" series-id="{series}" season="{season}" episode="{episode}""#);
    }
    if ID.is_match(id) {
        tags.push_str(&format!(r#" tvg-id="{id}""#));
    }
    let line = format!(
        r#"#EXTINF:{}{tags} group-title="{}",{}"#,
        seconds.max(1),
        clean(group),
        clean(name)
    );
    let mut parser = Playlist::new(false, true);
    parser.line(line.as_bytes()).map_err(anyhow::Error::msg)?;
    parser
        .line(url.as_str().as_bytes())
        .map_err(anyhow::Error::msg)?
        .context("Invalid entry")
}
fn webdav(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let root=p.root()?;
        let prefix=format!("{}/",root.path().trim_end_matches('/'));
        let mut todo=VecDeque::from([root.clone()]);
        let mut seen=HashSet::from([root.clone()]);
        while let Some(dir)=todo.pop_front(){
            let xml=String::from_utf8(bounded(p.list(dir.as_str()).await?,4<<20).await?)?;
            let doc=Document::parse(&xml)?;
            for row in doc.descendants().filter(|n|n.has_tag_name(("DAV:","response"))){
                let Some(href)=row.descendants().find(|n|n.has_tag_name(("DAV:","href"))).and_then(|n|n.text())else{continue};
                let url=dir.join(href)?;
                let path=url.path().to_ascii_lowercase();
                if url.origin()!=root.origin()||!url.path().starts_with(&prefix)||path.contains("%2f")||path.contains("%5c")||!url.username().is_empty()||url.password().is_some(){continue}
                if row.descendants().any(|n|n.has_tag_name(("DAV:","collection"))){
                    if seen.insert(url.clone()){
                        if seen.len()>500{Err(anyhow!("Too many directories"))?;}
                        todo.push_back(url);
                    }
                }else if matches!(path.rsplit('.').next(),Some("mp4"|"mkv"|"mov"|"ts"|"m4v"|"webm"|"avi"|"m3u8"|"mpd")){
                    let name=percent_encoding::percent_decode_str(url.path().rsplit('/').next().unwrap_or("Video")).decode_utf8()?;
                    yield entry(&name,&url,"WebDAV",1,None,"")?;
                }
            }
        }
    }
}
fn plex(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let root=p.root()?;
        let sections=String::from_utf8(bounded(p.get(root.join("/library/sections")?.as_str(),None).await?,16<<20).await?)?;
        let doc=Document::parse(&sections)?;
        for dir in doc.descendants().filter(|n|n.has_tag_name("Directory")){
            let key=dir.attribute("key").unwrap_or("");
            if key.is_empty()||!key.bytes().all(|c|c.is_ascii_digit()){continue}
            let kind=if dir.attribute("type")==Some("show"){4}else{1};
            let target=root.join(&format!("/library/sections/{key}/all?type={kind}"))?;
            let xml=String::from_utf8(bounded(p.get(target.as_str(),None).await?,16<<20).await?)?;
            let videos=Document::parse(&xml)?;
            for video in videos.descendants().filter(|n|n.has_tag_name("Video")){
                let Some(path)=video.descendants().find(|n|n.has_tag_name("Part")).and_then(|n|n.attribute("key")).filter(|s|s.starts_with("/library/parts/"))else{continue};
                let url=root.join(path)?;
                if url.origin()!=root.origin(){continue}
                let episode=video.attribute("grandparentRatingKey").map(|series|Episode{series,season:video.attribute("parentIndex").and_then(|s|s.parse().ok()).unwrap_or(0),episode:video.attribute("index").and_then(|s|s.parse().ok()).unwrap_or(0)});
                yield entry(video.attribute("title").unwrap_or("Video"),&url,dir.attribute("title").unwrap_or("Plex"),video.attribute("duration").and_then(|s|s.parse::<i64>().ok()).unwrap_or(1000)/1000,episode,video.attribute("ratingKey").unwrap_or(""))?;
            }
        }
    }
}
fn catalog(row: &Value) -> Option<String> {
    let ids = &row["ProviderIds"];
    if let Some(id) = ids["Imdb"].as_str().filter(|s| {
        s.strip_prefix("tt")
            .is_some_and(|n| (7..=10).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_digit()))
    }) {
        return Some(id.to_owned());
    }
    numeric(&ids["Tmdb"]).map(|id| format!("tmdb:{id}"))
}
fn numeric(v: &Value) -> Option<&str> {
    v.as_str().filter(|s| {
        (1..=9).contains(&s.len()) && !s.starts_with('0') && s.bytes().all(|b| b.is_ascii_digit())
    })
}
async fn items(p: &Provider, start: usize, types: &str) -> Result<(Vec<Value>, bool)> {
    let data = bounded(
        p.get(page(p, start, 100, types)?.as_str(), None).await?,
        4 << 20,
    )
    .await?;
    let mut data: Value = serde_json::from_slice(&data)?;
    let more = data["TotalRecordCount"]
        .as_u64()
        .is_none_or(|n| n > (start + 100) as u64);
    let items = data["Items"].as_array_mut().context("Expected items")?;
    ensure!(items.len() <= 100);
    for item in &*items {
        ensure!(
            item["Name"].is_string()
                && item["Id"].as_str().is_some_and(|s| !s.is_empty()
                    && s.bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b)))
        );
    }
    Ok((std::mem::take(items), more))
}
async fn shows(p: &Provider) -> HashMap<String, String> {
    let mut ids = HashMap::new();
    for start in (0..1000000).step_by(100) {
        let Ok((rows, more)) = items(p, start, "Series").await else {
            break;
        };
        for row in &rows {
            if let Some(id) = catalog(row) {
                ids.insert(row["Id"].as_str().unwrap().to_owned(), id);
            }
        }
        if rows.len() < 100 || !more {
            break;
        }
    }
    ids
}
fn media(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let mut index=None;
        let prefix=if p.kind=="emby"{"/emby"}else{""};
        for start in (0..1000000).step_by(100){
            let (rows,more)=items(p,start,"Movie,Episode").await?;
            for row in &rows{
                let name=row["Name"].as_str().unwrap();
                let series=row["SeriesId"].as_str();
                let group=row["SeriesName"].as_str();
                let season=row["ParentIndexNumber"].as_i64();
                let number=row["IndexNumber"].as_i64();
                let id=if group.is_none()&&series.is_none(){catalog(row)}
                else if let Some(id)=numeric(&row["ProviderIds"]["Tvdb"]){Some(format!("tvdb:{id}"))}
                else if let (Some(series),Some(a),Some(b))=(series,season,number){
                    if index.is_none(){index=Some(shows(p).await);}
                    index.as_ref().and_then(|i|i.get(series)).map(|id|format!("{id}:{a}:{b}"))
                }else{None};
                let title=if let Some(group)=group{format!("{group} S{:02}E{:02} {name}",season.unwrap_or(1),number.unwrap_or(1))}else{name.to_owned()};
                let episode=series.zip(season).zip(number).map(|((series,season),episode)|Episode{series,season,episode});
                let url=p.root()?.join(&format!("{prefix}/Videos/{}/stream?Static=true",row["Id"].as_str().unwrap()))?;
                yield entry(&title,&url,group.unwrap_or("Movies"),row["RunTimeTicks"].as_i64().unwrap_or(10000000)/10000000,episode,id.as_deref().unwrap_or(""))?;
            }
            if rows.len()<100||!more{break}
        }
    }
}
fn debrid(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let data=bounded(p.get(downloads(p)?.as_str(),None).await?,4<<20).await?;
        let rows:Vec<Value>=serde_json::from_slice(&data)?;
        if rows.len()>10000{Err(anyhow!("Too many files"))?;}
        for row in rows{
            let url=Url::parse(row["download"].as_str().context("Missing download")?)?;
            yield entry(row["filename"].as_str().context("Missing filename")?,&url,"Debrid",1,None,"")?;
        }
    }
}
pub type Catalog<'a> = Pin<Box<dyn Stream<Item = Result<Value>> + Send + 'a>>;
pub async fn files<'a>(p: &'a Provider, parts: u8, identity: &'a str) -> Result<Catalog<'a>> {
    Ok(match p.kind.as_str() {
        "smb" => Box::pin(Share::connect(&p.endpoint, p.lan).await?.files(false)),
        kind if crate::cloud::kind(kind) => Box::pin(crate::cloud::files(p)),
        "stalker" => Box::pin(crate::portal::files(p, identity)),
        "xtream" => Box::pin(crate::xtream::files(p, parts)),
        "m3u" => Box::pin(m3u(p)),
        "webdav" => Box::pin(webdav(p)),
        "plex" => Box::pin(plex(p)),
        "jellyfin" | "emby" => Box::pin(media(p)),
        "debrid" => Box::pin(debrid(p)),
        _ => anyhow::bail!("No library"),
    })
}
