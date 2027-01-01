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
use tokio::io::{AsyncBufRead, AsyncBufReadExt, AsyncReadExt};
use tokio_util::io::StreamReader;
use url::Url;

pub type Input = Pin<Box<dyn AsyncBufRead + Send>>;
pub async fn feed(p: &Provider, url: &Url) -> Result<Input> {
    let response = p.conditional(url.as_str(), None).await?;
    decode(response, url)
}
fn decode(response: reqwest::Response, url: &Url) -> Result<Input> {
    ensure!(response.status().as_u16() == 200, "Incomplete feed");
    body(response, url.path().ends_with(".gz"))
}

#[derive(Default)]
pub struct Transfer {
    pub wire: std::sync::atomic::AtomicU64,
    pub decoded: std::sync::atomic::AtomicU64,
}
tokio::task_local! {pub static TRANSFER:std::sync::Arc<Transfer>;}

// Optional counters for a single import, separate from service-wide totals.
#[derive(Default)]
pub struct Download {
    pub bytes: std::sync::atomic::AtomicU64,
    pub expected: std::sync::atomic::AtomicU64,
    pub unknown: std::sync::atomic::AtomicBool,
}
tokio::task_local! {pub static DOWNLOAD:std::sync::Arc<Download>;}

// Only playlist requests opt into compression. Playback byte ranges and
// upstream credentials keep the transport's normal behavior.
pub(crate) fn body(response: reqwest::Response, file_gzip: bool) -> Result<Input> {
    let encoding = response
        .headers()
        .get("content-encoding")
        .map(|h| h.to_str())
        .transpose()?
        .unwrap_or("identity");
    let gzip = encoding.eq_ignore_ascii_case("gzip");
    ensure!(
        gzip || encoding.eq_ignore_ascii_case("identity"),
        "Unsupported catalog encoding"
    );
    let compressed = gzip || file_gzip;
    let _ = DOWNLOAD.try_with(|d| match response.content_length() {
        Some(length) => {
            d.expected
                .fetch_add(length, std::sync::atomic::Ordering::Relaxed);
        }
        None => d.unknown.store(true, std::sync::atomic::Ordering::Relaxed),
    });
    let wire = response
        .bytes_stream()
        .inspect_ok(move |bytes| {
            let _ = DOWNLOAD.try_with(|d| {
                d.bytes
                    .fetch_add(bytes.len() as u64, std::sync::atomic::Ordering::Relaxed)
            });
            let _ = TRANSFER.try_with(|t| {
                if !compressed {
                    t.decoded
                        .fetch_add(bytes.len() as u64, std::sync::atomic::Ordering::Relaxed);
                }
                t.wire
                    .fetch_add(bytes.len() as u64, std::sync::atomic::Ordering::Relaxed)
            });
        })
        .map_err(std::io::Error::other);
    let reader = StreamReader::new(wire);
    if !compressed {
        return Ok(Box::pin(reader));
    }
    let mut decoded = GzipDecoder::new(reader);
    decoded.multiple_members(true);
    let chunks = tokio_util::io::ReaderStream::with_capacity(decoded, 65536).inspect_ok(|bytes| {
        let _ = TRANSFER.try_with(|t| {
            t.decoded
                .fetch_add(bytes.len() as u64, std::sync::atomic::Ordering::Relaxed)
        });
    });
    Ok(Box::pin(StreamReader::new(chunks)))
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
        let input=feed(p,&url?).await?;
        let mut rows=std::pin::pin!(parse_input(input));
        while let Some(row)=rows.next().await{yield row?;}
    }
}
pub(crate) fn strong_tag(tag: &str) -> bool {
    (2..=256).contains(&tag.len())
        && tag.starts_with('"')
        && tag.ends_with('"')
        && tag.as_bytes()[1..tag.len() - 1]
            .iter()
            .all(|&b| b.is_ascii_graphic() && b != b'"')
}

