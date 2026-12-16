import { UsersRound, X } from "lucide-react";
import { useRef, useState } from "react";
import { type AppearanceGroup, themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";

export function Groups({
  groups,
  refresh,
}: {
  groups: AppearanceGroup[];
  refresh: () => Promise<void>;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const [editing, setEditing] = useState<AppearanceGroup>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function change(method: "POST" | "PUT" | "DELETE", id?: number, fields?: FormData) {
    setBusy(true);
    setError("");
    try {
      await api(
        id ? `groups/${id}` : "groups",
        method,
        fields
          ? { name: String(fields.get("name")).trim(), theme: fields.get("theme") }
          : undefined,
      );
      setEditing(undefined);
      ref.current?.querySelector("form")?.reset();
      await refresh();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <button type="button" onClick={() => ref.current?.showModal()}>
        <UsersRound />
        Groups
      </button>
      <dialog
        aria-label="Appearance groups"
        ref={ref}
        onClose={() => {
          setEditing(undefined);
          setError("");
          ref.current?.querySelector("form")?.reset();
        }}
      >
        <div className="bar">
          <h2>Appearance groups</h2>
          <button type="button" aria-label="Close groups" onClick={() => ref.current?.close()}>
            <X />
          </button>
        </div>
        <p>Set a default theme for several people. Assign members from Accounts.</p>
        {!groups.length && <p>No groups yet.</p>}
        {groups.map((g) => (
          <div className="user" key={g.id}>
            <strong>{g.name}</strong>
            <span>{themeNames[g.theme]}</span>
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                setEditing(g);
                setError("");
              }}
            >
              Edit
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                if (
                  confirm(
                    `Delete ${g.name}? Members will lose the group default and keep their own choices.`,
                  )
                )
                  void change("DELETE", g.id);
              }}
            >
              Delete
            </button>
          </div>
        ))}
        <form
          key={editing?.id ?? "add"}
          onSubmit={(e) => {
            e.preventDefault();
            void change(editing ? "PUT" : "POST", editing?.id, new FormData(e.currentTarget));
          }}
        >
          <label>
            Group name
            <input
              required
              name="name"
              defaultValue={editing?.name}
              maxLength={48}
              title="Start with a letter or number. Use letters, numbers, spaces, periods, underscores, apostrophes, parentheses or hyphens."
              placeholder="Family"
            />
          </label>
          <label>
            Group theme
            <select name="theme" defaultValue={editing?.theme}>
              {themes.map((t) => (
                <option key={t} value={t}>
                  {themeNames[t]}
                </option>
              ))}
            </select>
          </label>
          {error && <p role="alert">{error}</p>}
          <button type="submit" className="primary" disabled={busy}>
            {busy ? "Saving…" : editing ? "Save group" : "Create group"}
          </button>
          {editing && (
            <button type="button" disabled={busy} onClick={() => setEditing(undefined)}>
              Cancel edit
            </button>
          )}
        </form>
      </dialog>
    </>
  );
}
