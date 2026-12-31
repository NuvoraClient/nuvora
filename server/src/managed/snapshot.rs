//! Compare each ordered catalog section with each profile's last successful
//! publication. Buffer bounded encrypted frames so even the first import
//! completes provider I/O before opening a publication transaction.
use super::manifest::{Changes, Manifest, identity};
use super::{Service, Target};
use crate::{Shared, api::*, ingest::Batch};
use serde_json::Value;
use std::collections::HashMap;
pub(crate) type Groups = HashMap<(String, String), i64>;
use sha2::{Digest, Sha256};
use tokio::{
    fs::File,
    io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt},
};

// The live stream contains both TV and radio. A legacy M3U fallback can
// interleave kinds and share URLs, so it always uses one whole-feed digest.
pub(super) type Sections = [bool; 3];
pub(crate) const ALL: Sections = [true; 3];

pub(super) fn changed(old: Option<&[String]>, new: Option<&[String]>) -> Sections {
    match (old, new) {
        (Some(a), Some(b)) if a == b => [false; 3],
        (Some(a), Some(b)) if a.len() == 3 && b.len() == 3 => std::array::from_fn(|i| a[i] != b[i]),
        _ => ALL,
    }
}

pub(crate) fn kinds(changed: Sections) -> Vec<&'static str> {
    let mut kinds = Vec::with_capacity(4);
    if changed[0] {
        kinds.extend(["live", "radio"]);
    }
    if changed[1] {
        kinds.push("vod");
    }
    if changed[2] {
        kinds.push("episode");
    }
    kinds
}

pub(super) struct Snapshot {
    pub groups: Groups,
    hashes: [Sha256; 3],
    section: usize,
    legacy: bool,
    file: File,
    data: Vec<u8>,
    prior_group: Option<(String, String, i64)>,
    frames: Vec<(usize, u64, usize)>,
    offset: u64,
    pub mixed: bool,
    pub compact: bool,
    pub repeated: bool,
    pub pipeline: bool,
    pub copy: Option<super::stage::Copy>,
    pub ready: Option<(super::stage::Stage, i32)>,
    pub received: usize,
}

impl Snapshot {
    pub(super) fn new(app: &Shared, revision: i32, mixed: bool) -> ApiResult<Self> {
        let mut hash = Sha256::new();
        if mixed {
            hash.update(b"managed-library-v1");
        } else {
            hash.update(b"xtream-sections-v1");
        }
        hash.update(revision.to_be_bytes());
        let file = File::from_std(tempfile::tempfile_in(&app.home)?);
        Ok(Self {
            groups: Groups::new(),
            hashes: std::array::from_fn(|_| hash.clone()),
            section: 0,
            legacy: false,
            file,
            data: Vec::with_capacity(544 * 1024),
            prior_group: None,
            frames: Vec::new(),
            offset: 0,
            mixed,
            compact: false,
            repeated: false,
            pipeline: false,
            copy: None,
            ready: None,
            received: 0,
        })
    }

