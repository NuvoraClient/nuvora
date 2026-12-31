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
    buffer: Vec<u8>,
    send: tokio::sync::mpsc::Sender<Vec<u8>>,
    written: tokio::task::JoinHandle<Result<(File, Vec<usize>)>>,
}
impl Section {
    fn new(app: &Shared, dependency: &str, etag: Option<&str>) -> Result<Self> {
        let mut file = File::from_std(tempfile::tempfile_in(&app.home)?);
        let app = app.clone();
        // Keep at most one pending frame behind the writer. A failed read
        // drops the sender. Replay waits for every authenticated write.
        let (send, mut recv) = tokio::sync::mpsc::channel::<Vec<u8>>(1);
        let written = tokio::spawn(async move {
            let mut sizes = Vec::new();
            while let Some(frame) = recv.recv().await {
                let sealed = app
                    .vault
                    .seal_bytes(frame)
                    .map_err(|_| anyhow::anyhow!("Catalog encryption failed"))?;
                file.write_all(&sealed).await?;
                sizes.push(sealed.len());
            }
            file.flush().await?;
            Ok((file, sizes))
        });
        Ok(Self {
            dependency: dependency.to_owned(),
            etag: etag.map(str::to_owned),
            buffer: Vec::new(),
            send,
            written,
        })
    }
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
        block: &'a Block,
    ) -> BoxFuture<'a, Result<()>> {
        Box::pin(async move {
            let section = match self.sections.entry(name) {
                std::collections::hash_map::Entry::Occupied(e) => e.into_mut(),
                std::collections::hash_map::Entry::Vacant(e) => {
                    e.insert(Section::new(&self.app, dependency, etag)?)
                }
            };
            let b = &mut section.buffer;
            b.extend_from_slice(&(block.bytes().len() as u32).to_le_bytes());
            b.extend_from_slice(block.bytes());
            if b.len() >= 512 * 1024 {
                section
                    .send
                    .send(std::mem::take(b))
                    .await
                    .map_err(|_| anyhow::anyhow!("Catalog write failed"))?;
            }
            Ok(())
        })
    }
    fn take(&mut self, name: &str, dependency: &str) -> Option<(Blocks, Option<String>)> {
        let Section {
            dependency: original,
            etag,
            written,
            buffer,
            send,
        } = self.sections.remove(name)?;
        if original != dependency {
            return None;
        }
        drop(send);
        let app = self.app.clone();
        Some((
            Box::pin(async_stream::try_stream! {
                let (mut file,sizes)=written.await??;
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
                        let size=length(&mut b)?;
                        yield Block::replay(take(&mut b,size)?)?;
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
