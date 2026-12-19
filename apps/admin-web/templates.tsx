import { Copy, Layers, Plus, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import {
  type AppearanceTemplate,
  describeChange,
  themeNames,
  themes,
} from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";
import { Recipients } from "./recipients.tsx";

type View =
  | { page: "list" }
  | { page: "copy"; source?: Account }
  | { page: "edit"; item?: AppearanceTemplate }
  | { page: "apply"; item: AppearanceTemplate };
const path = "appearance-templates";
type Props = {
  saved: () => void;
};

function TemplateManager({ saved }: Props) {
  const [members, setMembers] = useState<Account[]>([]);
  function updateMembers(changes: Account[]) {
    const updated = new Map(changes.map((member) => [member.id, member]));
    setMembers((current) => current.map((row) => updated.get(row.id) ?? row));
    saved();
  }
  const [items, setItems] = useState<AppearanceTemplate[]>();
  const [view, setView] = useState<View>({ page: "list" });
  const [error, setError] = useState("");
  const [result, setResult] = useState("");
  const [busy, setBusy] = useState(false);
  const [mode, setMode] = useState("preference");
  function navigate(next: View) {
    setView(next);
    setResult("");
    setError("");
    if (next.page === "edit") setMode(next.item?.mode ?? "preference");
  }
  const load = useCallback(async (signal?: AbortSignal) => {
    setError("");
    setItems(undefined);
    try {
      const [templates, users] = await Promise.all([
        api<AppearanceTemplate[]>(path, "GET", undefined, signal),
        api<Account[]>("users", "GET", undefined, signal),
      ]);
      if (!signal?.aborted) {
        setItems(templates);
        setMembers(users.filter((user) => !user.admin));
      }
    } catch (e) {
      if (!signal?.aborted) setError(message(e));
    }
  }, []);
  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  async function submit(task: () => Promise<string>) {
    setBusy(true);
    setError("");
    setResult("");
    try {
      const notice = await task();
      navigate({ page: "list" });
      setResult(notice);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function save(form: FormData, item?: AppearanceTemplate) {
    const name = String(form.get("name")).trim();
    const updated = await api<AppearanceTemplate>(
      item ? `${path}/${item.id}` : path,
      item ? "PUT" : "POST",
      {
        name,
        mode,
        theme: form.get("theme") || null,
        revision: item?.revision,
      },
    );
    setItems(
      [...(items ?? []).filter((row) => row.id !== updated.id), updated].sort((a, b) =>
        a.name.localeCompare(b.name),
      ),
    );
    return `Saved ${name}.`;
  }
  function remove(item: AppearanceTemplate) {
    if (!confirm(`Delete ${item.name}? Previously applied changes will remain in place.`)) return;
    void submit(async () => {
      await api(`${path}/${item.id}?revision=${item.revision}`, "DELETE");
      setItems(items?.filter((row) => row.id !== item.id));
      return `Deleted ${item.name}.`;
    });
  }
  return (
    <>
      {view.page === "list" && items && (
        <>
          <p>
            Save a theme preference or lock, then apply it to selected members. Editing a template
            leaves previous changes in place.
          </p>
          <button
            type="button"
            className="primary"
            disabled={busy}
            onClick={() => navigate({ page: "edit" })}
          >
            <Plus /> New template
          </button>
          {members.length >= 2 && (
            <button type="button" disabled={busy} onClick={() => navigate({ page: "copy" })}>
              <Copy /> Copy from member
            </button>
          )}
          {!items.length && <p>No saved templates yet.</p>}
          {items.map((item) => (
            <div className="template-row" key={item.id}>
              <strong>
                {item.name}{" "}
                <small>
                  #{item.id} v{item.revision}
                </small>
              </strong>
              <small>{describeChange(item)}</small>
              <div className="template-actions">
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => navigate({ page: "apply", item })}
                >
                  Apply
                </button>
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => navigate({ page: "edit", item })}
                >
                  Edit
                </button>
                <button type="button" disabled={busy} onClick={() => remove(item)}>
                  Delete
                </button>
              </div>
            </div>
          ))}
        </>
      )}
      {!items && !error && <p role="status">Loading templates…</p>}
      {view.page === "edit" && (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            const fields = new FormData(e.currentTarget);
            void submit(() => save(fields, view.item));
          }}
        >
          <label>
            Template name
            <input
              name="name"
              required
              maxLength={48}
              defaultValue={view.item?.name}
              title="Start with a letter or number. Use letters, numbers, spaces, periods, underscores, apostrophes, parentheses or hyphens."
              placeholder="Evening viewing"
            />
          </label>
          <label>
            Change
            <select value={mode} onChange={(e) => setMode(e.currentTarget.value)}>
              <option value="preference">Account preference</option>
              <option value="lock">Administrator lock</option>
            </select>
          </label>
          <label>
            Theme
            <select name="theme" defaultValue={view.item ? (view.item.theme ?? "") : "dark"}>
              {themes.map((t) => (
                <option key={t} value={t}>
                  {themeNames[t]}
                </option>
              ))}
              <option value="">{mode === "lock" ? "Release lock" : "Inherit default"}</option>
            </select>
          </label>
          <div className="template-actions">
            <button type="button" disabled={busy} onClick={() => navigate({ page: "list" })}>
              Cancel
            </button>
            <button type="submit" className="primary" disabled={busy}>
              {busy ? "Saving…" : "Save template"}
            </button>
          </div>
        </form>
      )}
      {view.page === "copy" && (
        <CopyPreference
          members={members}
          source={view.source}
          busy={busy}
          select={(source) => navigate({ page: "copy", source })}
          cancel={() => navigate({ page: "list" })}
          apply={(source, members) =>
            void submit(async () => {
              const updated = await api<Account[]>(`users/${source.id}/appearance/copy`, "POST", {
                preferredTheme: source.preferredTheme,
                members,
              });
              updateMembers(updated);
              return `Copied the preference from ${source.username} to ${updated.length} ${updated.length === 1 ? "member" : "members"}.`;
            })
          }
        />
      )}
      {view.page === "apply" && (
        <>
          <h3>{view.item.name}</h3>
          <Recipients
            change={view.item}
            members={members}
            busy={busy}
            cancel={() => navigate({ page: "list" })}
            apply={(members) =>
              void submit(async () => {
                const updated = await api<Account[]>(`${path}/${view.item.id}/apply`, "POST", {
                  revision: view.item.revision,
                  members,
                });
                updateMembers(updated);
                return `Applied ${view.item.name} to ${updated.length} ${updated.length === 1 ? "member" : "members"}.`;
              })
            }
          />
        </>
      )}
      {result && <p role="status">{result}</p>}
      {error && (
        <p role="alert">
          {error}{" "}
          <button
            type="button"
            onClick={() => {
              navigate({ page: "list" });
              void load();
            }}
          >
            Reload templates
          </button>
        </p>
      )}
    </>
  );
}

