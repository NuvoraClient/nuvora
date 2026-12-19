import { SlidersHorizontal } from "lucide-react";
import { useRef, useState } from "react";
import { sections } from "../../core/customization.ts";
import type { AppearanceGroup } from "../../core/settings.ts";
import { portable } from "../../core/sync.ts";
import { api, message } from "../../packages/api/client.ts";
import { settingName as label } from "./family-fields.ts";

type Values = Record<string, unknown>;
type Item = { id: number; revision: number; name: string; settings: Values };
const actions = {
  preference: "Set profile choices",
  lock: "Enforce values",
  release: "Release locks",
  reset: "Clear profile choices",
  default: "Set inherited defaults",
  inherit: "Clear inherited defaults",
};
function options(key: string) {
  const schema = portable[key as keyof typeof portable].toJSONSchema();
  if (schema.type === "boolean") return [true, false];
  return schema.enum ?? [];
}
const path = "settings-templates";
export function SettingsTemplates({ groups }: { groups: AppearanceGroup[] }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [items, setItems] = useState<Item[]>([]);
  const [members, setMembers] = useState<{ id: number; username: string }[]>([]);
  const [selected, setSelected] = useState<number[]>([]);
  const [item, setItem] = useState<Item>();
  const [title, setTitle] = useState("");
  const [values, setValues] = useState<Values>({});
  const [action, setAction] = useState<keyof typeof actions>("preference");
  const [whole, setWhole] = useState(false);
  const [group, setGroup] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const shared = action === "default" || action === "inherit";
  const dirty =
    !item || title !== item.name || JSON.stringify(values) !== JSON.stringify(item.settings);
  function edit(row?: Item) {
    setItem(row);
    setTitle(row?.name ?? "");
    setValues(row?.settings ?? {});
    setSelected([]);
    setWhole(false);
    setAction("preference");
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
  function change(key: string, value: unknown) {
    const next = { ...values };
    if (value === undefined) delete next[key];
    else next[key] = value;
    setValues(next);
  }
  const version = item ? { id: item.id, revision: item.revision } : undefined;
  const targets = shared
    ? (groups.find((g) => g.id === group)?.name ?? "Server default")
    : members
        .filter((m) => selected.includes(m.id))
        .map((m) => m.username)
        .join(", ");
  return (
    <>
      <button
        type="button"
        onClick={() => {
          dialog.current?.showModal();
          edit();
          void run(async () => {
            setItems(await api<Item[]>(path));
            setMembers(
              (await api<{ id: number; name: string }[]>("admin/profiles")).map((m) => ({
                id: m.id,
                username: m.name,
              })),
            );
          });
        }}
      >
        <SlidersHorizontal /> Settings templates
      </button>
      <dialog ref={dialog} className="overview settings-templates" aria-label="Settings templates">
        <div className="bar">
          <h2>Settings templates</h2>
          <button type="button" onClick={() => dialog.current?.close()}>
            Close
          </button>
        </div>
        <fieldset disabled={busy}>
          <label>
            Template
            <select
              value={item?.id ?? 0}
              onChange={(e) => edit(items.find((i) => i.id === Number(e.target.value)))}
            >
              <option value="0">New template</option>
              {items.map((i) => (
                <option key={i.id} value={i.id}>
                  {i.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            Name
            <input value={title} maxLength={48} onChange={(e) => setTitle(e.target.value)} />
          </label>
          <label>
            Copy saved settings from
            <select
              value=""
              onChange={(e) => {
                const id = e.target.value;
                if (id) void run(async () => setValues(await api<Values>(path + "/member/" + id)));
              }}
            >
              <option value="">Choose profile</option>
              {members.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.username}
                </option>
              ))}
            </select>
          </label>
          <p>
            Only included settings change. Copy a profile’s saved configuration to include their
            custom rows, shortcuts or themes.
          </p>
          {Object.entries(sections).map(([section, keys]) => (
            <details key={section}>
              <summary>
                {section} · {keys.filter((k) => k in values).length} selected
              </summary>
              {keys.map((key) => {
                const choices = options(key);
                const value = values[key];
                const complex = [
                  "shelves",
                  "navigation",
                  "customThemes",
                  "startGroup",
                  "startChannel",
                ].includes(key);
                return (
                  <div key={key} className="account-entry">
                    {label(key)}
                    {choices.length ? (
                      <select
                        aria-label={label(key)}
                        value={JSON.stringify(value) ?? ""}
                        onChange={(e) =>
                          change(key, e.target.value ? JSON.parse(e.target.value) : undefined)
                        }
                      >
                        <option value="">Unchanged</option>
                        {choices.map((v) => (
                          <option key={String(v)} value={JSON.stringify(v)}>
                            {typeof v === "boolean" ? (v ? "On" : "Off") : String(v)}
                          </option>
                        ))}
                      </select>
                    ) : complex ? (
                      <small>{value ? JSON.stringify(value) : "Copy from a profile"}</small>
                    ) : (
                      <input
                        aria-label={label(key)}
                        placeholder={
                          ["ink", "accent", "panel", "canvas"].includes(key) ||
                          key.endsWith("Color")
                            ? "#8B5CF6"
                            : "Unchanged"
                        }
                        value={String(value ?? "")}
                        onChange={(e) => change(key, e.target.value || undefined)}
                      />
                    )}
                    {value !== undefined && (
                      <button type="button" onClick={() => change(key, undefined)}>
                        Exclude
                      </button>
                    )}
                  </div>
                );
              })}
            </details>
          ))}
          <div className="bar">
            <button
              type="button"
              className="primary"
              disabled={!dirty || !title.trim() || !Object.keys(values).length}
              onClick={() =>
                run(async () => {
                  const row = await api<Item>(path, "POST", {
                    action: "save",
                    name: title,
                    settings: values,
                    version,
                  });
                  edit(row);
                  setItems(await api<Item[]>(path));
                  setNotice("Saved. Previous recipients are unchanged.");
                })
              }
            >
              Save
            </button>
            {item && (
              <>
                <button
                  type="button"
                  onClick={() => {
                    setItem(undefined);
                    setTitle(title + " copy");
                  }}
                >
                  Duplicate
                </button>
                <button
                  type="button"
                  onClick={() => {
                    if (confirm("Delete " + item.name + "?"))
                      void run(async () => {
                        await api(path, "POST", { action: "delete", ...version });
                        edit();
                        setItems(await api<Item[]>(path));
                      });
                  }}
                >
                  Delete
                </button>
              </>
            )}
          </div>
          {item && !dirty && (
            <>
              <h3>Apply to profiles</h3>
              <select
                aria-label="Change"
                value={action}
                onChange={(e) => setAction(e.target.value as keyof typeof actions)}
              >
                {Object.entries(actions).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </select>
              {(action === "lock" || action === "release") && (
                <label>
                  <input
                    type="checkbox"
                    checked={whole}
                    onChange={(e) => setWhole(e.target.checked)}
                  />
                  Include entire categories ·{" "}
                  {Object.entries(sections)
                    .filter(([, keys]) => keys.some((k) => k in values))
                    .map(([key]) => key)
                    .join(", ")}
                  {whole &&
                    (action === "lock"
                      ? " · Unlisted choices use inherited defaults."
                      : " · All locks in these categories will be released.")}
                </label>
              )}
              {shared ? (
                <select
                  aria-label="Default for"
                  value={group}
                  onChange={(e) => setGroup(Number(e.target.value))}
                >
                  <option value={0}>Server default</option>
                  {groups.map((g) => (
                    <option key={g.id} value={g.id}>
                      {g.name}
                    </option>
                  ))}
                </select>
              ) : (
                members.map((m) => (
                  <label key={m.id}>
                    <input
                      type="checkbox"
                      checked={selected.includes(m.id)}
                      onChange={(e) =>
                        setSelected(
                          e.target.checked
                            ? [...selected, m.id]
                            : selected.filter((id) => id !== m.id),
                        )
                      }
                    />
                    {m.username}
                  </label>
                ))
              )}
              <p>
                {actions[action]} · {targets}
              </p>
              {Object.entries(values).map(([k, v]) => (
                <p key={k}>
                  {label(k)} ·{" "}
                  {action === "release" || action === "reset" || action === "inherit"
                    ? "Remove"
                    : JSON.stringify(v)}
                </p>
              ))}
              <button
                type="button"
                className="primary"
                disabled={!shared && (!selected.length || selected.length > 100)}
                onClick={() => {
                  if (confirm(actions[action] + " for " + targets + "?"))
                    void run(async () => {
                      await api(path, "POST", {
                        ...version,
                        action,
                        ...(shared ? { group: group || null } : { members: selected, whole }),
                      });
                      setNotice("Settings updated.");
                    });
                }}
              >
                Confirm change
              </button>
            </>
          )}
        </fieldset>
        <p role="status">{busy ? "Updating…" : notice}</p>
      </dialog>
    </>
  );
}
