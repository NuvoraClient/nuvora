//! Compare each ordered Xtream section with each profile's last successful
//! publication. Buffer bounded encrypted frames only when a prior catalog
//! could match. A changed section can be staged without a second download.
use crate::{Shared, api::*, ingest::Batch};
use serde_json::Value;
use sha2::{Digest, Sha256};
use tokio::{
    fs::File,
    io::{AsyncBufReadExt, AsyncSeekExt, AsyncWriteExt, BufReader},
};

// The live stream contains both TV and radio. A legacy M3U fallback can
// interleave kinds and share URLs, so it always uses one whole-feed digest.
pub(super) type Sections = [bool; 3];
pub(super) const ALL: Sections = [true; 3];

pub(super) fn changed(old: Option<&[String]>, new: Option<&[String]>) -> Sections {
    match (old, new) {
        (Some(a), Some(b)) if a == b => [false; 3],
        (Some(a), Some(b)) if a.len() == 3 && b.len() == 3 => std::array::from_fn(|i| a[i] != b[i]),
        _ => ALL,
    }
}

pub(super) fn kinds(changed: Sections) -> Vec<&'static str> {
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
    hashes: [Sha256; 3],
    section: usize,
    legacy: bool,
    file: Option<File>,
    data: String,
    frames: Vec<usize>,
}

impl Snapshot {
    pub(super) fn new(app: &Shared, revision: i32, compare: bool) -> ApiResult<Self> {
        let mut hash = Sha256::new();
        hash.update(b"xtream-sections-v1");
        hash.update(revision.to_be_bytes());
        let file = if compare {
            Some(File::from_std(tempfile::tempfile_in(&app.home)?))
        } else {
            None
        };
        Ok(Self {
            hashes: std::array::from_fn(|_| hash.clone()),
            section: 0,
            legacy: false,
            file,
            data: String::new(),
            frames: Vec::new(),
        })
    }

    pub(super) async fn record(&mut self, app: &Shared, row: &mut Value) -> ApiResult<bool> {
        let tag = row.as_object_mut().ok_or(INTERNAL)?.remove("xtreamSection");
        let section = match tag.as_ref().and_then(Value::as_str) {
            Some("live") => 0,
            Some("vod") => 1,
            Some("series") => 2,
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
        let line = row.to_string();
        self.hashes[section].update(line.as_bytes());
        self.hashes[section].update(b"\n");
        if self.file.is_none() {
            return Ok(false);
        }
        self.data.push_str(&line);
        self.data.push('\n');
        if self.data.len() >= 512 * 1024 {
            self.flush(app).await?;
        }
        Ok(true)
    }

    async fn flush(&mut self, app: &Shared) -> ApiResult<()> {
        if let Some(file) = &mut self.file
            && !self.data.is_empty()
        {
            let frame = app.vault.seal(&self.data)?;
            file.write_all(frame.as_bytes()).await?;
            file.write_all(b"\n").await?;
            self.data.clear();
            self.frames.push(self.section);
        }
        Ok(())
    }

    pub(super) fn digest(&self) -> Vec<String> {
        self.hashes
            .iter()
            .take(if self.legacy { 1 } else { 3 })
            .map(|hash| hex::encode(hash.clone().finalize()))
            .collect()
    }

    pub(super) async fn replay(
        mut self,
        app: &Shared,
        batches: &mut [Batch<'_>],
        changes: &[Sections],
    ) -> ApiResult<()> {
        if self.file.is_none() || changes.iter().all(|s| *s == [false; 3]) {
            return Ok(());
        }
        self.flush(app).await?;
        let mut file = self.file.ok_or(INTERNAL)?;
        file.rewind().await?;
        let mut lines = BufReader::new(file).lines();
        for section in self.frames {
            let frame = lines.next_line().await?.ok_or(INTERNAL)?;
            if !changes.iter().any(|s| s[section]) {
                continue;
            }
            let plain = app.vault.open(&frame)?;
            for line in plain.lines() {
                let row: Value = serde_json::from_str(line).map_err(|_| INTERNAL)?;
                for (batch, changed) in batches.iter_mut().zip(changes) {
                    if changed[section] {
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