function CopyPreference({
  members,
  source,
  busy,
  select,
  apply,
  cancel,
}: {
  members: Account[];
  source?: Account;
  busy: boolean;
  select: (source?: Account) => void;
  apply: (source: Account, members: number[]) => void;
  cancel: () => void;
}) {
  return (
    <>
      <p>
        Copy a member’s saved account preference once. An inherited preference follows each
        recipient’s own group or server default.
      </p>
      <label className="copy-source">
        Copy from
        <select
          value={source?.id ?? ""}
          disabled={busy}
          onChange={(e) =>
            select(members.find((user) => user.id === Number(e.currentTarget.value)))
          }
        >
          <option value="">Choose a member</option>
          {members.map((member) => (
            <option key={member.id} value={member.id}>
              {member.username} ·{" "}
              {member.preferredTheme ? themeNames[member.preferredTheme] : "Inherit default"}
            </option>
          ))}
        </select>
      </label>
      {source ? (
        <Recipients
          key={source.id}
          members={members.filter((member) => member.id !== source.id)}
          change={{ mode: "preference", theme: source.preferredTheme }}
          busy={busy}
          apply={(ids) => apply(source, ids)}
          cancel={cancel}
        />
      ) : (
        <button type="button" onClick={cancel}>
          Back
        </button>
      )}
    </>
  );
}

export function Templates(props: Props) {
  const modal = useRef<HTMLDialogElement>(null);
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type="button"
        onClick={() => {
          setOpen(true);
          modal.current?.showModal();
        }}
      >
        <Layers /> Theme templates
      </button>
      <dialog
        className="templates"
        aria-label="Appearance templates"
        ref={modal}
        onClose={() => setOpen(false)}
      >
        <div className="bar">
          <h2>Appearance templates</h2>
          <button type="button" aria-label="Close templates" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        {open && <TemplateManager {...props} />}
      </dialog>
    </>
  );
}
