import { Archive, X } from "lucide-react";
import { useRef, useState } from "react";
import { api, message } from "../../packages/api/client.ts";

type Status = {
  files: string[];
  schedule: null | {
    days: number;
    keep: number;
    last: number;
    failed: boolean;
    sections: string[];
    secrets: boolean;
  };
};
type Preview = {
  review: string;
  sections: string[];
  secrets: boolean;
  created: string;
  accounts: { name: string; exists: boolean; records: number; media: number }[];
};
const all = ["settings", "lists", "activity", "providers", "library"];
export function Backups() {
  const modal = useRef<HTMLDialogElement>(null);
  const [busy, setBusy] = useState(false),
    [notice, setNotice] = useState(""),
    [status, setStatus] = useState<Status>();
  const [sections, setSections] = useState(all),
    [secrets, setSecrets] = useState(false);
  const [username, user] = useState(""),
    [password, pass] = useState("");
  const [days, interval] = useState(1),
    [keep, retain] = useState(7);
  const [file, select] = useState(""),
    [preview, show] = useState<Preview>(),
    [replace, setReplace] = useState(false);
  const config = {
    password,
    sections,
    secrets,
    username: username.trim().toLowerCase() || undefined,
  };
  const [visible, setVisible] = useState(false);
  function reset() {
    show(undefined);
    pass("");
    select("");
    setReplace(false);
    setSecrets(false);
    setSections(all);
    user("");
    setNotice("");
  }
  async function run(task: () => Promise<void>) {
    setBusy(true);
    setNotice("");
    try {
      await task();
    } catch (e) {
      setNotice(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function refresh() {
    const data = await api<Status>("backups");
    setStatus(data);
    interval(data.schedule?.days ?? 1);
    retain(data.schedule?.keep ?? 7);
  }
  async function download(name: string) {
    const data = await api<{ file: string }>("backups/" + name);
    const link = document.createElement("a");
    link.href = URL.createObjectURL(new Blob([data.file], { type: "application/octet-stream" }));
    link.download = name;
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 30000);
  }
  return (
    <>
      <button
        type="button"
        onClick={() => {
          reset();
          setVisible(true);
          modal.current?.showModal();
          void run(refresh);
        }}
      >
        <Archive /> Backups
      </button>
      <dialog
        ref={modal}
        className="overview"
        aria-label="Backups"
        onClose={() => {
          reset();
          setVisible(false);
        }}
      >
        <div className="bar">
          <h2>Backups</h2>
          <button type="button" aria-label="Close backups" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        {busy && <p role="status">Working…</p>}
        {notice && <p role="status">{notice}</p>}
        {visible && (
          <fieldset disabled={busy}>
            <label>
              Archive passphrase (12 or more characters)
              <input
                type="password"
                autoComplete="new-password"
                value={password}
                maxLength={256}
                onChange={(e) => {
                  pass(e.target.value);
                  show(undefined);
                }}
              />
            </label>
            <p>Keep this passphrase separately. You need it to restore the file.</p>
            <div className="template-actions">
              {(preview?.sections ?? all).map((key) => (
                <label key={key} className="account-import">
                  <input
                    type="checkbox"
                    checked={sections.includes(key)}
                    onChange={(e) =>
                      setSections(
                        e.target.checked ? [...sections, key] : sections.filter((k) => k !== key),
                      )
                    }
                  />
                  {key[0]?.toUpperCase() + key.slice(1)}
                </label>
              ))}
            </div>
            {!preview && (
              <>
                <label>
                  Account name (leave blank for all accounts)
                  <input value={username} maxLength={48} onChange={(e) => user(e.target.value)} />
                </label>
                <label className="account-import">
                  <input
                    type="checkbox"
                    checked={secrets}
                    onChange={(e) => setSecrets(e.target.checked)}
                  />
                  Include private media links and the encrypted provider vault
                </label>
                <p>Without private links you must relink sources on a clean server.</p>
                <button
                  type="button"
                  disabled={!sections.length || password.length < 12}
                  onClick={() =>
                    void run(async () => {
                      const result = await api<{ name: string }>("backups", "POST", config);
                      pass("");
                      await refresh();
                      await download(result.name);
                      setNotice("Encrypted backup created.");
                    })
                  }
                >
                  Create and download
                </button>
                <h3>Automatic backups</h3>
                <p>
                  {status?.schedule
                    ? status.schedule.failed
                      ? "Last backup failed"
                      : "Last backup " + new Date(status.schedule.last).toLocaleString()
                    : "Off"}
                </p>
                <div className="template-actions">
                  <label>
                    Every (days)
                    <input
                      type="number"
                      min={1}
                      max={30}
                      value={days}
                      onChange={(e) => interval(e.target.valueAsNumber)}
                    />
                  </label>
                  <label>
                    Keep copies
                    <input
                      type="number"
                      min={1}
                      max={90}
                      value={keep}
                      onChange={(e) => retain(e.target.valueAsNumber)}
                    />
                  </label>
                </div>
                <button
                  type="button"
                  disabled={!sections.length || password.length < 12 || !!config.username}
                  onClick={() =>
                    void run(async () => {
                      await api("backups/schedule", "PUT", { ...config, days, keep });
                      pass("");
                      await refresh();
                      setNotice("Schedule saved for all accounts.");
                    })
                  }
                >
                  Schedule selected sections
                </button>
                {status?.schedule && (
                  <button
                    type="button"
                    onClick={() =>
                      void run(async () => {
                        await api("backups/schedule", "PUT", { enabled: false });
                        await refresh();
                      })
                    }
                  >
                    Turn off
                  </button>
                )}
              </>
            )}
            <h3>Restore</h3>
            {!preview && (
              <>
                <input
                  aria-label="Select backup"
                  type="file"
                  accept=".nuvora"
                  onChange={(e) => {
                    const item = e.target.files?.[0];
                    select("");
                    if (item)
                      void run(async () => {
                        if (item.size > 128 * 1024 * 1024) throw Error("File too large");
                        select(await item.text());
                      });
                  }}
                />
                <button
                  type="button"
                  disabled={!file || password.length < 12}
                  onClick={() =>
                    void run(async () => {
                      const summary = await api<Preview>("backups/preview", "POST", {
                        file,
                        password,
                      });
                      show(summary);
                      setSections(summary.sections);
                    })
                  }
                >
                  Preview import
                </button>
              </>
            )}
            {preview && (
              <>
                <p>
                  {new Date(preview.created).toLocaleString()} ·{" "}
                  {preview.secrets
                    ? "Includes private links"
                    : "Sources need relinking on a clean server"}
                </p>
                {preview.accounts.map((a) => (
                  <p key={a.name}>
                    {a.name} · {a.records} records · {a.media} titles ·{" "}
                    {a.exists ? "Existing account" : "Create this account first"}
                  </p>
                ))}
                <label className="account-import">
                  <input
                    type="checkbox"
                    checked={replace}
                    onChange={(e) => setReplace(e.target.checked)}
                  />
                  Replace selected sections instead of merging
                </label>
                <p>
                  Matching preferences use the file’s values. A recovery copy will be saved with the
                  entered passphrase before restoring.
                </p>
                <button
                  type="button"
                  disabled={!sections.length || preview.accounts.some((a) => !a.exists)}
                  onClick={() => {
                    if (window.confirm("Restore these accounts and stop active players?"))
                      void run(async () => {
                        await api("backups/restore", "POST", {
                          file,
                          password,
                          review: preview.review,
                          sections,
                          replace,
                        });
                        reset();
                        await refresh();
                        setNotice(
                          "Restore completed. Reload Dashboard to review the updated accounts.",
                        );
                      });
                  }}
                >
                  Confirm restore
                </button>
                <button type="button" onClick={reset}>
                  Cancel
                </button>
              </>
            )}
            <h3>Saved files</h3>
            {!status?.files.length && <p>No backups yet</p>}
            {status?.files.map((f) => (
              <div key={f} className="bar">
                <span>
                  {f.split("-")[0]} · {new Date(Number(f.split("-")[1])).toLocaleString()}
                </span>
                <button type="button" onClick={() => void run(() => download(f))}>
                  Download
                </button>
              </div>
            ))}
          </fieldset>
        )}
      </dialog>
    </>
  );
}
