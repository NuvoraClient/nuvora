import {
  Archive,
  Cable,
  ContactRound,
  History,
  Monitor,
  RefreshCw,
  SlidersHorizontal,
  UserRound,
} from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { api, message } from "../../packages/api/client.ts";
import { dashboardTime } from "./clock.tsx";
import { DirectorySearch } from "./directory.tsx";

interface AuditEntry {
  id: number;
  created: string;
  actor: string | null;
  target: string;
  description: string;
  action: string;
}

const icons = {
  Accounts: UserRound,
  Profiles: ContactRound,
  Devices: Monitor,
  Providers: Cable,
  Settings: SlidersHorizontal,
  Backups: Archive,
  Other: History,
};
function category(entry: AuditEntry): keyof typeof icons {
  if (entry.action.startsWith("profile_")) return "Profiles";
  if (entry.action.startsWith("backup_")) return "Backups";
  if (entry.action.startsWith("connection_") || entry.action === "addon_policy") return "Providers";
  if (entry.action === "unknown") return "Other";
  if (/device|playback_stopped|playbackLimit/.test(entry.action)) return "Devices";
  if (
    [
      "created",
      "account_removed",
      "password_reset",
      "owner_recovery",
      "ownership_transfer",
    ].includes(entry.action)
  )
    return "Accounts";
  if (entry.action.includes('"disabled"')) return "Accounts";
  return "Settings";
}

export function AuditLog() {
  const [rows, setRows] = useState<AuditEntry[]>([]);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState("");
  const [more, setMore] = useState(false);
  const [query, search] = useState("");
  const [filter, setFilter] = useState("All events");
  const [before, setBefore] = useState<number>();
  const load = useCallback(async (cursor?: number, signal?: AbortSignal) => {
    setError("");
    setBusy(true);
    setBefore(cursor);
    try {
      const data = await api<AuditEntry[]>(
        cursor ? "audit?before=" + cursor : "audit",
        "GET",
        undefined,
        signal,
      );
      if (signal?.aborted) return;
      setRows((current) => (cursor ? [...current, ...data] : data));
      setMore(data.length === 50);
    } catch (e) {
      if (!signal?.aborted) setError(message(e));
    } finally {
      if (!signal?.aborted) setBusy(false);
    }
  }, []);
  useEffect(() => {
    const controller = new AbortController();
    void load(undefined, controller.signal);
    return () => controller.abort();
  }, [load]);
  const entries = rows.filter(
    (row) =>
      (filter === "All events" || category(row) === filter) &&
      [row.description, row.actor ?? "System", row.target]
        .join(" ")
        .toLowerCase()
        .includes(query.trim().toLowerCase()),
  );
  const days = Object.groupBy(entries, (row) =>
    new Date(row.created).toLocaleDateString(undefined, { dateStyle: "full" }),
  );
  return (
    <section aria-label="Audit log">
      <div className="page-heading">
        <h1>Audit log</h1>
        <button type="button" className="outline-action" disabled={busy} onClick={() => load()}>
          <RefreshCw />
          Refresh
        </button>
        <p>Administrative changes, newest first. Times are local to this browser.</p>
      </div>
      <div className="account-filters">
        <DirectorySearch name="Search loaded changes" query={query} change={search} />
        <select
          aria-label="Filter events"
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
        >
          {["All events", ...Object.keys(icons)].map((key) => (
            <option key={key}>{key}</option>
          ))}
        </select>
      </div>
      {!!rows.length && (
        <div className="account-count bar">
          <small role="status">
            {entries.length} of {rows.length} loaded changes
          </small>
          {(filter !== "All events" || query) && (
            <button
              type="button"
              onClick={() => {
                search("");
                setFilter("All events");
              }}
            >
              Clear filters
            </button>
          )}
        </div>
      )}
      {!busy && !error && !entries.length && (
        <p className="empty-directory">
          {rows.length
            ? "No matching changes in the loaded entries."
            : "No administrative changes yet."}
        </p>
      )}
      {Object.entries(days).map(([date, items]) => (
        <section key={date} className="audit-day">
          <h2>{date}</h2>
          <ol className="roster">
            {items?.map((entry) => {
              const Icon = icons[category(entry)];
              const actor =
                entry.actor ??
                (entry.action === "backup_created" ? "Automatic backup" : "Local recovery");
              return (
                <li key={entry.id}>
                  <span className="dash-avatar">
                    <Icon />
                  </span>
                  <div>
                    <strong>{entry.description}</strong>
                    <small>
                      {actor}
                      {entry.target !== actor && entry.action !== "backup_created"
                        ? " → " + entry.target
                        : ""}
                    </small>
                  </div>
                  <time dateTime={entry.created}>
                    {dashboardTime(new Date(entry.created), false)}
                  </time>
                </li>
              );
            })}
          </ol>
        </section>
      ))}
      {busy && <p role="status">Loading changes…</p>}
      {error && <p role="alert">{error}</p>}
      {!busy && (more || error) && (
        <button
          type="button"
          className="outline-action"
          onClick={() => load(error ? before : rows.at(-1)?.id)}
        >
          {error ? "Retry" : "Show older changes"}
        </button>
      )}
    </section>
  );
}
