//! Coalesce only overlapping, identical provider reads. The encrypted spool
//! is already needed by the publisher. Followers read by offset and compute
//! their own identities, manifests, grants and catalog revisions.
use super::{Service, Target, manifest::Manifest, snapshot::Snapshot};
use crate::{Shared, api::*};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
};
use tokio::sync::oneshot;

type Key = [u8; 32];
type Waiter = oneshot::Sender<Arc<Download>>;
#[derive(Default)]
pub(crate) struct Reads(Mutex<HashMap<Key, Vec<Waiter>>>);
pub(super) struct Leader<'a> {
    registry: &'a Reads,
    key: Key,
    completed: bool,
}
pub(super) enum Read<'a> {
    Single,
    Lead(Leader<'a>),
    Join(oneshot::Receiver<Arc<Download>>),
}

fn key(service: &Service, validator: Option<&str>, compact: bool) -> ApiResult<Key> {
    let mut hash = Sha256::new();
    serde_json::to_writer(
        &mut hash,
        &(
            &service.kind,
            &service.endpoint,
            service.parts,
            service.lan,
            validator,
            compact,
        ),
    )
    .map_err(|_| INTERNAL)?;
    Ok(hash.finalize().into())
}
impl Reads {
    pub(super) fn begin(
        &self,
        service: &Service,
        validator: Option<&str>,
        compact: bool,
        replay: bool,
    ) -> ApiResult<Read<'_>> {
        if replay
            || !matches!(
                service.kind.as_str(),
                "m3u" | "xtream" | "plex" | "jellyfin" | "emby"
            )
        {
            return Ok(Read::Single);
        }
        let key = key(service, validator, compact)?;
        let mut map = self.0.lock().map_err(|_| INTERNAL)?;
        if let Some(readers) = map.get_mut(&key) {
            readers.retain(|r| !r.is_closed());
            if readers.len() >= 16 {
                return Err(Error(503, "Too many simultaneous imports"));
            }
            let (tx, rx) = oneshot::channel();
            readers.push(tx);
            return Ok(Read::Join(rx));
        }
        map.insert(key, Vec::new());
        Ok(Read::Lead(Leader {
            registry: self,
            key,
            completed: false,
        }))
    }
}
impl Drop for Leader<'_> {
    fn drop(&mut self) {
        if !self.completed
            && let Ok(mut map) = self.registry.0.lock()
        {
            map.remove(&self.key);
        }
    }
}
pub(super) struct Download {
    file: Arc<std::fs::File>,
    frames: Vec<(usize, u64, usize)>,
    pub tag: Option<String>,
    pub skipped: bool,
    pub partial: bool,
    pub retry: bool,
}
impl Leader<'_> {
    pub async fn finish(
        mut self,
        app: &Shared,
        feed: &mut Snapshot,
        tag: &Option<String>,
        skipped: bool,
        partial: bool,
        retry: bool,
    ) -> ApiResult<()> {
        // Stop accepting readers before flushing. Never leave completed work
        // available to the next refresh. Drop wakes waiters on cancellation.
        let readers = self
            .registry
            .0
            .lock()
            .map_err(|_| INTERNAL)?
            .remove(&self.key)
            .ok_or(INTERNAL)?;
        self.completed = true;
        drop(self);
        if readers.is_empty() {
            return Ok(());
        }
        let (file, frames) = feed.share(app).await?;
        let data = Arc::new(Download {
            file: Arc::new(file),
            frames,
            tag: tag.clone(),
            skipped,
            partial,
            retry,
        });
        for reader in readers {
            let _ = reader.send(data.clone());
        }
        Ok(())
    }
}
impl Download {
    pub async fn replay(
        &self,
        app: &Shared,
        service: &Service,
        targets: &[Target],
        feed: &mut Snapshot,
        manifests: &mut [Manifest],
    ) -> ApiResult<()> {
        for &(section, offset, size) in &self.frames {
            let file = self.file.clone();
            let frame = tokio::task::spawn_blocking(move || {
                let mut bytes = vec![0u8; size];
                let mut n = 0;
                while n < size {
                    let got = rustix::io::pread(&*file, &mut bytes[n..], offset + n as u64)
                        .map_err(|_| INTERNAL)?;
                    if got == 0 {
                        return Err(INTERNAL);
                    }
                    n += got;
                }
                Ok(bytes)
            })
            .await
            .map_err(|_| INTERNAL)??;
            let plain = String::from_utf8(app.vault.open_bytes(frame)?).map_err(|_| INTERNAL)?;
            for line in plain.lines() {
                let mut row: serde_json::Value =
                    serde_json::from_str(line).map_err(|_| INTERNAL)?;
                if service.kind == "xtream" {
                    row["xtreamSection"] =
                        serde_json::Value::from(["live", "vod", "series"][section]);
                }
                feed.record(app, &mut row, service, targets, manifests)
                    .await?;
            }
        }
        app.imports
            .shared_reads
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn no_reuse_across_changed_requests_or_finished_downloads() {
        let reads = Reads::default();
        let mut service = Service {
            identity: "a".into(),
            id: 1,
            revision: 1,
            catalog_revision: 1,
            label: "a".into(),
            parts: 2,
            kind: "xtream".into(),
            endpoint: serde_json::json!({"url":"https://provider.invalid","password":"one"}),
            lan: false,
        };
        let read = reads.begin(&service, None, true, false).unwrap();
        assert!(matches!(read, Read::Lead(_)));
        service.id = 2;
        assert!(matches!(
            reads.begin(&service, None, true, false),
            Ok(Read::Join(_))
        ));
        assert!(matches!(
            reads.begin(&service, Some("other"), true, false),
            Ok(Read::Lead(_))
        ));
        assert!(matches!(
            reads.begin(&service, None, true, true),
            Ok(Read::Single)
        ));
        service.lan = true;
        assert!(matches!(
            reads.begin(&service, None, true, false),
            Ok(Read::Lead(_))
        ));
        service.lan = false;
        service.parts = 6;
        assert!(matches!(
            reads.begin(&service, None, true, false),
            Ok(Read::Lead(_))
        ));
        service.parts = 2;
        service.endpoint["password"] = serde_json::json!("two");
        assert!(matches!(
            reads.begin(&service, None, true, false),
            Ok(Read::Lead(_))
        ));
        drop(read);
        service.endpoint["password"] = serde_json::json!("one");
        assert!(matches!(
            reads.begin(&service, None, true, false),
            Ok(Read::Lead(_))
        ));
    }
}
