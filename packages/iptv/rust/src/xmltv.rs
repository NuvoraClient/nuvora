use anyhow::{Context, Result, anyhow, ensure};
use chrono::DateTime;
use futures_util::Stream;
use quick_xml::{Reader, events::Event};
use regex::Regex;
use std::sync::LazyLock;
use tokio::io::{AsyncBufRead, AsyncReadExt};

#[derive(Default, serde::Serialize)]
pub struct Programme {
    pub channel: String,
    pub start: i64,
    pub stop: i64,
    pub title: String,
    pub description: String,
    pub artwork: Option<String>,
}
fn instant(raw: &str) -> Option<i64> {
    static TIME: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"^([0-9]{12})([0-9]{2})?\s*([+-][0-9]{2}:?[0-9]{2}|UTC|GMT|Z)?$").unwrap()
    });
    let m = TIME.captures(raw.trim())?;
    let offset = m
        .get(3)
        .map(|s| s.as_str())
        .filter(|s| s.starts_with(['+', '-']))
        .unwrap_or("+0000");
    let time = format!(
        "{}{}{}",
        &m[1],
        m.get(2).map(|s| s.as_str()).unwrap_or("00"),
        offset
    );
    DateTime::parse_from_str(&time, "%Y%m%d%H%M%S%z")
        .ok()
        .map(|d| d.timestamp())
}
fn append(field: &str, row: &mut Option<Programme>, text: &str) {
    let Some(row) = row else { return };
    let (dest, max) = match field {
        "title" => (&mut row.title, 256),
        "desc" => (&mut row.description, 512),
        _ => return,
    };
    let mut size = dest.encode_utf16().count();
    for ch in text.chars() {
        size += ch.len_utf16();
        if size > max {
            break;
        }
        dest.push(ch)
    }
}
fn valid(ok: bool) -> Result<()> {
    ensure!(ok, "Invalid XMLTV");
    Ok(())
}
pub fn parse(input: impl AsyncBufRead + Unpin) -> impl Stream<Item = Result<Programme>> {
    async_stream::try_stream! {
        let mut reader=Reader::from_reader(input.take(1<<20));
        reader.config_mut().expand_empty_elements=true;
        reader.config_mut().check_comments=true;
        let mut buf=Vec::new();
        let mut current=None;
        let mut field=String::new();
        let (mut depth,mut root,mut dtd)=(0,false,false);
        loop{
            buf.clear();
            reader.get_mut().set_limit(1<<20);
            let event=reader.read_event_into_async(&mut buf).await?;
            if reader.buffer_position()>512<<20||reader.get_mut().limit()==0{Err(anyhow!("Guide too large"))?;}
            std::str::from_utf8(event.as_ref())?;
            match event{
                Event::DocType(text)=>{
                    let name=text.decode()?;
                    let mut words=name.split_whitespace();
                    if root||dtd||words.next()!=Some("tv")||words.next()!=Some("SYSTEM")||!matches!(words.next(),Some("\"xmltv.dtd\""|"'xmltv.dtd'"))||words.next().is_some(){Err(anyhow!("DTD disabled"))?;}
                    dtd=true;
                },
                Event::Start(tag)=>{
                    field=std::str::from_utf8(tag.name().as_ref())?.to_owned();
                    if depth==0{valid(!root && field=="tv")?;root=true;}
                    depth+=1;
                    valid(depth<=64)?;
                    if field=="programme"{
                        valid(current.is_none())?;
                        current=Some(Programme{start:-1,stop:-1,..Default::default()});
                    }
                    for attr in tag.attributes(){
                        let attr=attr?;
                        let text=attr.unescape_value()?;
                        if let Some(row)=&mut current{
                            match (field.as_str(),attr.key.as_ref()){
                                ("programme",b"channel")=>row.channel=text.trim().to_owned(),
                                ("programme",b"start")=>row.start=instant(&text).unwrap_or(-1),
                                ("programme",b"stop")=>row.stop=instant(&text).unwrap_or(-1),
                                ("icon",b"src") if !text.is_empty()&&text.encode_utf16().count()<=2048=>row.artwork=Some(text.into_owned()),
                                _=>()
                            }
                        }
                    }
                },
                Event::Text(t)=>{let text=t.xml_content()?;valid(depth>0||text.trim().is_empty())?;append(&field,&mut current,&text);}
                Event::CData(t)=>{valid(depth>0)?;append(&field,&mut current,&t.xml_content()?);}
                Event::GeneralRef(reference)=>{
                    valid(depth>0)?;
                    if let Some(ch)=reference.resolve_char_ref()?{valid(ch!='\0')?;append(&field,&mut current,&ch.to_string());}
                    else{let name=reference.decode()?;let text=quick_xml::escape::resolve_predefined_entity(&name).context("Invalid entity")?;append(&field,&mut current,text);}
                }
                Event::End(tag)=>{
                    valid(depth>0)?;depth-=1;
                    field.clear();
                    if tag.name().as_ref()==b"programme"{
                        let row=current.take().context("Missing programme")?;
                        if !row.title.trim().is_empty()&&!row.channel.is_empty()&&row.channel.encode_utf16().count()<=256&&row.start>=0&&row.stop>row.start&&row.stop-row.start<=604800{yield row}
                    }
                },
                Event::Eof=>{valid(root&&depth==0&&current.is_none())?;break},
                Event::Decl(_)=>valid(!root)?,
                _=>()
            }
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use futures_util::TryStreamExt;
    #[tokio::test]
    async fn offsets_entities_and_incomplete_guides() {
        let input=br#"<!DOCTYPE tv SYSTEM "xmltv.dtd"><tv><programme start="202612280100 +0100" stop="20261228013000 +01:00" channel=" a "><title>A &amp; B</title><desc><![CDATA[<text>]]></desc></programme></tv>"#;
        let rows = parse(&input[..]).try_collect::<Vec<_>>().await.unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].stop - rows[0].start, 1800);
        assert_eq!(rows[0].title, "A & B");
        assert_eq!(rows[0].description, "<text>");
        for input in [
            "<tv><programme>",
            "<tv>&unknown;</tv>",
            "<!DOCTYPE tv SYSTEM 'other'><tv/>",
            "<tv></tv><tv/>",
        ] {
            assert!(
                parse(input.as_bytes())
                    .try_collect::<Vec<_>>()
                    .await
                    .is_err()
            );
        }
    }
}
