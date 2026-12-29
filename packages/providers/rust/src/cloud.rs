use crate::transport::Provider;
use anyhow::{Context, Result, ensure};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD as B64};
use futures_util::Stream;
use regex::Regex;
use reqwest::header::HeaderMap;
use serde_json::{Value, json};
use std::{
    collections::{HashSet, VecDeque},
    sync::LazyLock,
};

pub fn kind(name: &str) -> bool {
    matches!(name, "alldebrid" | "premiumize" | "torbox")
}
fn valid(ok: bool) -> Result<()> {
    ensure!(ok, "Invalid cloud entry");
    Ok(())
}
fn id(v: &Value) -> Result<String> {
    if let Some(n) = v.as_u64() {
        valid(n <= 9007199254740991)?;
        return Ok(n.to_string());
    }
    let text = v.as_str().context("Missing id")?;
    valid(
        (1..=256).contains(&text.len())
            && text
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b)),
    )?;
    Ok(text.into())
}
fn size(v: &Value) -> Result<u64> {
    let n = v
        .as_u64()
        .or_else(|| v.as_str()?.parse().ok())
        .context("Invalid file size")?;
    valid(n <= 9007199254740991)?;
    Ok(n)
}
fn name(v: &Value) -> Result<&str> {
    let text = v.as_str().context("Missing file name")?;
    valid(
        (1..=2048).contains(&text.encode_utf16().count()) && !text.chars().any(char::is_control),
    )?;
    Ok(text)
}
fn rows(v: &Value) -> Result<&[Value]> {
    let values = v.as_array().context("Missing entries")?;
    valid(values.len() <= 10000 && values.iter().all(Value::is_object))?;
    Ok(values)
}
fn routes(kind: &str) -> Result<(&'static str, &'static str)> {
    Ok(match kind {
        "torrent" => ("torrents", "torrent_id"),
        "usenet" => ("usenet", "usenet_id"),
        "webdl" => ("webdl", "web_id"),
        _ => anyhow::bail!("Unsupported type"),
    })
}
async fn call(p: &Provider, path: &str, form: Option<(&str, &str)>) -> Result<Value> {
    let mut headers = HeaderMap::new();
    let body = if let Some((key, value)) = form {
        headers.insert("content-type", "application/x-www-form-urlencoded".parse()?);
        Some(
            url::form_urlencoded::Serializer::new(String::new())
                .append_pair(key, value)
                .finish(),
        )
    } else {
        None
    };
    let mut data = p.api(path, headers, body).await?;
    valid(if p.kind == "torbox" {
        data["success"] == true
    } else {
        data["status"] == "success"
    })?;
    Ok(if p.kind == "premiumize" {
        data
    } else {
        data["data"].take()
    })
}
pub async fn verify(p: &Provider) -> Result<()> {
    let path = match p.kind.as_str() {
        "alldebrid" => "/v4/user",
        "premiumize" => "/api/account/info",
        _ => "/v1/api/user/me",
    };
    valid(call(p, path, None).await?.is_object())
}
fn flatten(
    parent: &str,
    entries: &Value,
    prefix: &str,
    depth: u8,
    out: &mut Vec<(Value, String)>,
) -> Result<()> {
    valid(depth <= 32)?;
    for row in rows(entries)? {
        let path = format!("{prefix}{}", name(&row["n"])?);
        valid(path.encode_utf16().count() <= 2048)?;
        if row["e"].is_array() {
            flatten(parent, &row["e"], &format!("{path}/"), depth + 1, out)?;
        } else {
            let link = row["l"].as_str().context("Missing link")?;
            valid(link.len() <= 8192 && url::Url::parse(link).is_ok() && out.len() < 100000)?;
            out.push((
                json!({"id":parent,"name":path,"size":size(&row["s"])?}),
                link.into(),
            ));
        }
    }
    Ok(())
}
async fn all_files(p: &Provider, parent: &str) -> Result<Vec<(Value, String)>> {
    let data = call(p, "/v4/magnet/files", Some(("id[]", parent))).await?;
    let mut matches = Vec::new();
    for row in rows(&data["magnets"])? {
        if id(&row["id"])? == parent {
            matches.push(row);
        }
    }
    valid(matches.len() == 1)?;
    let mut out = Vec::new();
    flatten(parent, &matches[0]["files"], "", 0, &mut out)?;
    Ok(out)
}
fn item(row: &Value) -> Result<Value> {
    Ok(json!({"id":id(&row["id"])?,"name":name(&row["name"])?,"size":size(&row["size"])?}))
}
async fn tor_files(p: &Provider, parent: &str, kind: &str) -> Result<Vec<Value>> {
    let (route, _) = routes(kind)?;
    let row = call(
        p,
        &format!("/v1/api/{route}/myitem?id={parent}&files=true&bypass_cache=true"),
        None,
    )
    .await?;
    valid(
        id(&row["id"])? == parent && row["download_present"] == true && row["airlocked"] != true,
    )?;
    let mut out = Vec::new();
    for file in rows(&row["files"])? {
        if file["infected"] == true || file["zipped"] == true {
            continue;
        }
        let mut v = item(file)?;
        v["parent"] = json!(parent);
        v["type"] = json!(kind);
        out.push(v);
    }
    Ok(out)
}
fn source(kind: &str, file: Value, count: &mut usize) -> Result<Option<Value>> {
    static EPISODE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)(?:^|[^\p{L}\p{N}])(s([0-9]{1,4})[ ._-]*e([0-9]{1,5}))(?:$|[^0-9])")
            .unwrap()
    });
    let path = name(&file["name"])?;
    if !matches!(
        path.to_ascii_lowercase()
            .rsplit_once('.')
            .map(|(_, ext)| ext),
        Some(
            "mkv" | "mp4" | "mov" | "avi" | "m4v" | "ts" | "webm" | "m2ts" | "mpg" | "mpeg" | "wmv"
        )
    ) {
        return Ok(None);
    }
    *count += 1;
    valid(*count <= 100000)?;
    let group = match kind {
        "alldebrid" => "AllDebrid",
        "premiumize" => "Premiumize",
        _ => "TorBox",
    };
    let title = path.rsplit('/').next().unwrap();
    let mut result = json!({"title":title.chars().take(512).collect::<String>(),"group":group,"kind":"vod","providerId":"","url":format!("nuvora-cloud:{}",B64.encode(file.to_string()))});
    if let Some(c) = EPISODE.captures(title) {
        result["kind"] = json!("episode");
        let show = title[..c.get(1).unwrap().start()]
            .trim_end_matches([' ', '.', '_', '-'])
            .trim();
        if !show.is_empty() {
            result["series"] = json!(format!("{kind}/{show}"));
            result["season"] = json!(c[2].parse::<i32>()?);
            result["episode"] = json!(c[3].parse::<i32>()?);
        }
    }
    Ok(Some(result))
}
pub fn files(p: &Provider) -> impl Stream<Item = Result<Value>> + '_ {
    async_stream::try_stream! {
        let mut count=0;
        match p.kind.as_str(){
            "premiumize"=>{
                let mut queue=VecDeque::from([String::new()]);
                let mut seen=HashSet::from([String::new()]);
                while let Some(folder)=queue.pop_front(){
                    let suffix=if folder.is_empty(){String::new()}else{format!("?id={folder}")};
                    let data=call(p,&format!("/api/folder/list{suffix}"),None).await?;
                    for row in rows(&data["content"])?{
                        if row["type"]=="folder"{
                            let id=id(&row["id"])?;
                            if seen.insert(id.clone()){valid(seen.len()<=500)?;queue.push_back(id);}
                        }else if row["type"]=="file"{let entry=source(&p.kind,item(row)?,&mut count)?;if let Some(v)=entry{yield v}}
                    }
                }
            },
            "alldebrid"=>{
                let data=call(p,"/v4.1/magnet/status",Some(("status","ready"))).await?;
                for row in rows(&data["magnets"])?{
                    if row["statusCode"]!=4&&row["statusCode"]!="4"{continue}
                    for (file,_) in all_files(p,&id(&row["id"])?).await?{if let Some(entry)=source(&p.kind,file,&mut count)?{yield entry}}
                }
            },
            _=>{
                let mut seen=HashSet::new();
                for offset in (0..=10000).step_by(100){
                    valid(offset<10000)?;
                    let data=call(p,&format!("/v1/api/downloads/mylist?offset={offset}&limit=100&cached=true"),None).await?;
                    let page=rows(&data)?;
                    for row in page{
                        if row["cached"]!=true||row["airlocked"]==true{continue}
                        let kind=row["download_type"].as_str().context("Missing type")?;
                        let parent=id(&row["id"])?;
                        valid(seen.insert(format!("{kind}/{parent}")))?;
                        for file in tor_files(p,&parent,kind).await?{if let Some(entry)=source(&p.kind,file,&mut count)?{yield entry}}
                    }
                    if page.len()<100{break}
                }
            }
        }
    }
}
pub fn validate_address(address: &str) -> Result<()> {
    valid(address.len() <= 16384)?;
    let file: Value = serde_json::from_slice(
        &B64.decode(address.strip_prefix("nuvora-cloud:").context("Not cloud")?)?,
    )?;
    valid(file.as_object().is_some_and(|m| {
        m.keys()
            .all(|s| matches!(s.as_str(), "id" | "name" | "size" | "parent" | "type"))
    }))?;
    id(&file["id"])?;
    size(&file["size"])?;
    name(&file["name"])?;
    if let Some(v) = file.get("parent") {
        id(v)?;
    }
    if let Some(v) = file.get("type") {
        routes(v.as_str().context("Expected type")?)?;
    }
    Ok(())
}

