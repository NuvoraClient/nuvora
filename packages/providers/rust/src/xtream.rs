use crate::{
    catalog::{self, Catalog},
    transport::{Provider, Status, bounded},
};
use anyhow::{Context, Result, anyhow, ensure};
use futures_util::{Stream, StreamExt};
use reqwest::Response;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    time::{SystemTime, UNIX_EPOCH},
};

fn text(v: &Value, n: usize) -> String {
    match v {
        Value::String(s)
            if s.len() <= n && s.is_ascii() && !s.bytes().any(|b| b.is_ascii_control()) =>
        {
            s.trim().to_owned()
        }
        Value::String(s) => s
            .replace(char::is_control, " ")
            .trim()
            .chars()
            .take(n)
            .collect(),
        Value::Number(num) => num.to_string(),
        _ => String::new(),
    }
}
fn id(v: &Value) -> String {
    let s = text(v, 250);
    if (1..=15).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit()) {
        s
    } else {
        String::new()
    }
}
fn fallback(primary: &Value, other: &Value, n: usize) -> String {
    let s = text(primary, n);
    if s.is_empty() { text(other, n) } else { s }
}
fn valid(ok: bool) -> Result<()> {
    ensure!(ok, "Invalid Xtream catalog");
    Ok(())
}
fn target(p: &Provider, action: &str, series: Option<&str>) -> Result<url::Url> {
    let mut target = p.root()?.join("/player_api.php")?;
    target
        .query_pairs_mut()
        .append_pair("username", p.field("username"))
        .append_pair("password", p.field("password"));
    if !action.is_empty() {
        target.query_pairs_mut().append_pair("action", action);
    }
    if let Some(series) = series {
        target.query_pairs_mut().append_pair("series_id", series);
    }
    Ok(target)
}
async fn request(p: &Provider, action: &str, series: Option<&str>) -> Result<Response> {
    let target = target(p, action, series)?;
    let response = if action.ends_with("_categories")
        || action.ends_with("_streams")
        || action == "get_series"
    {
        p.conditional(target.as_str(), None).await?
    } else {
        p.get(target.as_str(), None).await?
    };
    ensure!(response.status() == 200, "Invalid Xtream catalog");
    Ok(response)
}
fn link(prefix: &str, key: &str, ext: &str) -> String {
    let ext = if (2..=6).contains(&ext.len()) && ext.bytes().all(|c| c.is_ascii_alphanumeric()) {
        ext
    } else {
        "mp4"
    };
    format!("{prefix}{key}.{ext}")
}
fn prefix(p: &Provider, section: &str) -> Result<String> {
    const ESCAPE: &percent_encoding::AsciiSet = &percent_encoding::NON_ALPHANUMERIC
        .remove(b'-')
        .remove(b'_')
        .remove(b'.')
        .remove(b'~')
        .remove(b'!')
        .remove(b'\'')
        .remove(b'(')
        .remove(b')')
        .remove(b'*');
    let enc =
        |field: &str| percent_encoding::utf8_percent_encode(p.field(field), ESCAPE).to_string();
    Ok(p.root()?
        .join(&format!(
            "/{section}/{}/{}/",
            enc("username"),
            enc("password")
        ))?
        .into())
}
pub async fn account(p: &Provider) -> Result<Option<Value>> {
    let response = match request(p, "", None).await {
        Err(e) if matches!(e.downcast_ref::<Status>(), Some(Status(404 | 405 | 501))) => {
            return Ok(None);
        }
        other => other?,
    };
    let bytes = bounded(response, 1 << 20).await?;
    let Ok(profile) = serde_json::from_slice::<Value>(&bytes) else {
        return Ok(None);
    };
    let info = &profile["user_info"];
    if info["auth"].is_null() {
        return Ok(None);
    }
    let status = text(&info["status"], 250).to_lowercase();
    let expiry = text(&info["exp_date"], 250).parse::<u64>().unwrap_or(0);
    ensure!(
        status != "expired"
            && (expiry == 0 || expiry > SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs()),
        "The Xtream account has expired."
    );
    ensure!(
        info["auth"] == true || info["auth"] == 1 || info["auth"] == "1",
        "Xtream rejected the login. Check the username and password."
    );
    ensure!(
        status.is_empty() || status == "active",
        "The Xtream account is not active. Check its status with the provider."
    );
    Ok(Some(info.clone()))
}
// Validators are useful only for complete, successful player API downloads.
// Always check account status, output formats and category names/order first.
// The caller owns encrypted temporary storage. Only a fully consumed 200
// response can be replayed, and only during this particular refresh.
pub use crate::catalog_blocks::Block;
pub type Blocks = futures_util::stream::BoxStream<'static, Result<Block>>;
pub trait Replay: Send {
    fn save<'a>(
        &'a mut self,
        section: &'static str,
        dependency: &'a str,
        etag: Option<&'a str>,
        block: &'a Block,
    ) -> futures_util::future::BoxFuture<'a, Result<()>>;
    fn take(&mut self, section: &str, dependency: &str) -> Option<(Blocks, Option<String>)>;
}
#[derive(Default)]
pub struct Validation {
    pub cache: Option<Box<dyn Replay>>,
    pub restored: Option<Box<dyn Replay>>,
    prior: Value,
    tags: Value,
    unchanged: bool,
    pub compare_blocks: bool,
    pub skipped_blocks: u64,
    pub bytes: u64,
    pub replay: bool,
    pub partial: bool,
}
impl Validation {
    pub fn new(prior: Option<&str>) -> Self {
        Self {
            prior: prior
                .and_then(|s| serde_json::from_str(s).ok())
                .unwrap_or_default(),
            ..Default::default()
        }
    }
    pub fn finish(self) -> (bool, Option<String>) {
        (
            self.unchanged,
            self.tags.is_object().then(|| self.tags.to_string()),
        )
    }
}
fn catalog<'a>(
    p: &'a Provider,
    parts: u8,
    profile: Value,
    validation: &'a mut Validation,
) -> impl Stream<Item = Result<Value>> + 'a {
    async_stream::try_stream! {
        let formats=["m3u8","ts","mpd"].into_iter().filter(|f|profile["allowed_output_formats"].as_array().is_some_and(|list|list.iter().any(|v|v==f))).collect::<Vec<_>>();
        use sha2::{Digest,Sha256};
        let mut pending=std::collections::VecDeque::from([("live",9),("vod",2),("series",4)]);
        let mut skipped=Vec::new();
        let mut modified=false;
        let sparse=validation.compare_blocks && validation.prior["format"]==1;
        let mut changed_blocks=0;
        let mut reuse=false;
        let mut valid_shape=true;
        let mut saw_change=false;
        if validation.compare_blocks{validation.tags["format"]=json!(1);}
        while let Some((section,mask))=pending.pop_front(){
            if parts&mask==0{continue}
            let live=section=="live";
            let base=prefix(p,if live{"live"}else{"movie"})?;
            let series=section=="series";
            let mut groups=HashMap::new();
            let mut dependency=Sha256::new();
            dependency.update(serde_json::to_vec(&formats)?);
            let response=request(p,&format!("get_{section}_categories"),None).await?;
            let mut rows=std::pin::pin!(catalog::rows(response,Catalog::Categories));
            while let Some(row)=rows.next().await{
                let row=row?;
                dependency.update(serde_json::to_vec(&row)?);
                let code=id(&row["category_id"]);
                if !code.is_empty(){groups.insert(code,(text(&row["category_name"],250),groups.len()));}
            }
            let action=if series{"get_series".to_owned()}else{format!("get_{section}_streams")};
            let url=target(p,&action,None)?;
            let key=hex::encode(dependency.finalize());
            let previous=&validation.prior[section];
            let same=sparse&&previous["dependencies"]==key;
            let cached=validation.restored.as_mut().and_then(|cache|cache.take(section,&key));
            let replayed=cached.is_some();
            let mut blocks:Blocks=if let Some((blocks,etag))=cached{
                modified=true;
                if let Some(etag)=etag {
                    validation.tags[section]=json!({"etag":etag,"dependencies":key});
                }
                blocks
            }else{
            let tag=previous["etag"].as_str().filter(|tag|(sparse||!modified)&&previous["dependencies"]==key&&crate::feeds::strong_tag(tag));
            let mut response=p.conditional(url.as_str(),tag).await?;
            if response.status()==304{
                let current=response.headers().get("etag");
                if tag.is_some() && response.url()==&url && (current.is_none() || current.and_then(|s|s.to_str().ok())==tag){
                    if sparse {
                        validation.tags[section]=previous.clone();
                        validation.skipped_blocks+=previous["blocks"].as_array().map_or(0,|v|v.len() as u64);
                        reuse=true;
                    }else{ skipped.push((section,mask)); }
                    continue;
                }
                response=request(p,&action,None).await?;
            }
            valid(response.status()==200)?;
            // If any section changed, replay earlier 304s unconditionally. A
            // complete snapshot is required even for a high-churn rebuild.
            modified=true;
            pending.extend(skipped.drain(..));
            if let Some(etag)=response.headers().get("etag").and_then(|s|s.to_str().ok())
                .filter(|s|response.url()==&url&&crate::feeds::strong_tag(s)){
                validation.tags[section]=json!({"etag":etag,"dependencies":key});
            }
            Box::pin(crate::catalog_blocks::blocks(response,same.then_some(&previous["blocks"])))
            };
            let mut stamps=Vec::new();
            if !same{valid_shape=false;}
            while let Some(raw)=blocks.next().await{
                let block=raw?;
                if sparse && let Some(cache)=&mut validation.cache{cache.save(section,&key,validation.tags[section]["etag"].as_str(),&block).await?;}
                let digest=&block.digest;
                let size=block.bytes().len();
                if !replayed {validation.bytes+=(size-block.count) as u64;}
                let prior=&previous["blocks"][stamps.len()];
                if same&&prior[0]==digest.as_str()&&prior[1].as_str().is_some()&&prior[2]==size&&prior[3]==block.count{
                    validation.skipped_blocks+=1;
                    stamps.push(prior.clone());
                    reuse=true;
                    continue;
                }
                saw_change=true;
                changed_blocks+=1;
                let mut shape=Sha256::new();
                let mut accepted=0;
                for bytes in block.rows()?{
                let row:Value=serde_json::from_slice(bytes)?;
                if !row.is_object(){continue}
                let mut code=id(&row["category_id"]);
                if code.is_empty(){code="0".into()}
                let group=groups.get(&code);
                let mut name=text(&row["name"],470);
                let key=id(&row[if series{"series_id"}else{"stream_id"}]);
                if name.is_empty()||key.is_empty(){continue}
                let radio=live&&(row["stream_type"]=="radio"||matches!(text(&row["is_radio"],250).as_str(),"1"|"true"));
                if live&&parts&(if radio{8}else{1})==0{continue}
                let year=fallback(&row["year"],&row["releaseDate"],4);
                if !live&&year.len()==4&&year.bytes().all(|b|b.is_ascii_digit())&&!name.contains(&year){name.push_str(&format!(" ({year})"));}
                let tmdb=fallback(&row["tmdb_id"],&row["tmdb"],250);
                let provider=if !live&&(1..=9).contains(&tmdb.len())&&!tmdb.starts_with('0')&&tmdb.bytes().all(|b|b.is_ascii_digit()){format!("tmdb:{tmdb}")}else{text(&row["epg_channel_id"],250)};
                let mut item=json!({"xtreamSection":section,"title":name,"categoryId":code,"group":group.map(|g|g.0.as_str()).filter(|s|!s.is_empty()).unwrap_or("Other"),"groupOrder":group.map_or(groups.len(),|g|g.1),"providerId":provider});
                let icon=fallback(&row["cover"],&row["stream_icon"],2048);
                if !icon.is_empty(){item["logo"]=json!(icon)}
                if series{
                    // Only a stable provider timestamp can attest that the episode list is unchanged.
                    let modified=text(&row["last_modified"],64);
                    if let Ok(stamp)=modified.parse::<u64>() && stamp>0 {
                        item["modified"]=json!(stamp.to_string());
                    }
                    item["kind"]=json!("episode");item["showRef"]=json!(key);item["url"]=json!(format!("nuvora-show:{key}"));
                }else if live{
                    item["kind"]=json!(if radio{"radio"}else{"live"});
                    item["url"]=Value::String(link(&base,&key,formats.first().copied().unwrap_or("ts")));
                    let mut variants=json!({"dash":formats.first()==Some(&"mpd")});
                    for &format in &formats{variants[format]=Value::String(link(&base,&key,format));}
                    item["formats"]=variants;
                }else{
                    item["kind"]=json!("vod");
                    item["url"]=Value::String(link(&base,&key,&text(&row["container_extension"],250)));
                }
                if validation.compare_blocks{
                    // A patch may modify display fields but may never change
                    // membership, ordering, stream identity or category.
                    shape.update(serde_json::to_vec(&(&item["kind"],&item["url"],&item["categoryId"]))?);
                    accepted+=1;
                }
                yield item
                }
                if validation.compare_blocks {
                    let shape=hex::encode(shape.finalize());
                    if prior[1]!=shape || live || accepted==0{valid_shape=false}
                    stamps.push(json!([digest,shape,size,block.count]));
                }
            }
            if validation.compare_blocks{
                if previous["blocks"].as_array().map(Vec::len)!=Some(stamps.len()){
                    valid_shape=false;
                }
                validation.tags[section]["dependencies"]=json!(key);
                validation.tags[section]["blocks"]=Value::Array(stamps);
            }
        }
        validation.unchanged=!modified&&!skipped.is_empty() || (reuse&&!saw_change&&valid_shape);
        validation.partial=reuse&&!validation.unchanged;
        validation.replay=validation.partial&&(!valid_shape||changed_blocks>16);
    }
}
pub fn files(p: &Provider, parts: u8) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let mut validation=Validation::default();
        let mut stream=std::pin::pin!(validated(p,parts,&mut validation));
        while let Some(row)=stream.next().await{yield row?}
    }
}
pub fn validated<'a>(
    p: &'a Provider,
    parts: u8,
    validation: &'a mut Validation,
) -> impl Stream<Item = Result<Value>> + 'a {
    async_stream::try_stream! {
        let mut started=false;
        let mut fallback=true;
        if let Some(info)=account(p).await?{
            fallback=false;
            let mut stream=std::pin::pin!(catalog(p,parts,info,validation));
            while let Some(row)=stream.next().await{
                if let Err(e)=&row && !started&&e.downcast_ref::<Status>().is_some_and(|s|!matches!(s.0,401|403|429)){
                    fallback=true;break
                }
                started=true;
                yield row?
            }
        }
        if fallback{
            validation.tags=Value::Null;
            validation.partial=false;
            validation.replay=false;
            validation.unchanged=false;
            let mut stream=std::pin::pin!(crate::feeds::m3u(p));
            while let Some(row)=stream.next().await{started=true;yield row?}
            if !started{Err(anyhow!("Invalid Xtream playlist"))?;}
        }
    }
}
pub async fn episodes(p: &Provider, show: &Value, series: &str) -> Result<Vec<(Value, Value)>> {
    let base = prefix(p, "series")?;
    let response = request(
        p,
        "get_series_info",
        Some(show["ref"].as_str().context("Missing reference")?),
    )
    .await?;
    let data: Value = serde_json::from_slice(&bounded(response, 64 << 20).await?)?;
    // Array indices are season numbers, including a possible specials slot.
    let seasons: Box<dyn Iterator<Item = (i32, &Value)> + '_> = match &data["episodes"] {
        Value::Array(rows) => Box::new(
            rows.iter()
                .take(10_000)
                .enumerate()
                .map(|(i, v)| (i as i32, v)),
        ),
        Value::Object(rows) => Box::new(rows.iter().filter_map(|(key, v)| {
            if key.len() > 4 || !key.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            Some((key.parse().ok()?, v))
        })),
        _ => anyhow::bail!("Missing seasons"),
    };
    let mut entries = vec![];
    for (bucket, rows) in seasons {
        let Some(rows) = rows.as_array() else {
            continue;
        };
        valid(rows.len() <= 500000)?;
        for row in rows {
            let season = text(&row["season"], 16)
                .parse::<i32>()
                .ok()
                .filter(|v| (0..=9999).contains(v))
                .unwrap_or(bucket);
            if season == 0 && text(&row["container_extension"], 250).is_empty() {
                continue;
            }
            let Ok(episode @ 1..=99999) = text(&row["episode_num"], 16).parse::<i32>() else {
                continue;
            };
            let key = id(&row["id"]);
            if key.is_empty() {
                continue;
            }
            let label = format!("S{season:02}E{episode:02}");
            let mut title = format!(
                "{} {label}",
                show["title"].as_str().context("Missing title")?
            );
            let detail = text(&row["title"], 250);
            if !detail.is_empty() && !detail.contains(&label) {
                title.push(' ');
                title.push_str(&detail);
            }
            let provider = show["provider"]
                .as_str()
                .filter(|s| s.starts_with("tmdb:"))
                .map(|s| format!("{s}:{season}:{episode}"))
                .unwrap_or_default();
            entries.push((json!({"title":title.chars().take(512).collect::<String>(),"providerId":provider,"group":show["category"],"categoryId":show["code"].as_str().and_then(|s|s.get(2..)).unwrap_or(""),"series":series,"season":season,"episode":episode,"kind":"episode","url":link(&base,&key,&text(&row["container_extension"],250))}),crate::tracks::xtream(row)));
            valid(entries.len() <= 25000)?;
        }
    }
    Ok(entries)
}
