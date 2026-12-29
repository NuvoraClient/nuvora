use anyhow::{Result, ensure};
use futures_util::{Stream, StreamExt};
use serde_json::Value;

fn valid(ok: bool) -> Result<()> {
    ensure!(ok, "Invalid provider catalog");
    Ok(())
}
const LIMIT: usize = 4 << 20;

// Retain only a single JSON row and (for a portal) its enclosing metadata.
// Publication requires the stream to end successfully, including trailing status and counts.
pub fn rows(res: reqwest::Response, portal: bool) -> impl Stream<Item = Result<Value>> {
    async_stream::try_stream! {
        let mut stream=res.bytes_stream();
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
            valid(size<=if portal{64<<20}else{512<<20})?;
            for &b in &block{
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
                    closed=b==b']';
                    if closed&&count==0&&item.iter().all(|b:&u8|matches!(b,b' '|b'\t'|b'\n'|b'\r')){continue}
                    count+=1;
                    valid(count<=if portal{200000}else{500000})?;
                    let value:Value=serde_json::from_slice(&item)?;
                    item.clear();
                    if value.is_object(){yield value}else{valid(!portal)?;}
                    continue
                }
                valid(item.len()<LIMIT)?;
                item.push(b);
            }
        }
        valid(closed)?;
        if portal{
            let payload:Value=serde_json::from_slice(&envelope)?;
            let js=&payload["js"];
            valid(js.as_array().or_else(||js["data"].as_array()).is_some_and(Vec::is_empty))?;
            valid(js["error"].is_null()||js["error"]==0||js["error"]=="0"||js["error"]=="")?;
            let total=&js["total_items"];
            valid(total.is_null()||total.as_u64().or_else(||total.as_str()?.parse().ok())==Some(count))?;
        }
    }
}
