//! The provider does not offer a change feed. Partition fixed-width digests
//! while parsing, then compare only the buckets whose ordered input changed.
//! The scratch file contains only SHA-256 values, never provider data.
use super::{
    Target,
    snapshot::{ALL, Sections},
};
use crate::{Shared, api::*, ingest};
use serde_json::Value;
use sha2::{Digest, Sha256};
use sqlx::PgConnection;
use std::collections::{HashMap, HashSet};
use tokio::{
    fs::File,
    io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt},
};

type Key = [u8; 32];
const PARTS: usize = 64;
const SLOTS: usize = PARTS * PARTS;
// The frame number is local to a single encrypted download. Persist only
// identities and metadata fingerprints. Compact catalogs retain the full
// address identity and 16 bytes for change detection. Integrity checks on
// the frame, ordered feed and stored bucket always use the entire digest.
const BLOCK: usize = 68 * 512;

pub(crate) fn identity(owner: i32, connection: i32, row: &Value) -> ApiResult<Key> {
    let input = if let Some(reference) = row["showRef"].as_str() {
        format!("{owner}|xtream/{connection}/{reference}")
    } else if row.get("formats").is_none() {
        let url = row["url"].as_str().ok_or(INTERNAL)?;
        format!("{owner}|{connection}|{url}")
    } else {
        format!("{owner}|{connection}|{}", ingest::address(row)?)
    };
    Ok(Sha256::digest(input.as_bytes()).into())
}
fn slot(key: &[u8]) -> usize {
    u16::from_be_bytes([key[0], key[1]]) as usize % SLOTS
}

#[derive(Default)]
struct Partition {
    buffer: Vec<u8>,
    blocks: Vec<(u64, usize)>,
}
#[derive(Default)]
struct Section {
    parts: Vec<Partition>,
    rows: usize,
    oversized: bool,
    present: Vec<bool>,
    dirty: Vec<i16>,
}
pub(crate) struct Manifest {
    patches: Vec<(i16, i16, Vec<u8>)>,
    width: usize,
    file: File,
    offset: u64,
    sections: [Section; 3],
}
#[derive(Default)]
pub(crate) struct Changes {
    pub full: Sections,
    pub keys: [HashSet<Key>; 3],
    pub mixed: bool,
    pub frames: HashSet<u32>,
    pub added: u64,
    pub modified: u64,
    pub removed: u64,
}
impl Changes {
    pub fn includes(&self, section: usize, owner: i32, id: i32, row: &Value) -> ApiResult<bool> {
        Ok(self.full[section]
            || (!self.keys[section].is_empty()
                && self.keys[section].contains(&identity(owner, id, row)?)))
    }
    pub fn names(&self, section: usize) -> Vec<String> {
        self.keys[section].iter().map(hex::encode).collect()
    }
}
impl Manifest {
    pub fn total(&self, sections: Sections) -> usize {
        self.sections
            .iter()
            .zip(sections)
            .filter(|(_, enabled)| *enabled)
            .map(|(s, _)| s.rows)
            .sum()
    }
    pub fn new(app: &Shared, compact: bool) -> ApiResult<Self> {
        Ok(Self {
            patches: vec![],
            width: if compact { 48 } else { 64 },
            file: File::from_std(tempfile::tempfile_in(&app.home)?),
            offset: 0,
            sections: Default::default(),
        })
    }
    pub async fn record(
        &mut self,
        section: usize,
        key: Key,
        value: &Key,
        frame: u32,
    ) -> ApiResult<()> {
        let part = slot(&key) / PARTS;
        let state = &mut self.sections[section];
        state.rows += 1;
        if state.oversized {
            return Ok(());
        }
        if state.parts.is_empty() {
            state.parts.resize_with(PARTS, Partition::default);
            state.present.resize(SLOTS, false);
        }
        state.present[slot(&key)] = true;
        let p = &mut state.parts[part];
        p.buffer.extend_from_slice(&key);
        p.buffer.extend_from_slice(value);
        p.buffer.extend_from_slice(&frame.to_be_bytes());
        if p.buffer.len() >= BLOCK {
            // A provider may repeat the same item a million times. Keep
            // working sets below 4 MiB per partition in that case.
            if p.blocks.len() >= 119 {
                state.oversized = true;
                state.parts.clear();
                return Ok(());
            }
            self.file.write_all(&p.buffer).await?;
            p.blocks.push((self.offset, p.buffer.len()));
            self.offset += p.buffer.len() as u64;
            p.buffer.clear();
        }
        Ok(())
    }
    async fn buckets(
        &mut self,
        section: usize,
        part: usize,
        mut frames: Option<&mut [Vec<u32>]>,
    ) -> ApiResult<Vec<Vec<u8>>> {
        let mut rows = vec![Vec::new(); PARTS];
        let mut block = vec![0; BLOCK];
        let mut unpack = |data: &[u8]| {
            for entry in data.as_chunks::<68>().0 {
                let pos = slot(entry) % PARTS;
                rows[pos].extend_from_slice(&entry[..self.width]);
                if let Some(f) = frames.as_deref_mut() {
                    f[pos].push(u32::from_be_bytes(entry[64..].try_into().unwrap()));
                }
            }
        };
        if let Some(p) = self.sections[section].parts.get(part) {
            for &(offset, len) in &p.blocks {
                self.file.seek(std::io::SeekFrom::Start(offset)).await?;
                self.file.read_exact(&mut block[..len]).await?;
                unpack(&block[..len]);
            }
            unpack(&p.buffer);
        }
        Ok(rows)
    }
    // Duplicates, including alternate groups, require the normal staging
    // rules. Detect them before entering the publication transaction.
    pub async fn unique(&mut self) -> ApiResult<bool> {
        Ok(self.video_repeats().await? == Some(false))
    }