    pub(super) async fn record(
        &mut self,
        app: &Shared,
        row: &mut Value,
        service: &Service,
        targets: &[Target],
        manifests: &mut [Manifest],
    ) -> ApiResult<()> {
        self.received += 1;
        if !self.compact && row["showRef"].is_string() && self.mixed {
            self.legacy = true;
        }
        let tag = row.as_object_mut().ok_or(INTERNAL)?.remove("xtreamSection");
        let section = match tag.as_ref().and_then(Value::as_str) {
            Some("live") => 0,
            Some("vod") => 1,
            Some("series") => 2,
            None if self.compact => match row["kind"].as_str() {
                Some("live" | "radio") => 0,
                _ if row["showRef"].is_string() => 2,
                _ => 1,
            },
            None if self.mixed => 0,
            None => {
                self.legacy = true;
                0
            }
            _ => return Err(INTERNAL),
        };
        if self.section != section {
            self.flush(app).await?;
            self.section = section;
        }
        let start = self.data.len();
        serde_json::to_writer(&mut self.data, &row).map_err(|_| INTERNAL)?;
        let line = &self.data[start..];
        let frame = u32::try_from(self.frames.len()).map_err(|_| INTERNAL)?;
        let mut prepared = None;
        if !self.legacy {
            let hash = Sha256::digest(line).into();
            for (target, manifest) in targets.iter().zip(manifests) {
                let key = identity(if self.compact { 0 } else { target.owner }, service.id, row)?;
                prepared = Some(key);
                manifest.record(section, key, &hash, frame).await?;
            }
            let kind = row["kind"].as_str().ok_or(INTERNAL)?;
            let group = row["group"].as_str().ok_or(INTERNAL)?;
            let position = row["groupOrder"]
                .as_i64()
                .unwrap_or(10001 + self.received as i64);
            if self
                .prior_group
                .as_ref()
                .is_none_or(|(k, g, pos)| k != kind || g != group || position < *pos)
            {
                self.groups
                    .entry((kind.into(), group.into()))
                    .and_modify(|n| *n = (*n).min(position))
                    .or_insert(position);
                self.prior_group = Some((kind.into(), group.into(), position));
            }
        }
        self.hashes[section].update(line);
        self.hashes[section].update(b"\n");
        self.data.push(b'\n');
        if self.data.len() >= 512 * 1024 {
            self.flush(app).await?;
        }
        if self.pipeline && self.received >= 8192 && section != 0 {
            self.pipeline = false;
            if let Some(stage) = super::stage::Stage::start(app).await? {
                let mut copy =
                    super::stage::Copy::new(stage, app, super::compact::Source::managed(service));
                {
                    use futures_util::TryStreamExt;
                    let all = super::Changes {
                        full: ALL,
                        ..Default::default()
                    };
                    let mut stream = std::pin::pin!(self.videos(app, service, &all));
                    while let Some(video) = stream.try_next().await? {
                        copy.push(video, None).await?;
                    }
                }
                self.file.seek(std::io::SeekFrom::End(0)).await?;
                self.copy = Some(copy);
            }
        } else if section != 0
            && let Some(copy) = self.copy.as_mut()
        {
            copy.push(row.take(), prepared).await?;
        }
        Ok(())
    }

    async fn flush(&mut self, app: &Shared) -> ApiResult<()> {
        if !self.data.is_empty() {
            let file = &mut self.file;
            let frame = app.vault.seal_bytes(std::mem::take(&mut self.data))?;
            file.write_all(&frame).await?;
            self.frames.push((self.section, self.offset, frame.len()));
            self.offset += frame.len() as u64;
        }
        Ok(())
    }

    pub(super) async fn share(
        &mut self,
        app: &Shared,
    ) -> ApiResult<(std::fs::File, Vec<(usize, u64, usize)>)> {
        self.flush(app).await?;
        self.file.flush().await?;
        Ok((
            self.file.try_clone().await?.into_std().await,
            self.frames.clone(),
        ))
    }

    pub(super) fn digest(&self) -> Vec<String> {
        self.hashes
            .iter()
            .take(if self.legacy { 1 } else { 3 })
            .map(|hash| hex::encode(hash.clone().finalize()))
            .collect()
    }

