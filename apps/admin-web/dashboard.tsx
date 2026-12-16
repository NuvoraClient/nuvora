import { useEffect, useState } from "react";
import type { Account } from "../../core/media.ts";
import { themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";
import { Credentials } from "../web/credentials.tsx";
import { PasswordReset } from "./password-reset.tsx";

type User = Account & { disabled: boolean };
export function Dashboard({ owner, saved }: { owner: Account; saved: (value: Account) => void }) {
  const [users, setUsers] = useState<User[]>([]);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    api<User[]>("users")
      .then(setUsers)
      .catch((e) => setError(message(e)));
  }, []);
  async function changeDefault(defaultTheme: string) {
    setBusy(true);
    setError("");
    try {
      saved(await api<Account>("settings/defaults/appearance", "PUT", { defaultTheme }));
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function update(user: User, mode: "permissions" | "lock" | "reset" = "permissions") {
    setBusy(true);
    setError("");
    try {
      const saved = await api<User>(
        `users/${user.id}${mode === "permissions" ? "" : "/appearance"}`,
        mode === "reset" ? "DELETE" : "PUT",
        mode === "reset"
          ? undefined
          : mode === "lock"
            ? { lockedTheme: user.lockedTheme }
            : {
                canImport: user.canImport,
                disabled: user.disabled,
              },
      );
      setUsers((current) => current.map((row) => (row.id === user.id ? saved : row)));
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <main>
      <h1>Nuvora Dashboard</h1>
      <div className="columns admin">
        <section>
          <h2>Accounts</h2>
          <div className="user">
            <label>
              Server default theme
              <select
                value={owner.defaultTheme}
                disabled={busy}
                onChange={(e) => void changeDefault(e.target.value)}
              >
                {themes.map((value) => (
                  <option key={value} value={value}>
                    {themeNames[value]}
                  </option>
                ))}
              </select>
            </label>
            <span>Applies to accounts without a personal choice or theme lock.</span>
          </div>
          {!users.length && !error && <p role="status">Loading accounts…</p>}
          {users.map((user) => (
            <div className="user" key={user.id}>
              <strong>{user.username}</strong>
              {user.admin ? (
                <span>Administrator</span>
              ) : (
                <>
                  <label>
                    <input
                      type="checkbox"
                      checked={user.canImport}
                      disabled={busy}
                      onChange={() => update({ ...user, canImport: !user.canImport })}
                    />{" "}
                    Allow playlist imports
                  </label>
                  <label>
                    Theme policy
                    <select
                      value={user.lockedTheme ?? ""}
                      disabled={busy}
                      onChange={(event) => {
                        if (event.target.value === "reset") {
                          if (
                            confirm(
                              `Remove the theme lock and personal choice for ${user.username}? This account will follow the server default.`,
                            )
                          )
                            void update(user, "reset");
                          return;
                        }
                        const lockedTheme =
                          themes.find((value) => value === event.target.value) ?? null;
                        void update({ ...user, lockedTheme }, "lock");
                      }}
                    >
                      <option value="">User choice</option>
                      {themes.map((value) => (
                        <option key={value} value={value}>
                          {themeNames[value]}
                        </option>
                      ))}
                      <option value="reset">Reset to server default…</option>
                    </select>
                  </label>
                  <PasswordReset user={user} disabled={busy} />
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => {
                      if (
                        user.disabled ||
                        confirm("Disable this account and sign out all its devices?")
                      )
                        void update({ ...user, disabled: !user.disabled });
                    }}
                  >
                    {user.disabled ? "Enable" : "Disable"}
                  </button>
                </>
              )}
            </div>
          ))}
          {error && <p role="alert">{error}</p>}
        </section>
        <section>
          <h2>Create a user</h2>
          <Credentials
            action="Create user"
            submit={async (fields) => {
              const next = await api<User>("users", "POST", fields);
              setUsers((current) => [...current, next]);
            }}
          />
        </section>
      </div>
    </main>
  );
}