pub async fn resolve(p: &Provider, address: &str) -> Result<String> {
    valid(address.len() <= 16384)?;
    let file: Value = serde_json::from_slice(
        &B64.decode(address.strip_prefix("nuvora-cloud:").context("Not cloud")?)?,
    )?;
    let key = id(&file["id"])?;
    let link = match p.kind.as_str() {
        "premiumize" => {
            let mut data = call(p, &format!("/api/item/details?id={key}"), None).await?;
            valid(item(&data)? == file)?;
            data["link"].take()
        }
        "alldebrid" => {
            let matches = all_files(p, &key)
                .await?
                .into_iter()
                .filter(|(item, _)| item == &file)
                .collect::<Vec<_>>();
            valid(matches.len() == 1)?;
            call(p, "/v4/link/unlock", Some(("link", &matches[0].1))).await?["link"].take()
        }
        _ => {
            let parent = id(&file["parent"])?;
            let kind = file["type"].as_str().context("Missing type")?;
            valid(tor_files(p, &parent, kind).await?.contains(&file))?;
            let (route, param) = routes(kind)?;
            let query = url::form_urlencoded::Serializer::new(String::new())
                .append_pair(param, &parent)
                .append_pair("file_id", &key)
                .append_pair("redirect", "false")
                .append_pair("token", p.field("key"))
                .finish();
            let anonymous = Provider {
                media: None,
                kind: p.kind.clone(),
                endpoint: json!({"url":p.field("url")}),
                lan: false,
            };
            call(
                &anonymous,
                &format!("/v1/api/{route}/requestdl?{query}"),
                None,
            )
            .await?
        }
    };
    let link = link
        .as_str()
        .filter(|s| s.starts_with("https://"))
        .context("Missing download")?;
    Ok(p.address(link)?.0.into())
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_video_references_are_stored() {
        let mut media = vec![];
        flatten("3",&json!([{"n":"Demo","e":[{"n":"Sample.S02E04.mkv","s":1024,"l":"https://example.invalid/secret"}]}]),"",0,&mut media).unwrap();
        let row = source("alldebrid", media[0].0.clone(), &mut 0)
            .unwrap()
            .unwrap();
        assert_eq!(row["series"], "alldebrid/Sample");
        assert_eq!(row["episode"], 4);
        let decoded = B64
            .decode(
                row["url"]
                    .as_str()
                    .unwrap()
                    .strip_prefix("nuvora-cloud:")
                    .unwrap(),
            )
            .unwrap();
        assert_eq!(
            serde_json::from_slice::<Value>(&decoded).unwrap(),
            json!({"id":"3","name":"Demo/Sample.S02E04.mkv","size":1024})
        );
    }
}