    // Repeated videos can share the compact catalog. Live, cross-kind or
    // repeated series references require the full membership publisher.
    pub(super) async fn video_repeats(&mut self) -> ApiResult<Option<bool>> {
        let mut repeated = false;
        if self.sections.iter().any(|s| s.oversized) {
            return Ok(None);
        }
        // A legacy M3U may list one URL in both live and video sections.
        for part in 0..PARTS {
            let mut seen = HashMap::new();
            for section in 0..3 {
                if self.sections[section].rows == 0 {
                    continue;
                }
                for bucket in self.buckets(section, part, None).await? {
                    for entry in bucket.chunks_exact(self.width) {
                        let key: Key = entry[..32].try_into().unwrap();
                        if let Some(prior) = seen.insert(key, section) {
                            if prior != 1 || section != 1 {
                                return Ok(None);
                            }
                            repeated = true;
                        }
                    }
                }
            }
        }
        Ok(Some(repeated))
    }
    // The raw block check has proven that every accepted identity and its
    // group still occupy the same position. Merge only the affected buckets.
    pub(crate) async fn patch(&mut self, app: &Shared, list: i32) -> ApiResult<Option<Changes>> {
        let mut changes = Changes::default();
        for index in 0..3 {
            if self.sections[index].rows == 0 {
                continue;
            }
            let mut updates = HashMap::new();
            for part in 0..PARTS {
                if self.sections[index].parts[part].buffer.is_empty()
                    && self.sections[index].parts[part].blocks.is_empty()
                {
                    continue;
                }
                let mut frames = vec![Vec::new(); PARTS];
                for (pos, records) in self
                    .buckets(index, part, Some(&mut frames))
                    .await?
                    .iter()
                    .enumerate()
                {
                    if records.is_empty() {
                        continue;
                    }
                    let slot = (part * PARTS + pos) as i16;
                    updates.insert(slot, (records.clone(), std::mem::take(&mut frames[pos])));
                }
            }
            let slots = updates.keys().copied().collect::<Vec<_>>();
            let previous=sqlx::query_as::<_,(i16,Vec<u8>,Vec<u8>)>("SELECT slot,digest,entries FROM refresh_buckets WHERE playlist=$1 AND section=$2 AND slot=ANY($3)")
                .bind(list).bind(index as i16).bind(slots).fetch_all(&app.db).await?;
            if previous.len() != updates.len() {
                return Ok(None);
            }
            for (slot, hash, mut bucket) in previous {
                if Sha256::digest(&bucket)[..] != hash[..]
                    || !bucket.len().is_multiple_of(self.width)
                {
                    return Ok(None);
                }
                let (data, frames) = updates.remove(&slot).ok_or(INTERNAL)?;
                let mut dirty = false;
                for (row, frame) in data.chunks_exact(self.width).zip(frames) {
                    let Some(old) = bucket
                        .chunks_exact_mut(self.width)
                        .find(|x| x[..32] == row[..32])
                    else {
                        return Ok(None);
                    };
                    if old != row {
                        old.copy_from_slice(row);
                        changes.keys[index].insert(row[..32].try_into().unwrap());
                        changes.frames.insert(frame);
                        changes.modified += 1;
                        dirty = true;
                    }
                }
                if dirty {
                    self.patches.push((index as i16, slot, bucket));
                }
            }
        }
        Ok(Some(changes))
    }
    pub async fn compare(
        &mut self,
        app: &Shared,
        target: &Target,
        changed: Sections,
    ) -> ApiResult<Changes> {
        use std::sync::atomic::Ordering::Relaxed;
        if !target.comparable {
            if target.id.is_some() {
                app.imports.missing.fetch_add(1, Relaxed);
            }
            return Ok(Changes {
                full: ALL,
                ..Default::default()
            });
        }
        let id = target.id.ok_or(INTERNAL)?;
        let mut result = Changes::default();
        for (index, modified) in changed.into_iter().enumerate() {
            if !modified {
                continue;
            }
            let hashes = sqlx::query_as::<_, (i16, Vec<u8>)>(
                "SELECT slot,digest FROM refresh_buckets WHERE playlist=$1 AND section=$2",
            )
            .bind(id)
            .bind(index as i16)
            .fetch_all(&app.db)
            .await?
            .into_iter()
            .collect::<HashMap<_, _>>();
            if self.sections[index].oversized
                || target.counts.get(index) != Some(&(hashes.len() as i32))
            {
                if self.sections[index].oversized {
                    app.imports.skew.fetch_add(1, Relaxed);
                } else {
                    app.imports.missing.fetch_add(1, Relaxed);
                }
                result.full[index] = true;
                continue;
            }
            // A small series section can share a generation with a million
            // movies. A handful of removals must not rebuild those movies.
            let threshold = if self.width == 48 {
                self.sections[index].rows.max(1280)
            } else {
                self.sections[index].rows.max(1)
            };
            let keys = &mut result.keys[index];
            let mut added = 0;
            let mut modified = 0;
            let mut removed = 0;
            for part in 0..PARTS {
                let mut frames = vec![Vec::new(); PARTS];
                let new = self.buckets(index, part, Some(&mut frames)).await?;
                let mut dirty = vec![];
                for (pos, data) in new.iter().enumerate() {
                    let slot = (part * PARTS + pos) as i16;
                    if hashes.get(&slot).map_or(!data.is_empty(), |hash| {
                        Sha256::digest(data)[..] != hash[..]
                    }) {
                        dirty.push(slot);
                    }
                }
                if dirty.is_empty() {
                    continue;
                }
                let old=sqlx::query_as::<_,(i16,Vec<u8>)>("SELECT slot,entries FROM refresh_buckets WHERE playlist=$1 AND section=$2 AND slot=ANY($3)")
                  .bind(id).bind(index as i16).bind(&dirty).fetch_all(&app.db).await?.into_iter().collect::<HashMap<_,_>>();
                for &slot in &dirty {
                    let previous = old.get(&slot).map(Vec::as_slice).unwrap_or_default();
                    if !previous.len().is_multiple_of(self.width)
                        || hashes
                            .get(&slot)
                            .is_some_and(|h| Sha256::digest(previous)[..] != h[..])
                    {
                        result.full[index] = true;
                        break;
                    }
                    let position = slot as usize % PARTS;
                    let current = &new[position];
                    let (a, m, r) = differences(previous, current, keys, self.width);
                    added += a;
                    modified += m;
                    removed += r;
                    for (pair, frame) in current.chunks_exact(self.width).zip(&frames[position]) {
                        if keys.contains(&pair[..32]) {
                            result.frames.insert(*frame);
                        }
                    }
                }
                self.sections[index].dirty.extend(dirty);
                if result.full[index] || keys.len() * 5 >= threshold {
                    if result.full[index] {
                        app.imports.missing.fetch_add(1, Relaxed);
                    } else {
                        app.imports.churn.fetch_add(1, Relaxed);
                    }
                    keys.clear();
                    result.full[index] = true;
                    break;
                }
            }
            if !result.full[index] {
                result.added += added;
                result.modified += modified;
                result.removed += removed;
            }
        }
        Ok(result)
    }

