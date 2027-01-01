import { useCallback, useEffect, useState } from "react";
import { api, message } from "../../packages/api/client.ts";

const nextLabel = {
  library: "Next library refresh",
  guide: "Next guide refresh",
  both: "Next library and guide refresh",
  assignment: "Next profile sync",
  retry: "Next retry",
};
const localTime = new Intl.DateTimeFormat(undefined, {
  dateStyle: "medium",
  timeStyle: "long",
});

function Timestamp({ value }: { value: string }) {
  return <time dateTime={value}>{localTime.format(new Date(value))}</time>;
}

export type RefreshJob = {
  connection: number;
  label: string;
  state: "scheduled" | "queued" | "running" | "indexing" | "failed" | "retry" | "done";
  phase?: string;
  error?: string;
  processed?: number;
  downloaded?: number;
  expected?: number;
  elapsedMs?: number;
  finishedAt?: string | null;
  nextRunAt?: string | null;
  nextRunKind?: keyof typeof nextLabel | null;
  dueNow?: boolean;
};

export function busy(job?: RefreshJob) {
  return job?.state === "queued" || job?.state === "running";
}
export function status(job?: RefreshJob) {
  if (!job) return "";
  return {
    scheduled: "Refresh scheduled",
    queued: "Queued",
    running: job.phase || "Refreshing",
    indexing: "Library ready · Indexing search",
    retry: "Waiting to retry",
    done: "Refresh complete",
    failed: "Refresh failed",
  }[job.state];
}
export function useRefreshJobs(enabled = true) {
  const [jobs, setJobs] = useState<RefreshJob[]>([]);
  const [error, setError] = useState("");
  const [attempt, change] = useState(0);
  const refresh = useCallback(() => change((n) => n + 1), []);
  useEffect(() => {
    if (!enabled) return;
    if (attempt > 0) setError("");
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function read() {
      try {
        const data = await api<RefreshJob[]>(
          "admin/refresh-jobs",
          "GET",
          undefined,
          controller.signal,
        );
        if (controller.signal.aborted) return;
        setJobs(data);
        setError("");
        const active = data.some((j) => busy(j) || j.state === "indexing");
        timer = setTimeout(read, active ? 1500 : 15000);
      } catch (e) {
        if (!controller.signal.aborted) setError(message(e));
      }
    }
    void read();
    window.addEventListener("focus", refresh);
    return () => {
      clearTimeout(timer);
      controller.abort();
      window.removeEventListener("focus", refresh);
    };
  }, [enabled, refresh, attempt]);
  return {
    jobs,
    refresh,
    warning: error && (
      <p role="alert">
        {error}{" "}
        <button type="button" onClick={refresh}>
          Retry status
        </button>
      </p>
    ),
  };
}

export function RefreshProgress({ job }: { job: RefreshJob }) {
  const bytes = job.downloaded || 0;
  const known = job.expected && bytes < job.expected ? job.expected : undefined;
  const details = [
    job.processed ? job.processed.toLocaleString() + " items" : "",
    bytes ? (bytes / 1048576).toFixed(1) + " MiB" : "",
    job.elapsedMs ? (job.elapsedMs < 1000 ? "<1s" : Math.floor(job.elapsedMs / 1000) + "s") : "",
  ].filter(Boolean);
  return (
    <div className="refresh-progress">
      <strong role="status">{status(job)}</strong>
      {details.length > 0 && <small> · {details.join(" · ")}</small>}
      {(busy(job) || job.state === "indexing") && (
        <progress
          aria-label={job.label + " refresh"}
          max={known}
          value={known ? bytes : undefined}
        />
      )}
      {job.finishedAt && (
        <small className="refresh-time">
          Finished <Timestamp value={job.finishedAt} />
        </small>
      )}
      {!busy(job) && job.nextRunKind && (
        <small className="refresh-time">
          {nextLabel[job.nextRunKind]} {job.nextRunAt && <Timestamp value={job.nextRunAt} />}
          {job.dueNow && (job.nextRunAt ? " · Due now" : "due now")}
        </small>
      )}
      {job.nextRunKind === null && !busy(job) && (
        <small className="refresh-time">No automatic refresh scheduled</small>
      )}
      {(job.state === "failed" || job.state === "retry") && (
        <p>
          {job.error && job.error !== status(job)
            ? job.error
            : "Check the connection settings and try again."}
        </p>
      )}
    </div>
  );
}
