import { Activity, RefreshCw, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import type { ServerOverview } from "../../core/overview.ts";
import { api, message } from "../../packages/api/client.ts";
import { dashboardTime } from "./clock.tsx";
import { RefreshProgress, useRefreshJobs } from "./refresh-progress.tsx";

function size(bytes: number) {
  const units = ["B", "KiB", "MiB", "GiB", "TiB", "PiB"];
  let i = 0;
  let value = bytes;
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024;
    i++;
  }
  return `${value.toLocaleString(undefined, { maximumFractionDigits: 1 })}\u00a0${units[i]}`;
}

function duration(seconds: number) {
  if (seconds < 60) return `${seconds}s`;
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  if (hours >= 24) return `${Math.floor(hours / 24)}d ${hours % 24}h`;
  return hours ? `${hours}h ${minutes}m` : `${minutes}m`;
}

function elapsed(ms: number) {
  return ms < 1000 ? `${ms} ms` : duration(Math.round(ms / 1000));
}

function Metrics({ values }: { values: Record<string, string | number> }) {
  return (
    <dl className="metrics">
      {Object.entries(values).map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{value.toLocaleString()}</dd>
        </div>
      ))}
    </dl>
  );
}

function Snapshot({ data }: { data: ServerOverview }) {
  const { storage, accounts, library, libraryUpgrade: upgrade, libraryImports: imports } = data;
  return (
    <>
      <h3>Server resources</h3>
      <Metrics
        values={{
          Uptime: duration(data.uptimeSeconds),
          "Process CPU": `${data.cpuPercent}%`,
          "Process RAM": size(data.memoryBytes),
          Database: size(data.databaseBytes),
        }}
      />
      <small>100% CPU equals one fully used core.</small>
      <p>
        {storage
          ? `Local disk · ${size(storage.availableBytes)} available of ${size(storage.totalBytes)}`
          : "Local storage information unavailable."}
      </p>
      {upgrade && (upgrade.total > 0 || !!upgrade.cleanupEntries) && (
        <>
          <h3>Library upgrade</h3>
          {upgrade.total > 0 && (
            <progress
              value={upgrade.completed}
              max={upgrade.total}
              aria-label="Libraries updated"
            />
          )}
          <Metrics
            values={{
              Updated: `${upgrade.completed} / ${upgrade.total}`,
              Running: upgrade.running,
              Queued: upgrade.pending,
              Retrying: upgrade.retrying,
              Failed: upgrade.failed,
              ...(upgrade.cleanupEntries == null
                ? { "Entries prepared": upgrade.checkpointEntries }
                : { "Entries awaiting cleanup": upgrade.cleanupEntries }),
            }}
          />
          {upgrade.nextRetry && <p>Next retry · {dashboardTime(new Date(upgrade.nextRetry))}</p>}
          {upgrade.failed > 0 && (
            <p role="alert">
              Some libraries could not update. Check the connection and storage, then refresh the
              affected library.
            </p>
          )}
        </>
      )}
      {imports && (
        <>
          <h3>Imports since startup</h3>
          <Metrics
            values={{
              ...(imports.downloadBytes != null && {
                "Catalog downloads": size(imports.downloadBytes),
                "Saved by compression": size(imports.savedBytes ?? 0),
                "Index builds": elapsed(imports.indexMs ?? 0),
                ...(imports.pendingIndexes != null && {
                  "Last managed refresh": elapsed(imports.lastUsableMs ?? 0),
                  "Catalogs indexing": imports.pendingIndexes,
                  "Background indexing": elapsed(imports.backgroundIndexMs ?? 0),
                  "Index retries": imports.indexFailures ?? 0,
                  "Shared downloads": imports.sharedReads ?? 0,
                  "Upload bytes avoided": size(imports.deltaSavedBytes ?? 0),
                }),
                "Library replacement": elapsed(imports.rebuildMs ?? 0),
                "Entries cleaned up": imports.cleanedEntries ?? 0,
              }),
              "Provider time": elapsed(imports.providerMs),
              "Database publication": elapsed(imports.publicationMs),
              "Unchanged blocks": imports.skippedBlocks,
              "Unchanged guides": imports.unchangedGuides,
              "Missing comparison data": imports.fallbacks.missingOrInvalid ?? 0,
              "Large changes": imports.fallbacks.highChurn ?? 0,
              "Repeated video rows": imports.alternateEntries ?? 0,
              "Duplicate fallbacks": imports.fallbacks.concentratedDuplicates ?? 0,
            }}
          />
        </>
      )}
      <h3>Accounts and devices</h3>
      <Metrics
        values={{
          Accounts: accounts.total,
          Disabled: accounts.disabled,
          "Signed in": accounts.signedIn,
          Devices: accounts.devices,
        }}
      />
      <small>Devices include idle sessions.</small>
      <p>
        Active players · <strong>{data.activePlaybacks.toLocaleString()}</strong>
      </p>
      <h3>Library entries</h3>
      <Metrics
        values={{
          "Live TV": library.live,
          "On demand": library.vod,
          Episodes: library.episode,
          Radio: library.radio,
        }}
      />
      <small>Counts include each user’s copy of a shared entry.</small>
    </>
  );
}

