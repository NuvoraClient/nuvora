use anyhow::{Result, ensure};
use futures_util::{Stream, StreamExt};
use serde_json::Value;

fn valid(ok: bool) -> Result<()> {
    ensure!(ok, "Invalid provider catalog");
    Ok(())
}
fn bounded(actual: usize, limit: usize) -> Result<()> {
    ensure!(actual <= limit, "Provider catalog exceeds size limit");
    Ok(())
}

const LIMIT: usize = 4 << 20;

#[derive(Clone, Copy, PartialEq)]
pub enum Catalog {
    Portal,
    Categories,
    Titles,
}

impl Catalog {
    fn limits(self) -> (usize, usize) {
        match self {
            Self::Portal => (64 << 20, 200_000),
            Self::Categories => (512 << 20, 500_000),
            // Titles pass through the stream in batches. Categories stay in memory.
            Self::Titles => (1 << 30, 1_000_000),
        }
    }
}

// Retain only a single JSON row and (for a portal) its enclosing metadata.
// Publication requires the stream to end successfully, including trailing status and counts.
pub fn rows(res: reqwest::Response, kind: Catalog) -> impl Stream<Item = Result<Value>> {
    async_stream::try_stream! {
        let mut raw=std::pin::pin!(raw_rows(res,kind));
        while let Some(row)=raw.next().await {
            let value:Value=serde_json::from_slice(&row?)?;
            if value.is_object(){yield value}else{valid(kind!=Catalog::Portal)?}
        }
    }
}

// Exact row boundaries are independent of network reads. Include the size
// of every row in the digest so whitespace and embedded delimiters are safe.
pub(crate) fn blocks(res: reqwest::Response) -> impl Stream<Item = Result<(String, Vec<Vec<u8>>)>> {
    use sha2::{Digest, Sha256};
    async_stream::try_stream! {
        let mut stream=std::pin::pin!(raw_rows(res,Catalog::Titles));
        let mut hash=Sha256::new();
        let mut rows=Vec::with_capacity(256);
        let mut size=0;
        while let Some(raw)=stream.next().await {
            let raw=raw?;
            hash.update((raw.len() as u32).to_be_bytes());
            hash.update(&raw);
            size+=raw.len();
            rows.push(raw);
            if rows.len()==256||size>=1024*1024{
                yield (hex::encode(hash.finalize_reset()),std::mem::take(&mut rows));
                size=0;
            }
        }
        if !rows.is_empty(){yield (hex::encode(hash.finalize()),rows);}
    }
}

fn raw_rows(res: reqwest::Response, kind: Catalog) -> impl Stream<Item = Result<Vec<u8>>> {
    async_stream::try_stream! {
        let (byte_limit, row_limit)=kind.limits();
        let portal=kind==Catalog::Portal;
        let mut stream=tokio_util::io::ReaderStream::with_capacity(crate::feeds::body(res,false)?,65536);
        let mut size=0;
        let mut item=Vec::new();
        let mut envelope=Vec::new();
        let mut key=String::new();
        let mut key_start=0;
        let (mut depth,mut page,mut count)=(0,false,0);
        let (mut quoted,mut escaped,mut opened,mut closed)=(false,false,false,false);
        while let Some(block)=stream.next().await{
            let block=block?;
            size+=block.len();
            bounded(size,byte_limit)?;
            // Most rows fit in one TCP chunk. Scan delimiters in place and
            // copy each contiguous part once, including any whitespace in
            // the raw bytes used for block validation.
            let mut start=0;
            for (i,&b) in block.iter().enumerate(){
                if !opened&&portal{
                    valid(envelope.len()<LIMIT)?;
                    if quoted{
                        if escaped{escaped=false}
                        else if b==b'\\'{escaped=true}
                        else if b==b'"'{
                            quoted=false;
                            envelope.push(b);
                            key=if envelope.len()-key_start<=26{serde_json::from_slice(&envelope[key_start..])?}else{String::new()};
                            continue
                        }
                    }else if b==b'"'{quoted=true;key_start=envelope.len();}
                    else if b==b'['&&((depth==1&&key=="js")||(depth==2&&page&&key=="data")){
                        envelope.extend_from_slice(b"[]");
                        opened=true;
                        start=i+1;
                        depth=0;
                        continue
                    }else if matches!(b,b'['|b'{'){
                        if depth==1{page=b==b'{'&&key=="js";}
                        depth+=1;
                        valid(depth<=64)?;
                        key.clear();
                    }else if matches!(b,b']'|b'}'){depth-=1;valid(depth>=0)?;key.clear();}
                    else if b==b','{key.clear();}
                    envelope.push(b);
                    continue
                }
                if closed&&portal{valid(envelope.len()<LIMIT)?;envelope.push(b);continue}
                if !opened||closed{
                    if matches!(b,b' '|b'\t'|b'\n'|b'\r'){continue}
                    valid(!closed&&b==b'[')?;
                    opened=true;
                    start=i+1;
                    continue
                }
                if quoted{
                    if escaped{escaped=false}
                    else if b==b'\\'{escaped=true}
                    else if b==b'"'{quoted=false}
                }else if b==b'"'{quoted=true;}
                else if matches!(b,b'['|b'{'){depth+=1;valid(depth<=128)?;}
                else if depth>0&&matches!(b,b']'|b'}'){depth-=1;}
                else if depth==0&&matches!(b,b','|b']'){
                    valid(item.len()+i-start<=LIMIT)?;
                    item.extend_from_slice(&block[start..i]);
                    start=i+1;
                    closed=b==b']';
                    if closed&&count==0&&item.iter().all(|b:&u8|matches!(b,b' '|b'\t'|b'\n'|b'\r')){continue}
                    count+=1;
                    bounded(count,row_limit)?;
                    yield std::mem::take(&mut item);
                    continue
                }
            }
            if opened && !closed{
                valid(item.len()+block.len()-start<=LIMIT)?;
                item.extend_from_slice(&block[start..]);
            }
        }
        valid(closed)?;
        if portal{
            let payload:Value=serde_json::from_slice(&envelope)?;
            let js=&payload["js"];
            valid(js.as_array().or_else(||js["data"].as_array()).is_some_and(Vec::is_empty))?;
            valid(js["error"].is_null()||js["error"]==0||js["error"]=="0"||js["error"]=="")?;
            let total=&js["total_items"];
            valid(total.is_null()||total.as_u64().or_else(||total.as_str()?.parse().ok())==Some(count as u64))?;
        }
    }
}