pub async fn conditional(
    p: &Provider,
    prior: Option<&str>,
) -> Result<(Option<Catalog<'static>>, Option<String>)> {
    let url = p.root()?;
    let tag = prior.filter(|s| strong_tag(s));
    let mut response = p.conditional(url.as_str(), tag).await?;
    if response.status().as_u16() == 304 {
        let current = response.headers().get("etag");
        if tag.is_some() && (current.is_none() || current.and_then(|h| h.to_str().ok()) == tag) {
            return Ok((None, None));
        }
        response = p.get(url.as_str(), None).await?;
    }
    let next = response
        .headers()
        .get("etag")
        .and_then(|h| h.to_str().ok())
        .filter(|s| response.url() == &url && strong_tag(s))
        .map(str::to_owned);
    let input = decode(response, &url)?;
    Ok((Some(Box::pin(parse_input(input))), next))
}
fn parse_input(mut input: Input) -> impl Stream<Item = Result<Value>> {
    async_stream::try_stream! {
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
        let skipped=parser.skipped;
        if parser.finish().map_err(anyhow::Error::msg)?!=skipped {Err(anyhow!("Incomplete playlist"))?;}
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
    let coordinates = episode.map(|e| (e.series, e.season, e.episode));
    nuvora_iptv::library_entry(
        url.as_str(),
        &clean(name),
        &clean(group),
        seconds,
        if ID.is_match(id) { id } else { "" },
        coordinates,
    )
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
                if row.children().filter(|n|n.has_tag_name(("DAV:","status"))).any(|n|
                    !n.text().and_then(|s|s.split_whitespace().nth(1)).is_some_and(|code|code.starts_with('2'))
                ){Err(anyhow!("Incomplete directory"))?;}
                let href=row.descendants().find(|n|n.has_tag_name(("DAV:","href"))).and_then(|n|n.text()).context("Missing file path")?;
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
        let response=p.get(root.join("/library/sections")?.as_str(),None).await?;
        if response.status()!=200 {Err(anyhow!("Incomplete directory"))?;}
        let sections=String::from_utf8(bounded(response,16<<20).await?)?;
        let doc=Document::parse(&sections)?;
        for dir in doc.descendants().filter(|n|n.has_tag_name("Directory")){
            let key=dir.attribute("key").unwrap_or("");
            if key.is_empty()||!key.bytes().all(|c|c.is_ascii_digit()){continue}
            let kind=if dir.attribute("type")==Some("show"){4}else{1};
            let target=root.join(&format!("/library/sections/{key}/all?type={kind}"))?;
            let mut stream=std::pin::pin!(pages(p,Listing::Plex(&target,dir.attribute("title").unwrap_or("Plex"))));
            while let Some(rows)=stream.try_next().await?{for row in rows{yield row;}}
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
#[derive(Clone, Copy)]
enum Listing<'a> {
    Library(&'a str),
    Plex(&'a Url, &'a str),
}
struct Page {
    rows: Vec<Value>,
    count: usize,
    total: Option<usize>,
    first: Option<String>,
}
async fn fetch_page(
    p: &Provider,
    listing: Listing<'_>,
    start: usize,
    limit: usize,
) -> Result<Page> {
    match listing {
        Listing::Library(types) => {
            let url = page(p, start, limit, types)?;
            let res = p.get(url.as_str(), None).await?;
            ensure!(res.status() == 200, "Incomplete page");
            let mut data: Value = serde_json::from_slice(&bounded(res, 4 << 20).await?)?;
            let total = data
                .get("TotalRecordCount")
                .map(|n| n.as_u64().context("Invalid count"))
                .transpose()?
                .map(|n| n as usize);
            if let Some(n) = data.get("StartIndex") {
                ensure!(n.as_u64() == Some(start as u64), "Unexpected offset");
            }
            let items = data["Items"].as_array_mut().context("Expected items")?;
            ensure!(items.len() <= limit);
            for item in &*items {
                ensure!(
                    item["Name"].is_string()
                        && item["Id"].as_str().is_some_and(|s| !s.is_empty()
                            && s.bytes()
                                .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b)))
                );
            }
            Ok(Page {
                first: items
                    .first()
                    .and_then(|i| i["Id"].as_str())
                    .map(str::to_owned),
                total,
                count: items.len(),
                rows: std::mem::take(items),
            })
        }
        Listing::Plex(base, group) => {
            let mut target = base.clone();
            target
                .query_pairs_mut()
                .append_pair("X-Plex-Container-Start", &start.to_string())
                .append_pair("X-Plex-Container-Size", &limit.to_string());
            let res = p.get(target.as_str(), None).await?;
            ensure!(res.status() == 200, "Incomplete page");
            let xml = String::from_utf8(bounded(res, 16 << 20).await?)?;
            let doc = Document::parse(&xml)?;
            let container = doc.root_element();
            ensure!(
                container.has_tag_name("MediaContainer"),
                "Missing container"
            );
            let number = |key: &str| {
                container
                    .attribute(key)
                    .map(str::parse::<usize>)
                    .transpose()
            };
            if let Some(offset) = number("offset")? {
                ensure!(offset == start, "Unexpected offset");
            }
            let mut total = number("totalSize")?;
            let mut count = 0;
            let mut first = None;
            let mut rows = vec![];
            for video in container.children().filter(|n| n.is_element()) {
                count += 1;
                if !video.has_tag_name("Video") {
                    continue;
                }
                let Some(path) = video
                    .descendants()
                    .find(|n| n.has_tag_name("Part"))
                    .and_then(|n| n.attribute("key"))
                    .filter(|s| s.starts_with("/library/parts/"))
                else {
                    continue;
                };
                let url = base.join(path)?;
                if url.origin() != base.origin() {
                    continue;
                }
                if first.is_none() {
                    first = Some(video.attribute("ratingKey").unwrap_or(path).to_owned());
                }
                let episode = video
                    .attribute("grandparentRatingKey")
                    .map(|series| Episode {
                        series,
                        season: video
                            .attribute("parentIndex")
                            .and_then(|s| s.parse().ok())
                            .unwrap_or(0),
                        episode: video
                            .attribute("index")
                            .and_then(|s| s.parse().ok())
                            .unwrap_or(0),
                    });
                rows.push(entry(
                    video.attribute("title").unwrap_or("Video"),
                    &url,
                    group,
                    video
                        .attribute("duration")
                        .and_then(|s| s.parse::<i64>().ok())
                        .unwrap_or(1000)
                        / 1000,
                    episode,
                    video.attribute("ratingKey").unwrap_or(""),
                )?);
            }
            if let Some(size) = number("size")? {
                ensure!(size == count, "Incomplete container");
            }
            // Some older endpoints ignore both pagination parameters and return
            // a complete, bounded section. Never accept this after page zero.
            if count > limit {
                ensure!(start == 0 && total.is_none_or(|n| n == count));
                total = Some(count);
            }
            Ok(Page {
                rows,
                count,
                first,
                total,
            })
        }
    }
}

fn pages<'a>(p: &'a Provider, listing: Listing<'a>) -> impl Stream<Item = Result<Vec<Value>>> + 'a {
    async_stream::try_stream! {
        let mut offset=0usize;
        let mut total=None;
        let mut limit=1000;
        let mut sequential=false;
        let mut seen=HashSet::new();
        loop{
            // Only speculate when the last page proved the offset and size.
            let ahead=!sequential && total.is_some_and(|n|offset+limit<n);
            let (first,next)=tokio::join!(fetch_page(p,listing,offset,limit),async{
                if ahead{Some(fetch_page(p,listing,offset+limit,limit).await)}else{None}
            });
            let mut batch=vec![first];
            batch.extend(next);
            let mut done=false;
            for result in batch {
                let response=match result{
                    Ok(page)=>page,
                    Err(err)=>{
                        use crate::transport::{Status,RetryAfter};
                        let status=err.downcast_ref::<Status>().map(|s|s.0);
                        let wait=err.downcast_ref::<RetryAfter>().map_or(1,|d|d.0);
                        if sequential || matches!(status,Some(401|403|404)) || wait>60{Err(err)?;}
                        tokio::time::sleep(std::time::Duration::from_secs(wait)).await;
                        limit=100;
                        sequential=true;
                        break;
                    }
                };
                if let Some(size)=response.total {
                    if size>1_000_000 || total.is_some_and(|n|n!=size){Err(anyhow!("Catalog changed during paging"))?;}
                    total=Some(size);
                }
                let end=offset+response.count;
                if end>1_000_000 || total.is_some_and(|n|end>n || (end<n && response.count==0)){
                    Err(anyhow!("Incomplete library"))?;
                }
                if let Some(first)=response.first && (seen.len()>=10000 || first.len()>2048 || !seen.insert(first)){Err(anyhow!("Repeated library page"))?;}
                offset=end;
                // Older servers can cap a 1,000-row request at their previous
                // 100-row limit and omit the total. Continue from the real
                // offset with conservative sequential requests in that case.
                if total.is_none() && response.count>=100 && response.count<limit {
                    sequential=true;
                    limit=100;
                }
                done=total.map_or(response.count<limit,|n|offset==n);
                yield response.rows;
                if done{break;}
                if response.count<limit{
                    // Server capped the page. Discard any speculative successor.
                    limit=response.count;
                    sequential=true;
                    break;
                }
            }
            if done{break;}
        }
    }
}

async fn shows(p: &Provider) -> Result<HashMap<String, String>> {
    let mut ids = HashMap::new();
    let pages = pages(p, Listing::Library("Series"));
    futures_util::pin_mut!(pages);
    while let Some(rows) = pages.try_next().await? {
        for row in rows {
            if let Some(id) = catalog(&row) {
                ids.insert(row["Id"].as_str().unwrap().to_owned(), id);
            }
        }
    }
    Ok(ids)
}
fn media(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let mut index=None;
        let prefix=if p.kind=="emby"{"/emby"}else{""};
        let root=p.root()?;
        let mut stream=std::pin::pin!(pages(p,Listing::Library("Movie,Episode")));
        while let Some(rows)=stream.try_next().await?{
            for row in &rows{
                let name=row["Name"].as_str().unwrap();
                let series=row["SeriesId"].as_str();
                let group=row["SeriesName"].as_str();
                let season=row["ParentIndexNumber"].as_i64();
                let number=row["IndexNumber"].as_i64();
                let id=if group.is_none()&&series.is_none(){catalog(row)}
                else if let Some(id)=numeric(&row["ProviderIds"]["Tvdb"]){Some(format!("tvdb:{id}"))}
                else if let (Some(series),Some(a),Some(b))=(series,season,number){
                    if index.is_none(){index=Some(shows(p).await?);}
                    index.as_ref().and_then(|i|i.get(series)).map(|id|format!("{id}:{a}:{b}"))
                }else{None};
                let title=if let Some(group)=group{format!("{group} S{:02}E{:02} {name}",season.unwrap_or(1),number.unwrap_or(1))}else{name.to_owned()};
                let episode=series.zip(season).zip(number).map(|((series,season),episode)|Episode{series,season,episode});
                let url=root.join(&format!("{prefix}/Videos/{}/stream?Static=true",row["Id"].as_str().unwrap()))?;
                yield entry(&title,&url,group.unwrap_or("Movies"),row["RunTimeTicks"].as_i64().unwrap_or(10000000)/10000000,episode,id.as_deref().unwrap_or(""))?;
            }

        }
    }
}
fn debrid(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let response=p.get(downloads(p)?.as_str(),None).await?;
        if response.status()!=200 {Err(anyhow!("Incomplete downloads"))?;}
        let data=bounded(response,4<<20).await?;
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