function Readings() {
  const progress = useRefreshJobs();
  const [data, setData] = useState<ServerOverview>();
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const pending = useRef<AbortController | null>(null);
  const load = useCallback(async () => {
    pending.current?.abort();
    pending.current = new AbortController();
    const { signal } = pending.current;
    setLoading(true);
    setError("");
    try {
      const result = await api<ServerOverview>("overview", "GET", undefined, signal);
      if (!signal.aborted) setData(result);
    } catch (e) {
      if (!signal.aborted) setError(message(e));
    } finally {
      if (!signal.aborted) setLoading(false);
    }
  }, []);
  useEffect(() => {
    void load();
    return () => pending.current?.abort();
  }, [load]);
  const upgrade = data?.libraryUpgrade;
  const active = Boolean(
    data?.libraryImports?.pendingIndexes ||
      upgrade?.running ||
      upgrade?.pending ||
      upgrade?.retrying ||
      upgrade?.cleanupEntries,
  );
  useEffect(() => {
    if (!active || loading) return;
    const timer = setTimeout(load, 5000);
    return () => clearTimeout(timer);
  }, [active, loading, load]);
  return (
    <>
      <div className="bar">
        <small role="status">
          {loading ? (
            "Reading statistics…"
          ) : data ? (
            <>
              Updated{" "}
              <time dateTime={data.sampledAt}>
                {dashboardTime(new Date(data.sampledAt), false)}
              </time>
            </>
          ) : (
            "No readings"
          )}
        </small>
        <button
          type="button"
          disabled={loading}
          onClick={() => {
            progress.refresh();
            void load();
          }}
        >
          <RefreshCw /> {error ? "Retry" : "Refresh"}
        </button>
      </div>
      {error && (
        <p role="alert">
          {error}
          {data && " Showing previous readings."}
        </p>
      )}
      {progress.warning}
      {progress.jobs.length > 0 && (
        <section>
          <h3>Library refreshes</h3>
          {progress.jobs.map((job) => (
            <div key={job.connection}>
              <h4>{job.label}</h4>
              <RefreshProgress job={job} />
            </div>
          ))}
        </section>
      )}
      {data && <Snapshot data={data} />}
    </>
  );
}

export function Overview() {
  const modal = useRef<HTMLDialogElement>(null);
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type="button"
        onClick={() => {
          setOpen(true);
          modal.current?.showModal();
          modal.current?.scrollTo(0, 0);
        }}
      >
        <Activity /> Overview
      </button>
      <dialog
        className="overview"
        ref={modal}
        aria-label="Server overview"
        onClose={() => setOpen(false)}
      >
        <div className="bar">
          <h2>Server overview</h2>
          <button type="button" aria-label="Close overview" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        {open && <Readings />}
      </dialog>
    </>
  );
}
