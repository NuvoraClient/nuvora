import {
  Archive,
  CalendarClock,
  Download,
  FileLock2,
  Plus,
  RotateCcw,
  Trash2,
  Upload,
  X,
} from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import type { Schedule } from "../../core/schedule.ts";
import { ApiError, api, message } from "../../packages/api/client.ts";
import { dashboardTime } from "./clock.tsx";
import { readSchedule, ScheduleEditor, scheduleLabel } from "./schedule-editor.tsx";

type Status = {
  progress: { queued: number; failed: number; unmatched: number };
  archiveLimit: number;
  files: string[];
  schedule: null | {
    days: number;
    schedule?: Schedule;
    keep: number;
    last: number;
    failed: boolean;
    sections: string[];
    secrets: boolean;
  };
};
type Preview = {
  legacy: boolean;
  users: {
    username: string;
    disabled: boolean;
    canImport: boolean;
    deviceLimit: number | null;
    playbackLimit: number | null;
  }[];
  review: string;
  sections: string[];
  secrets: boolean;
  created: string;
  logins: { id: number; username: string }[];
  accounts: {
    name: string;
    target?: string;
    exists: boolean;
    protected: boolean;
    grants: { login: string; settings: boolean; sources: boolean }[];
    records: number;
    media: number;
  }[];
};
const labels: Record<string, string> = {
  settings: "Settings",
  lists: "Lists",
  activity: "Watch progress and history",
  providers: "Connections",
};
const all = Object.keys(labels);
const titles = {
  manual: "Create backup",
  schedule: "Automatic backups",
  restore: "Restore backup",
};
type Task = keyof typeof titles;
function fileDetails(name: string) {
  const [kind, time] = name.split("-");
  return {
    type: kind === "auto" ? "Automatic" : kind === "manual" ? "Manual" : "Recovery",
    date: dashboardTime(new Date(Number(time))),
  };
}
function download(name: string) {
  // Hand the response straight to the browser download manager. The server
  // rechecks the administrator cookie when the attachment request arrives.
  const link = document.createElement("a");
  link.href = "/api/backups/" + encodeURIComponent(name) + "?download=1";
  link.download = name;
  link.click();
}
export function Backups() {
  const [status, setStatus] = useState<Status>();
  const [task, setTask] = useState<{ mode: Task; file?: string }>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const refresh = useCallback(async () => {
    setError("");
    setBusy(true);
    try {
      setStatus(await api<Status>("backups"));
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }, []);
  useEffect(() => {
    void refresh();
  }, [refresh]);
  useEffect(() => {
    if (!status?.progress.queued) return;
    const timer = setTimeout(() => void refresh(), 5000);
    return () => clearTimeout(timer);
  }, [status, refresh]);
  function open(mode: Task, file?: string) {
    setNotice("");
    setError("");
    setTask({ mode, file });
  }
  async function remove(name: string) {
    const { type, date } = fileDetails(name);
    if (
      !window.confirm(
        `Permanently delete the ${type.toLowerCase()} backup from ${date} on this server? Downloaded copies will be kept.`,
      )
    )
      return;
    setBusy(true);
    setError("");
    setNotice("");
    try {
      await api("backups/" + name, "DELETE");
      setStatus(
        (current) =>
          current && { ...current, files: current.files.filter((item) => item !== name) },
      );
      setNotice("Backup deleted.");
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function get(name: string) {
    setBusy(true);
    setError("");
    try {
      download(name);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  const plan = status?.schedule;
  return (
    <section aria-label="Backups">
      <div className="page-heading">
        <h1>Backups</h1>
        <button
          type="button"
          className="primary"
          onClick={() => open("manual")}
          disabled={busy || !status}
        >
          <Plus />
          Create backup
        </button>
        <p>
          Save encrypted settings and personal data. Backups exclude playlists, libraries, guide
          listings and artwork. Keep your passphrase separately. Reimport files without a connection
          manually.
        </p>
      </div>
      {notice && <p role="status">{notice}</p>}
      {error && (
        <p role="alert">
          {error}
          <button type="button" onClick={refresh}>
            Retry
          </button>
        </p>
      )}
      {busy && <p role="status">Loading…</p>}
      {status && (
        <>
          {status.progress.queued + status.progress.failed + status.progress.unmatched > 0 && (
            <p role="status">
              Connection refreshes · {status.progress.queued} pending · {status.progress.failed}{" "}
              failed · {status.progress.unmatched} personal records awaiting a match. Retry failed
              refreshes in Connections.
            </p>
          )}
          <section className="roster backup-plan">
            <span className="dash-avatar">
              <CalendarClock />
            </span>
            <div>
              <h2>Automatic backups</h2>
              <p>
                {plan
                  ? (plan.schedule
                      ? scheduleLabel(plan.schedule)
                      : plan.days === 1
                        ? "Daily"
                        : "Every " + plan.days + " days") +
                    " · Keep " +
                    plan.keep +
                    " · All profiles"
                  : "Off · Set a schedule to back up all profiles."}
              </p>
              {plan &&
                (plan.failed ? (
                  <p role="alert">Last backup failed. Check server storage and try again.</p>
                ) : (
                  <small>
                    {plan.last
                      ? "Last successful backup " + dashboardTime(new Date(plan.last))
                      : "Waiting for first backup"}
                  </small>
                ))}
            </div>
            <button
              type="button"
              className="outline-action"
              disabled={busy}
              onClick={() => open("schedule")}
            >
              {plan ? "Edit schedule" : "Set schedule"}
            </button>
          </section>
          <div className="bar backup-heading">
            <h2>Saved backups</h2>
            <button
              type="button"
              disabled={busy}
              className="outline-action"
              onClick={() => open("restore")}
            >
              <Upload />
              Restore from file
            </button>
          </div>
          {status.files.length ? (
            <ul className="roster backup-files">
              {status.files.map((name) => {
                const { type, date } = fileDetails(name);
                return (
                  <li key={name}>
                    <span className="dash-avatar">
                      <FileLock2 />
                    </span>
                    <div>
                      <strong>{type} backup</strong>
                      <small>{date}</small>
                    </div>
                    <div className="file-actions">
                      <button type="button" disabled={busy} onClick={() => get(name)}>
                        <Download />
                        Download
                      </button>
                      <button type="button" disabled={busy} onClick={() => open("restore", name)}>
                        <RotateCcw />
                        Restore
                      </button>
                      <button
                        type="button"
                        className="danger"
                        aria-label={`Delete ${type.toLowerCase()} backup from ${date}`}
                        disabled={busy}
                        onClick={() => void remove(name)}
                      >
                        <Trash2 /> Delete
                      </button>
                    </div>
                  </li>
                );
              })}
            </ul>
          ) : (
            <div className="empty-directory">
              <Archive />
              <h2>No backups yet</h2>
              <p>Create a backup or restore a .nuvora file from another server.</p>
            </div>
          )}
          {task && (
            <BackupEditor
              mode={task.mode}
              saved={task.file}
              plan={status.schedule}
              archiveLimit={status.archiveLimit}
              close={(result) => {
                setTask(undefined);
                if (result) {
                  setNotice(result);
                  void refresh();
                }
              }}
            />
          )}
        </>
      )}
    </section>
  );
}

function BackupEditor({
  mode,
  saved,
  plan,
  archiveLimit,
  close,
}: {
  mode: Task;
  saved?: string;
  plan: Status["schedule"];
  archiveLimit: number;
  close: (result?: string) => void;
}) {
  const modal = useRef<HTMLDialogElement>(null);
  const schedule = mode === "schedule";
  const restore = mode === "restore";
  const [profiles, setProfiles] = useState<{ name: string }[]>();
  const [sections, setSections] = useState(schedule && plan ? plan.sections : all);
  const [password, pass] = useState("");
  const [file, select] = useState<File>();
  const [review, show] = useState<{
    source: { name: string } | { uploadId: string };
    preview: Preview;
  }>();
  const pending = useRef<string | undefined>(undefined);
  const discard = useCallback(() => {
    const id = pending.current;
    pending.current = undefined;
    if (id) void api("backups/uploads/" + id, "DELETE").catch(() => {});
  }, []);
  useEffect(() => discard, [discard]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [replace, setReplace] = useState(false);
  useEffect(() => {
    modal.current?.showModal();
    if (mode === "manual")
      api<{ name: string }[]>("admin/profiles")
        .then(setProfiles)
        .catch((e) => setError(message(e)));
  }, [mode]);
  async function run(task: () => Promise<void>) {
    setBusy(true);
    setError("");
    try {
      await task();
    } catch (e) {
      if (review && e instanceof ApiError && (e.status === 404 || e.status === 409)) {
        discard();
        show(undefined);
        select(undefined);
      }
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  const preview = review?.preview;
  const missing = sections.includes("settings")
    ? (preview?.users.filter(
        (u) => !preview.logins.some((l) => l.username.toLowerCase() === u.username.toLowerCase()),
      ) ?? [])
    : [];
  async function submit(data: FormData) {
    if (restore) {
      if (!review) {
        if (!saved && !file?.size) {
          setError("Select a non-empty .nuvora file.");
          return;
        }
        const source = saved
          ? { name: saved }
          : await api<{ uploadId: string }>("backups/uploads", "POST", file);
        if ("uploadId" in source) pending.current = source.uploadId;
        try {
          const preview = await api<Preview>("backups/preview", "POST", { ...source, password });
          show({ source, preview });
          setSections(preview.sections);
        } catch (error) {
          discard();
          throw error;
        }
        return;
      }
      if (!window.confirm("Restore these profiles and stop active players?")) return;
      await api("backups/restore", "POST", {
        ...review.source,
        password,
        review: review.preview.review,
        users: missing.map((u, i) => ({
          username: u.username,
          password: String(data.get("new-login-" + i)),
        })),
        family: review.preview.accounts.map((row, i) => ({
          create: data.has("create-" + i),
          pin: data.get("pin-" + i) || undefined,
          map: sections.includes("settings")
            ? row.grants.map((_, j) => Number(data.get("grant-" + i + "-" + j)) || null)
            : [],
        })),
        sections,
        replace,
      });
      pending.current = undefined;
      close("Restore completed. Reload the Dashboard to review the updated profiles.");
      return;
    }
    const config = { sections, password, secrets: data.has("secrets") };
    if (schedule) {
      await api("backups/schedule", "PUT", {
        ...config,
        days: Number(data.get("days")),
        schedule: readSchedule(data, "schedule") ?? undefined,
        keep: Number(data.get("keep")),
      });
      close("Schedule saved for all profiles.");
    } else {
      const username = String(data.get("profile") ?? "").toLowerCase() || undefined;
      const { name } = await api<{ name: string }>("backups", "POST", { ...config, username });
      try {
        download(name);
      } catch {
        close("Backup saved. Download failed. Try Download under Saved backups.");
        return;
      }
      close("Encrypted backup created.");
    }
  }
  const invalid = restore && !preview ? !saved && !file : !sections.length;
  return (
    <dialog
      ref={modal}
      className="overview backup-editor"
      aria-label={titles[mode]}
      onCancel={(e) => {
        if (busy) e.preventDefault();
      }}
      onClose={() => close()}
    >
      <div className="bar">
        <h2>{titles[mode]}</h2>
        <button
          type="button"
          aria-label="Close backup editor"
          disabled={busy}
          onClick={() => modal.current?.close()}
        >
          <X />
        </button>
      </div>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const data = new FormData(e.currentTarget);
          void run(() => submit(data));
        }}
      >
        <fieldset disabled={busy}>
          {mode === "manual" && (
            <label>
              Profiles
              <select name="profile" disabled={!profiles}>
                <option value="">All profiles</option>
                {profiles?.map((p) => (
                  <option key={p.name}>{p.name}</option>
                ))}
              </select>
            </label>
          )}
          {schedule && (
            <>
              <p>
                Save the first copy now, then back up all profiles on this schedule. Only automatic
                copies count toward this limit.
              </p>
              <ScheduleEditor
                name="days"
                isNew={!plan}
                title="Backup schedule"
                interval={plan?.days ?? 1}
                plan={plan?.schedule}
              />
              <div className="family-grid">
                <label>
                  Keep copies
                  <input
                    name="keep"
                    type="number"
                    required
                    min={1}
                    max={90}
                    defaultValue={plan?.keep ?? 7}
                  />
                </label>
              </div>
            </>
          )}
          {restore &&
            !preview &&
            (saved ? (
              <p>
                {fileDetails(saved).type} backup · {fileDetails(saved).date}
              </p>
            ) : (
              <label>
                Select backup
                <input
                  type="file"
                  accept=".nuvora"
                  required
                  onChange={(e) => {
                    const item = e.target.files?.[0];
                    const tooBig = item && item.size > archiveLimit;
                    setError(tooBig ? `Choose a backup up to ${archiveLimit / 1048576} MiB.` : "");
                    select(tooBig ? undefined : item);
                  }}
                />
              </label>
            ))}
          {preview && (
            <>
              <p>
                {dashboardTime(new Date(preview.created))} ·{" "}
                {preview.secrets
                  ? "Includes private connection details"
                  : "Sources need relinking on a clean server"}
              </p>
              {preview.legacy && (
                <p role="status">
                  Older backup · Playlists, media, programme listings and artwork will be skipped.
                  The original file stays unchanged.
                </p>
              )}
              <p>
                Existing catalogs stay available during refresh. Eligible connections refresh
                automatically. Existing logins keep their passwords and limits.
              </p>
              {missing.map((u, i) => (
                <fieldset key={u.username}>
                  <legend>Create user {u.username}</legend>
                  <p>
                    {u.disabled ? "Disabled" : "Enabled"} ·{" "}
                    {u.canImport ? "Can import" : "Import disabled"} · Devices{" "}
                    {u.deviceLimit ?? "unlimited"} · Players {u.playbackLimit ?? "unlimited"}
                  </p>
                  <label>
                    New password for {u.username}
                    <input
                      name={"new-login-" + i}
                      type="password"
                      autoComplete="new-password"
                      required
                      minLength={12}
                      maxLength={256}
                    />
                  </label>
                </fieldset>
              ))}
              {preview.accounts.map((a, i) => (
                <fieldset key={a.name}>
                  <legend>{a.name}</legend>
                  <small>
                    {a.records} records · {a.media}{" "}
                    {preview.legacy ? "legacy rows reviewed" : "personal changes"}
                  </small>
                  {a.exists ? (
                    <p>Existing profile · {a.target}</p>
                  ) : (
                    <label>
                      <input required name={"create-" + i} type="checkbox" />
                      Create this profile
                    </label>
                  )}
                  {a.protected && (
                    <label>
                      New PIN for {a.name}
                      <input
                        required
                        name={"pin-" + i}
                        type="password"
                        autoComplete="new-password"
                        pattern="[0-9]{4,6}"
                        inputMode="numeric"
                      />
                    </label>
                  )}
                  {sections.includes("settings") && a.grants.length > 0 && (
                    <>
                      <p>
                        Choose a login to grant these rights. Existing permissions for that login
                        will be replaced.
                      </p>
                      {a.grants.map((g, j) => (
                        <div key={g.login}>
                          {g.login} · Watch{g.settings ? " · Settings" : ""}
                          {g.sources ? " · Sources" : ""}
                          {missing.some((u) => u.username === g.login) ? (
                            <strong>Restore access for this new user</strong>
                          ) : (
                            <select
                              aria-label={"Map login for " + g.login}
                              name={"grant-" + i + "-" + j}
                            >
                              <option value="">Skip access changes</option>
                              {preview.logins.map((user) => (
                                <option key={user.id} value={user.id}>
                                  {user.username}
                                </option>
                              ))}
                            </select>
                          )}
                        </div>
                      ))}
                    </>
                  )}
                </fieldset>
              ))}
            </>
          )}
          {(!restore || preview) && (
            <fieldset className="backup-sections">
              <legend>{restore ? "Restore sections" : "Include in backup"}</legend>
              {(preview?.sections ?? all).map((key) => (
                <label key={key}>
                  <input
                    type="checkbox"
                    checked={sections.includes(key)}
                    onChange={(e) =>
                      setSections(
                        e.target.checked ? [...sections, key] : sections.filter((k) => k !== key),
                      )
                    }
                  />
                  {labels[key]}
                </label>
              ))}
            </fieldset>
          )}
          {!restore && (
            <div className="secret-option">
              <label>
                <input name="secrets" type="checkbox" defaultChecked={schedule && plan?.secrets} />
                Include private connection addresses and credentials
              </label>
              <small>
                Leave off to exclude credentials. You’ll need to reconnect sources on a clean
                server.
              </small>
            </div>
          )}
          {preview ? (
            <div className="secret-option">
              <label>
                <input
                  type="checkbox"
                  checked={replace}
                  onChange={(e) => setReplace(e.target.checked)}
                />
                Replace selected sections instead of merging
              </label>
              <small>
                Matching settings use the backup values. Nuvora saves a recovery copy with the same
                passphrase first.
              </small>
            </div>
          ) : (
            <label>
              Archive passphrase
              <input
                type="password"
                autoComplete={restore ? "off" : "new-password"}
                required
                minLength={12}
                maxLength={256}
                placeholder={restore ? "Enter the original passphrase" : "At least 12 characters"}
                value={password}
                onChange={(e) => pass(e.target.value)}
              />
              {!restore && (
                <small>Keep this passphrase separately. You need it to restore these files.</small>
              )}
            </label>
          )}
          {error && <p role="alert">{error}</p>}
          {busy && <p role="status">Working…</p>}
          <div className="bar">
            {schedule && plan && (
              <button
                type="button"
                className="danger"
                onClick={() => {
                  if (window.confirm("Turn off automatic backups? Saved files will be kept."))
                    void run(async () => {
                      await api("backups/schedule", "PUT", { enabled: false });
                      close("Automatic backups are off.");
                    });
                }}
              >
                Turn off
              </button>
            )}
            <button
              type="submit"
              className="primary"
              disabled={!!invalid || password.length < 12 || (mode === "manual" && !profiles)}
            >
              {restore
                ? preview
                  ? "Confirm restore"
                  : "Preview import"
                : schedule
                  ? "Save schedule"
                  : "Create and download"}
            </button>
          </div>
        </fieldset>
      </form>
    </dialog>
  );
}