    pub async fn publish(
        &mut self,
        db: &mut PgConnection,
        id: i32,
        revision: i32,
        changes: &Changes,
    ) -> ApiResult<()> {
        if !self.patches.is_empty() {
            let mut parts = vec![];
            let mut slots = vec![];
            let mut bodies = vec![];
            for (part, slot, bytes) in self.patches.drain(..) {
                parts.push(part);
                slots.push(slot);
                bodies.push(bytes);
            }
            sqlx::query(
                "UPDATE refresh_buckets b SET entries=v.body,digest=sha256(v.body)
                 FROM unnest($2::smallint[],$3::smallint[],$4::bytea[]) v(part,slot,body)
                 WHERE b.playlist=$1 AND b.section=v.part AND b.slot=v.slot",
            )
            .bind(id)
            .bind(parts)
            .bind(slots)
            .bind(bodies)
            .execute(db)
            .await?;
            return Ok(());
        }
        if changes.full == [false; 3] && self.sections.iter().all(|s| s.dirty.is_empty()) {
            return Ok(());
        }
        for index in 0..3 {
            let full = changes.full[index];
            if full {
                sqlx::query("DELETE FROM refresh_buckets WHERE playlist=$1 AND section=$2")
                    .bind(id)
                    .bind(index as i16)
                    .execute(&mut *db)
                    .await?;
            }
            if self.sections[index].parts.is_empty() {
                continue;
            }
            for part in 0..PARTS {
                if !full
                    && !self.sections[index]
                        .dirty
                        .iter()
                        .any(|&s| s as usize / PARTS == part)
                {
                    continue;
                }
                let rows = self.buckets(index, part, None).await?;
                let mut removed = vec![];
                let mut slots = vec![];
                let mut digests: Vec<Vec<u8>> = vec![];
                let mut entries = vec![];
                for (pos, data) in rows.into_iter().enumerate() {
                    let slot = (part * PARTS + pos) as i16;
                    if !full && !self.sections[index].dirty.contains(&slot) {
                        continue;
                    }
                    if data.is_empty() {
                        if !full {
                            removed.push(slot);
                        }
                    } else {
                        slots.push(slot);
                        digests.push(Sha256::digest(&data).to_vec());
                        entries.push(data);
                    }
                }
                if !removed.is_empty() {
                    sqlx::query("DELETE FROM refresh_buckets WHERE playlist=$1 AND section=$2 AND slot=ANY($3)")
                        .bind(id).bind(index as i16).bind(removed).execute(&mut *db).await?;
                }
                if !slots.is_empty() {
                    sqlx::query("INSERT INTO refresh_buckets SELECT $1,$2,x.* FROM unnest($3::smallint[],$4::bytea[],$5::bytea[]) x
                        ON CONFLICT(playlist,section,slot) DO UPDATE SET digest=excluded.digest,entries=excluded.entries")
                        .bind(id).bind(index as i16).bind(slots).bind(digests).bind(entries).execute(&mut *db).await?;
                }
            }
        }
        // Missing buckets must never turn removals into invisible changes.
        let counts = self
            .sections
            .iter()
            .map(|s| {
                if s.oversized {
                    -1
                } else {
                    s.present.iter().filter(|&&v| v).count() as i32
                }
            })
            .collect::<Vec<_>>();
        sqlx::query("UPDATE playlists SET refresh_revision=$2,refresh_counts=$3 WHERE id=$1 AND (refresh_revision,refresh_counts) IS DISTINCT FROM ($2,$3)")
            .bind(id).bind(revision).bind(counts).execute(db).await?;
        Ok(())
    }
}

// Ordering matters within an identity (one stream can have many categories).
// Reordering unrelated identities must not cause membership rewrites.
fn differences(old: &[u8], new: &[u8], keys: &mut HashSet<Key>, width: usize) -> (u64, u64, u64) {
    fn grouped(input: &[u8], width: usize) -> HashMap<Key, Vec<&[u8]>> {
        let mut map = HashMap::<Key, Vec<_>>::new();
        for record in input.chunks_exact(width) {
            let (key, hash) = record.split_at(32);
            map.entry(key.try_into().unwrap()).or_default().push(hash);
        }
        map
    }
    let mut previous = grouped(old, width);
    let mut added = 0;
    let mut modified = 0;
    for (key, hashes) in grouped(new, width) {
        match previous.remove(&key) {
            Some(old) if old == hashes => continue,
            Some(_) => modified += 1,
            None => added += 1,
        }
        keys.insert(key);
    }
    let removed = previous.len() as u64;
    keys.extend(previous.into_keys());
    (added, modified, removed)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn compare_duplicates_in_order_and_detect_deletions() {
        let old = [[1; 32], [2; 32], [3; 32], [4; 32], [1; 32], [5; 32]].concat();
        let new = [[3; 32], [4; 32], [1; 32], [2; 32], [1; 32], [5; 32]].concat();
        let mut keys = HashSet::new();
        differences(&old, &new, &mut keys, 64);
        assert!(keys.is_empty());
        differences(
            &old,
            &[[1; 32], [5; 32], [1; 32], [2; 32], [6; 32], [7; 32]].concat(),
            &mut keys,
            64,
        );
        assert_eq!(keys, HashSet::from([[1; 32], [3; 32], [6; 32]]));
    }
}