    // One authenticated frame at a time. Rescan only dirty frames on edits.
    pub(super) fn videos<'a>(
        &'a mut self,
        app: &'a Shared,
        service: &'a Service,
        change: &'a Changes,
    ) -> impl futures_util::Stream<Item = ApiResult<Value>> + 'a {
        async_stream::try_stream! {
        self.flush(app).await?;
        let mut previous=None;
        for (index,&(section,offset,size)) in self.frames.iter().enumerate() {
            if section==0 || !(change.full[section]||change.frames.contains(&(index as u32))) {continue}
            if previous!=Some(offset){self.file.seek(std::io::SeekFrom::Start(offset)).await?;}
            let mut frame=vec![0;size]; self.file.read_exact(&mut frame).await?;
            previous=Some(offset+size as u64);
            let plain=String::from_utf8(app.vault.open_bytes(frame)?).map_err(|_|INTERNAL)?;
            for line in plain.lines(){
                let row=serde_json::from_str(line).map_err(|_|INTERNAL)?;
                if change.includes(section,0,service.id,&row)?{yield row;}
            }
        }
        }
    }

    pub(super) async fn classic(
        mut self,
        app: &Shared,
        service: &Service,
        targets: &[Target],
        manifests: &mut [Manifest],
    ) -> ApiResult<Self> {
        self.flush(app).await?;
        let mut classic = Self::new(app, service.catalog_revision, self.mixed)?;
        self.file.rewind().await?;
        for (section, _, size) in self.frames {
            let mut frame = vec![0; size];
            self.file.read_exact(&mut frame).await?;
            let plain = String::from_utf8(app.vault.open_bytes(frame)?).map_err(|_| INTERNAL)?;
            for line in plain.lines() {
                let mut row: Value = serde_json::from_str(line).map_err(|_| INTERNAL)?;
                if !self.mixed {
                    row["xtreamSection"] = Value::from(["live", "vod", "series"][section]);
                }
                classic
                    .record(app, &mut row, service, targets, manifests)
                    .await?;
            }
        }
        Ok(classic)
    }

    pub(super) async fn replay(
        &mut self,
        app: &Shared,
        batches: &mut [Batch<'_>],
        changes: &[&Changes],
        service: &Service,
        targets: &[&Target],
    ) -> ApiResult<()> {
        if changes
            .iter()
            .all(|s| s.full == [false; 3] && s.keys.iter().all(|keys| keys.is_empty()))
        {
            return Ok(());
        }
        self.flush(app).await?;
        let file = &mut self.file;
        let mut cursor = None;
        for (index, &(section, offset, size)) in self.frames.iter().enumerate() {
            if !changes
                .iter()
                .any(|s| s.full[section] || s.frames.contains(&(index as u32)))
            {
                continue;
            }
            if cursor != Some(offset) {
                file.seek(std::io::SeekFrom::Start(offset)).await?;
            }
            let mut frame = vec![0; size];
            file.read_exact(&mut frame).await?;
            cursor = Some(offset + size as u64);
            let plain = String::from_utf8(app.vault.open_bytes(frame)?).map_err(|_| INTERNAL)?;
            for line in plain.lines() {
                let row: Value = serde_json::from_str(line).map_err(|_| INTERNAL)?;
                if let [batch] = batches
                    && changes[0].full[section]
                {
                    batch.push(row).await?;
                    continue;
                }
                for ((batch, changed), target) in batches.iter_mut().zip(changes).zip(targets) {
                    if changed.includes(
                        section,
                        if self.compact { 0 } else { target.owner },
                        service.id,
                        &row,
                    )? {
                        batch.push(row.clone()).await?;
                    }
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn a_legacy_fallback_or_changed_revision_replaces_every_kind() {
        let old = ["a".to_owned(), "b".to_owned(), "c".to_owned()];
        let mut next = old.clone();
        next[2].clear();
        assert_eq!(kinds(changed(Some(&old), Some(&next))), ["episode"]);
        assert_eq!(changed(Some(&old), Some(&old)), [false; 3]);
        assert_eq!(changed(None, None), ALL);
        assert_eq!(changed(Some(&old[..1]), Some(&old)), ALL);
        assert_eq!(changed(Some(&old), Some(&old[..1])), ALL);
        assert_eq!(
            changed(
                Some(&old),
                Some(&["x".to_owned(), "y".to_owned(), "z".to_owned()])
            ),
            ALL
        );
    }
}
