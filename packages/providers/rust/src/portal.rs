use crate::transport::{Provider, bounded};
use anyhow::{Context, Result, ensure};
use futures_util::{Stream, StreamExt};
use regex::Regex;
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    sync::LazyLock,
    time::{SystemTime, UNIX_EPOCH},
};

fn scalar(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n)
            if n.as_i64()
                .is_some_and(|i| i.unsigned_abs() <= 9007199254740991) =>
        {
            n.to_string()
        }
        _ => String::new(),
    }
}
fn clean(v: &Value) -> String {
    scalar(v)
        .replace(|c: char| c.is_control() || c == '"', " ")
        .trim()
        .chars()
        .take(256)
        .collect()
}
fn restricted(row: &Value) -> bool {
    ["locked", "censored", "blocked", "expired", "not_subscribed"]
        .iter()
        .any(|k| {
            let v = &row[*k];
            !(v.is_null() || v == 0 || v == false || v == "0" || v == "false")
        })
}
fn numeric(v: &str) -> bool {
    (1..=18).contains(&v.len()) && v.bytes().all(|b| b.is_ascii_digit())
}
fn check(ok: bool) -> Result<()> {
    ensure!(ok, "Invalid channel");
    Ok(())
}
pub struct Session<'a> {
    p: &'a Provider,
    token: Option<String>,
}
impl<'a> Session<'a> {
    async fn request(&self, action: &str, cmd: Option<&str>) -> Result<Value> {
        let input = self.p.portal(action, cmd, self.token.as_deref()).await?;
        let mut data: Value = serde_json::from_slice(&bounded(input, 4 << 20).await?)?;
        let js = data.get_mut("js").context("Missing portal data")?.take();
        ensure!(
            js.is_array()
                || js.is_object()
                    && (js["error"].is_null()
                        || js["error"] == 0
                        || js["error"] == "0"
                        || js["error"] == "")
        );
        Ok(js)
    }
    pub async fn login(p: &'a Provider) -> Result<Self> {
        static PATTERN: LazyLock<Regex> =
            LazyLock::new(|| Regex::new(r"^[A-Za-z0-9._~+/-]{1,2048}={0,2}$").unwrap());
        let mut session = Session { p, token: None };
        let login = session.request("handshake", None).await?;
        let token = login["token"].as_str().context("Missing token")?;
        ensure!(PATTERN.is_match(token));
        session.token = Some(token.to_owned());
        let row = session.request("get_profile", None).await?;
        let id = scalar(&row["id"]);
        let end = if row["end_date"].is_null() {
            0
        } else {
            scalar(&row["end_date"]).parse::<u64>()?
        };
        ensure!(
            scalar(&row["status"]) == "0"
                && numeric(&id)
                && id.parse::<u64>()? > 0
                && scalar(&row["mac"]).to_uppercase() == p.field("mac")
                && !restricted(&row)
                && (end == 0 || end > SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs())
        );
        Ok(session)
    }
    fn catalog<'s>(
        &'s self,
        selected: Option<&'s str>,
    ) -> impl Stream<Item = Result<(Value, String)>> + 's {
        async_stream::try_stream! {
            let genres=self.request("get_genres",None).await?;
            let entries=genres.as_array().or_else(||genres["data"].as_array()).context("Missing genres")?;
            check(entries.len()<=10000&&(genres["total_items"].is_null()||scalar(&genres["total_items"]).parse::<usize>()?==entries.len()))?;
            let mut groups=HashMap::new();
            for genre in entries{
                check(genre.is_object())?;
                let id=scalar(&genre["id"]);
                let name=clean(&genre["title"]);
                if numeric(&id)&&!name.is_empty()&&!restricted(genre){groups.insert(id,(name,groups.len()));}
            }
            let response=self.p.portal("get_all_channels",None,self.token.as_deref()).await?;
            let mut stream=std::pin::pin!(crate::catalog::rows(response,crate::catalog::Catalog::Portal));
            let mut seen=HashSet::new();
            while let Some(row)=stream.next().await{
                let row=row?;
                let id=scalar(&row["id"]);
                if selected.is_some_and(|v|v!=id)||restricted(&row){continue}
                let genre=scalar(&row["tv_genre_id"]);
                let Some((name,order))=groups.get(&genre)else{continue};
                let title=clean(&row["name"]);
                let cmd=row["cmd"].as_str().context("Missing command")?;
                check(numeric(&id)&&seen.insert(id.clone())&&!title.is_empty()&&!cmd.trim().is_empty()&&cmd.encode_utf16().count()<=2048)?;
                let mut guide=clean(&row["xmltv_id"]);
                if guide.is_empty(){guide=id.clone();}
                yield (json!({"id":id,"kind":"live","title":title,"group":name,"categoryId":genre,"groupOrder":order,"providerId":guide}),cmd.to_owned())
            }
        }
    }
    pub async fn resolve(&self, address: &str, identity: &str) -> Result<String> {
        let selected = address
            .strip_prefix(&format!("nuvora-portal:{identity}:"))
            .filter(|v| numeric(v))
            .context("Unknown portal")?;
        let mut stream = std::pin::pin!(self.catalog(Some(selected)));
        let mut command = None;
        while let Some(item) = stream.next().await {
            command = Some(item?.1);
        }
        let row = self
            .request(
                "create_link",
                Some(&command.context("Channel unavailable")?),
            )
            .await?;
        let raw = scalar(&row["cmd"]);
        let link = raw.strip_prefix("ffmpeg ").unwrap_or(&raw).trim();
        ensure!(!restricted(&row) && !link.chars().any(char::is_whitespace));
        Ok(self.p.address(link)?.0.into())
    }
}
pub fn files<'a>(p: &'a Provider, identity: &'a str) -> impl Stream<Item = Result<Value>> + 'a {
    async_stream::try_stream! {
        let session=Session::login(p).await?;
        let mut stream=std::pin::pin!(session.catalog(None));
        while let Some(row)=stream.next().await{
            let (mut row,_)=row?;
            let id=row.as_object_mut().unwrap().remove("id").unwrap();
            row["url"]=json!(format!("nuvora-portal:{identity}:{}",id.as_str().unwrap()));
            yield row
        }
    }
}
