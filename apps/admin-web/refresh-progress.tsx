import { useCallback, useEffect, useState } from "react";
import { api, message } from "../../packages/api/client.ts";

export type RefreshJob = {
  connection: number;
  label: string;
  state: "queued" | "running" | "indexing" | "failed" | "retry" | "done";
  phase?: string;
  error?: string;
  processed?: number;
  downloaded?: number;
  expected?: number;
  elapsedMs?: number;
};

export function busy(job?: RefreshJob) {
  return job?.state === "queued" || job?.state === "running";
}
export function status(job?: RefreshJob) {
  if (!job) return "";
  return {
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
    job.elapsedMs ? Math.floor(job.elapsedMs / 1000) + "s" : "",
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
      {(job.state === "failed" || job.state === "retry") && (
        <p>{job.error || "Check the connection settings and try again."}</p>
      )}
    </div>
  );
}
