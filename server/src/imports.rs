//! Admission control is separate from the SQL pool. Never queue a new bulk
//! publication while holding a profile lock or an interactive connection.
use crate::Shared;
use serde_json::{Value, json};
use std::{
    sync::atomic::{AtomicU64, Ordering::Relaxed},
    time::{Duration, Instant},
};
use tokio::sync::{Mutex, MutexGuard};

#[derive(Default)]
pub struct Imports {
    pub reads: crate::managed::shared::Reads,
    pub stage_gate: std::sync::Arc<Mutex<()>>,
    pub transfer: std::sync::Arc<nuvora_providers::feeds::Transfer>,
    pub cleaned: AtomicU64,
    pub rebuild: AtomicU64,
    pub mapped: AtomicU64,
    pub skipped_blocks: AtomicU64,
    pub raw_bytes: AtomicU64,
    pub guide_skips: AtomicU64,
    pub alternate: AtomicU64,
    pub build: AtomicU64,
    pub index: AtomicU64,
    pub index_gate: Mutex<()>,
    pub index_wake: tokio::sync::Notify,
    pub background_index: AtomicU64,
    pub index_errors: AtomicU64,
    pub usable: AtomicU64,
    pub shared_reads: AtomicU64,
    pub delta_bytes: AtomicU64,
    pub cleanup: AtomicU64,
    pub shared: AtomicU64,
    pub generations: AtomicU64,
    writer: Mutex<()>,
    queued: AtomicU64,
    pressure: AtomicU64,
    pub spool: AtomicU64,
    pub download: AtomicU64,
    pub compare: AtomicU64,
    pub encode: AtomicU64,
    pub stage: AtomicU64,
    pub publish: AtomicU64,
    pub maintenance: AtomicU64,
    pub commit: AtomicU64,
    pub received: AtomicU64,
    pub unchanged: AtomicU64,
    pub added: AtomicU64,
    pub modified: AtomicU64,
    pub removed: AtomicU64,
    pub rebuilt: AtomicU64,
    pub missing: AtomicU64,
    pub churn: AtomicU64,
    pub skew: AtomicU64,
    pub conditional: AtomicU64,
}
pub struct Timer<'a>(&'a AtomicU64, Instant);
pub fn timer(counter: &AtomicU64) -> Timer<'_> {
    Timer(counter, Instant::now())
}
impl Drop for Timer<'_> {
    fn drop(&mut self) {
        self.0
            .fetch_add(self.1.elapsed().as_micros() as u64, Relaxed);
    }
}
impl Imports {
    pub async fn bulk(&self) -> MutexGuard<'_, ()> {
        let _queue = timer(&self.queued);
        self.writer.lock().await
    }
    pub fn feedback(&self, waited: Duration) {
        if waited >= Duration::from_millis(10) {
            self.pressure.store(8, Relaxed);
        }
    }
    pub fn spare(&self, app: &Shared) -> bool {
        self.pressure.load(Relaxed) == 0 && (app.db.size() < 7 || app.db.num_idle() > 1)
    }
    pub async fn pace(&self, app: &Shared) {
        if app.db.size() >= 7 && app.db.num_idle() == 0
            || self
                .pressure
                .try_update(Relaxed, Relaxed, |v| v.checked_sub(1))
                .is_ok()
        {
            tokio::time::sleep(Duration::from_millis(5)).await;
        } else {
            tokio::task::yield_now().await;
        }
    }
    pub fn counters(&self) -> Value {
        let ms = |v: &AtomicU64| v.load(Relaxed) / 1000;
        let wire = self.transfer.wire.load(Relaxed);
        let decoded = self.transfer.decoded.load(Relaxed);
        json!({
            "backgroundIndexMs":ms(&self.background_index),"indexFailures":self.index_errors.load(Relaxed),
            "lastUsableMs":self.usable.load(Relaxed),"sharedReads":self.shared_reads.load(Relaxed),"deltaSavedBytes":self.delta_bytes.load(Relaxed),
            "downloadBytes":wire,"decodedBytes":decoded,"savedBytes":decoded.saturating_sub(wire),
            "cleanedEntries":self.cleaned.load(Relaxed),"rebuildMs":ms(&self.rebuild),
            "compactEnabled":true, "mappedEntries":self.mapped.load(Relaxed), "skippedBlocks": self.skipped_blocks.load(Relaxed), "validatedBytes":self.raw_bytes.load(Relaxed), "unchangedGuides":self.guide_skips.load(Relaxed), "alternateEntries":self.alternate.load(Relaxed),"catalogBuildMs":ms(&self.build),"indexMs":ms(&self.index),"cleanupMs":ms(&self.cleanup),
            "sharedAssignments": self.shared.load(Relaxed),"generations":self.generations.load(Relaxed),
            "queueMs":ms(&self.queued),"providerMs":ms(&self.download),
            "spoolMs":ms(&self.spool),"comparisonMs":ms(&self.compare),"encodingMs":ms(&self.encode),
            "stagingMs":ms(&self.stage),"publicationMs":ms(&self.publish),
            "maintenanceMs":ms(&self.maintenance),"commitMs":ms(&self.commit),
            "received":self.received.load(Relaxed),"unchanged":self.unchanged.load(Relaxed),
            "added":self.added.load(Relaxed),"modified":self.modified.load(Relaxed),
            "removed":self.removed.load(Relaxed),"rebuilt":self.rebuilt.load(Relaxed),
            "notModified":self.conditional.load(Relaxed),
            "fallbacks":{"missingOrInvalid":self.missing.load(Relaxed),
                "highChurn":self.churn.load(Relaxed),"concentratedDuplicates":self.skew.load(Relaxed)}
        })
    }
}
