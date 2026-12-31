//! Keep raw Xtream blocks only until the sparse comparison succeeds or
//! replays. Group small blocks into authenticated frames on an anonymous file.
use crate::Shared;
use anyhow::{Result, ensure};
use futures_util::future::BoxFuture;
use nuvora_providers::xtream::{Block, Blocks, Replay};
use std::collections::HashMap;
use tokio::{
    fs::File,
    io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt},
};

struct Section {
    dependency: String,
    etag: Option<String>,
    file: File,
    buffer: Vec<u8>,
    sizes: Vec<usize>,
}
pub struct Cache {
    app: Shared,
    sections: HashMap<&'static str, Section>,
}
impl Cache {
    pub fn new(app: Shared) -> Self {
        Self {
            app,
            sections: HashMap::new(),
        }
    }
}
impl Replay for Cache {
    fn save<'a>(
        &'a mut self,
        name: &'static str,
        dependency: &'a str,
        etag: Option<&'a str>,
        (digest, rows): &'a Block,
    ) -> BoxFuture<'a, Result<()>> {
        Box::pin(async move {
            let section = match self.sections.entry(name) {
                std::collections::hash_map::Entry::Occupied(e) => e.into_mut(),
                std::collections::hash_map::Entry::Vacant(e) => e.insert(Section {
                    dependency: dependency.to_owned(),
                    etag: etag.map(str::to_owned),
                    file: File::from_std(tempfile::tempfile_in(&self.app.home)?),
                    buffer: Vec::new(),
                    sizes: Vec::new(),
                }),
            };
            let b = &mut section.buffer;
            b.extend_from_slice(digest.as_bytes());
            b.extend_from_slice(&(rows.len() as u32).to_le_bytes());
            for row in rows {
                b.extend_from_slice(&(row.len() as u32).to_le_bytes());
                b.extend_from_slice(row);
            }
            if b.len() >= 512 * 1024 {
                let sealed = self
                    .app
                    .vault
                    .seal_bytes(std::mem::take(b))
                    .map_err(|_| anyhow::anyhow!("Catalog encryption failed"))?;
                section.file.write_all(&sealed).await?;
                section.sizes.push(sealed.len());
            }
            Ok(())
        })
    }
    fn take(&mut self, name: &str, dependency: &str) -> Option<(Blocks, Option<String>)> {
        let Section {
            dependency: original,
            etag,
            mut file,
            buffer,
            sizes,
        } = self.sections.remove(name)?;
        if original != dependency {
            return None;
        }
        let app = self.app.clone();
        Some((
            Box::pin(async_stream::try_stream! {
                file.rewind().await?;
                let mut tail=Some(buffer);
                for size in sizes.into_iter().map(Some).chain([None]){
                    let bytes=if let Some(size)=size{
                        let mut sealed=vec![0;size];
                        file.read_exact(&mut sealed).await?;
                        app.vault.open_bytes(sealed).map_err(|_|anyhow::anyhow!("Invalid catalog frame"))?
                    }else{tail.take().unwrap()};
                    let mut b=bytes.as_slice();
                    while !b.is_empty(){
                        let digest=std::str::from_utf8(take(&mut b,64)?)?.to_owned();
                        let count=length(&mut b)?;
                        if !(1..=256).contains(&count){Err(anyhow::anyhow!("Invalid block length"))?;}
                        let mut rows=Vec::with_capacity(count);
                        for _ in 0..count{
                            let len=length(&mut b)?;
                            rows.push(take(&mut b,len)?.to_vec());
                        }
                        yield (digest,rows)
                    }
                }
            }),
            etag,
        ))
    }
}
fn length(b: &mut &[u8]) -> Result<usize> {
    Ok(u32::from_le_bytes(take(b, 4)?.try_into()?) as usize)
}
fn take<'a>(b: &mut &'a [u8], size: usize) -> Result<&'a [u8]> {
    ensure!(b.len() >= size, "Truncated catalog frame");
    let (head, rest) = b.split_at(size);
    *b = rest;
    Ok(head)
}
