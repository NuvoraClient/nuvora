import { SlidersHorizontal } from "lucide-react";
import { useRef, useState } from "react";
import { sections } from "../../core/customization.ts";
import { portable } from "../../core/sync.ts";
import { api, message } from "../../packages/api/client.ts";
import { settingName as label, settingValue } from "./family-fields.ts";
import { isSource, SourceSetting, useSettingSources } from "./source-setting.tsx";
import { base, VisualSetting } from "./visual-setting.tsx";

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
const path = "settings-templates";
export function SettingsTemplates() {
  const dialog = useRef<HTMLDialogElement>(null);
  const [items, setItems] = useState<Item[]>([]);
  const [members, setMembers] = useState<{ id: number; username: string }[]>([]);
  const [lookup, setLookup] = useState<number>();
  const [selected, setSelected] = useState<number[]>([]);
  const [item, setItem] = useState<Item>();
  const [title, setTitle] = useState("");
  const [values, setValues] = useState<Values>({});
  const [action, setAction] = useState<keyof typeof actions>("preference");
  const [whole, setWhole] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const sources = useSettingSources("sourceOrder" in values || "metadataProvider" in values);
  const shared = action === "default" || action === "inherit";
  const dirty =
    !item || title !== item.name || JSON.stringify(values) !== JSON.stringify(item.settings);
  function edit(row?: Item) {
    setItem(row);
    setLookup(undefined);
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
    ? "all profiles"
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
        {(busy || notice) && <p role="status">{busy ? "Updating…" : notice}</p>}
        <fieldset disabled={busy}>
          <div className="saved-templates">
            <div className="bar">
              <h3>Saved templates</h3>
              <button type="button" onClick={() => edit()}>
                New template
              </button>
            </div>
            {!items.length && !busy && <p>No saved templates yet.</p>}
            {items.map((row) => (
              <div key={row.id} className="saved-template">
                <button type="button" aria-pressed={row.id === item?.id} onClick={() => edit(row)}>
                  {row.name}
                </button>
                <button
                  type="button"
                  className="danger"
                  aria-label={"Delete " + row.name}
                  onClick={() => {
                    if (
                      !confirm(
                        "Delete " +
                          row.name +
                          "? Settings already applied to profiles will stay in place.",
                      )
                    )
                      return;
                    void run(async () => {
                      await api(path, "POST", {
                        action: "delete",
                        id: row.id,
                        revision: row.revision,
                      });
                      if (row.id === item?.id) edit();
                      setItems((current) => current.filter((t) => t.id !== row.id));
                      setNotice("Deleted " + row.name + ".");
                    });
                  }}
                >
                  Delete
                </button>
              </div>
            ))}
          </div>
          <h3>{item ? "Edit template" : "Create a template"}</h3>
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
                if (id)
                  void run(async () => {
                    setValues(await api<Values>(path + "/member/" + id));
                    setLookup(Number(id));
                  });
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
            Only included settings change. Referenced channels and sources require access on each
            profile.
          </p>
          {[
            "shelves",
            "navigation",
            "startGroup",
            "startChannel",
            "backupChannels",
            "channelFormats",
          ].some((key) => key in values) && (
            <label>
              Browse channels and playlists from
              <select
                value={lookup ?? members[0]?.id ?? ""}
                onChange={(event) => setLookup(Number(event.target.value))}
              >
                {members.map((m) => (
                  <option key={m.id} value={m.id}>
                    {m.username}
                  </option>
                ))}
              </select>
            </label>
          )}
          <p className="selection-summary" aria-live="polite">
            {Object.keys(values).length} selected · {dirty ? "Unsaved template" : "Saved template"}
          </p>
          {Object.entries(sections).map(([section, keys]) => (
            <details key={section}>
              <summary>
                {section} · {keys.filter((k) => k in values).length} selected
              </summary>
              {keys.map((key) => {
                const value = values[key];
                const schema = portable[key as keyof typeof portable].toJSONSchema();
                const choices = schema.type === "boolean" ? [true, false] : (schema.enum ?? []);
                const complex = schema.type === "object" || schema.type === "array";
                const numeric = schema.type === "integer" || schema.type === "number";
                const source = isSource(key);
                return (
                  <div key={key} className="account-entry">
                    {label(key)}
                    {source || complex ? (
                      value === undefined ? (
                        <button
                          type="button"
                          aria-label={"Include " + label(key)}
                          onClick={() =>
                            change(key, source ? (key === "sourceOrder" ? [] : "auto") : base(key))
                          }
                        >
                          Include
                        </button>
                      ) : source ? (
                        <SourceSetting
                          name={key}
                          sources={sources}
                          value={value}
                          onChange={(v) => change(key, v)}
                        />
                      ) : (
                        <VisualSetting
                          includeRemux={values.sourceIncludeRemux === true}
                          key={String(item?.id) + "-" + String(lookup)}
                          profile={lookup ?? members[0]?.id}
                          name={key}
                          value={value}
                          onChange={(v) => change(key, v)}
                        />
                      )
                    ) : choices.length ? (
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
                            {settingValue(key, v)}
                          </option>
                        ))}
                      </select>
                    ) : key === "audio" || key === "sourceAudio" || key === "subtitles" ? (
                      <div>
                        <input
                          aria-label={label(key)}
                          placeholder={
                            value === ""
                              ? settingValue(key, "")
                              : key !== "subtitles"
                                ? "en"
                                : "en, forced or off"
                          }
                          value={String(value ?? "")}
                          onChange={(e) => change(key, e.target.value || undefined)}
                        />
                        <button
                          type="button"
                          aria-pressed={value === ""}
                          onClick={() => change(key, "")}
                        >
                          {settingValue(key, "")}
                        </button>
                      </div>
                    ) : (
                      <input
                        aria-label={label(key)}
                        placeholder={
                          ["ink", "accent", "panel", "canvas"].includes(key) ||
                          key.endsWith("Color")
                            ? "#8B5CF6"
                            : "Unchanged"
                        }
                        type={numeric ? "number" : "text"}
                        min={schema.minimum}
                        max={schema.maximum}
                        step={schema.multipleOf}
                        value={String(value ?? "")}
                        onChange={(e) =>
                          change(
                            key,
                            e.target.value
                              ? numeric
                                ? Number(e.target.value)
                                : e.target.value
                              : undefined,
                          )
                        }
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
              {!shared &&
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
                ))}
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
                        ...(shared ? { group: null } : { members: selected, whole }),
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
      </dialog>
    </>
  );
}
