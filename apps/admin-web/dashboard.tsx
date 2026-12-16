import { useCallback, useEffect, useState } from "react";
import type { Account } from "../../core/media.ts";
import { type AppearanceGroup, themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";
import { Credentials } from "../web/credentials.tsx";
import { Devices } from "../web/devices.tsx";
import { AuditLog } from "./audit-log.tsx";
import { DeviceLimit } from "./device-limit.tsx";
import { Groups } from "./groups.tsx";
import { PasswordReset } from "./password-reset.tsx";
import { Templates } from "./templates.tsx";

type User = Account & { disabled: boolean };
export function Dashboard({ owner, saved }: { owner: Account; saved: (value: Account) => void }) {
  const [users, setUsers] = useState<User[]>([]);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [groups, setGroups] = useState<AppearanceGroup[]>([]);
  const refresh = useCallback(async () => {
    const [users, groups] = await Promise.all([
      api<User[]>("users"),
      api<AppearanceGroup[]>("groups"),
    ]);
    setUsers(users);
    setGroups(groups);
    setError("");
  }, []);
  useEffect(() => {
    refresh().catch((e) => setError(message(e)));
  }, [refresh]);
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
  async function update(
    user: User,
    mode: "permissions" | "lock" | "reset" | "group" = "permissions",
  ) {
    setBusy(true);
    setError("");
    const path = `users/${user.id}`;
    const changes = {
      permissions: [path, "PUT", { canImport: user.canImport, disabled: user.disabled }],
      lock: [`${path}/appearance`, "PUT", { lockedTheme: user.lockedTheme }],
      reset: [`${path}/appearance`, "DELETE", undefined],
      group: [`${path}/group`, "PUT", { groupId: user.groupId }],
    } satisfies Record<typeof mode, [string, string, object | undefined]>;
    try {
      const [url, method, data] = changes[mode];
      const saved = await api<User>(url, method, data);
      setUsers((current) => current.map((row) => (row.id === user.id ? saved : row)));
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <main>
      <div className="bar dashboard-heading">
        <h1>Nuvora Dashboard</h1>
        <div className="template-actions">
          <Templates
            refresh={refresh}
            members={users.filter((user) => !user.admin)}
            saved={(changes) => {
              const byId = new Map(changes.map((member) => [member.id, member]));
              setUsers((current) => current.map((row) => ({ ...row, ...byId.get(row.id) })));
            }}
          />
          <AuditLog />
        </div>
      </div>
      <div className="columns admin">
        <section>
          <div className="bar">
            <h2>Accounts</h2>
            <Groups groups={groups} refresh={refresh} />
          </div>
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
            <span>Applies when no group, account, device or administrator theme is set.</span>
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
                    Appearance group
                    <select
                      disabled={busy}
                      value={user.groupId ?? ""}
                      onChange={(event) => {
                        void update(
                          { ...user, groupId: Number(event.target.value) || null },
                          "group",
                        );
                      }}
                    >
                      <option value="">No group</option>
                      {groups.map((g) => (
                        <option key={g.id} value={g.id}>
                          {g.name}
                        </option>
                      ))}
                    </select>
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
                              `Remove the theme lock and all personal and device choices for ${user.username}? The account will follow its group or server default.`,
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
                      <option value="reset">Reset theme choices…</option>
                    </select>
                  </label>
                  <Devices member={user}>
                    <DeviceLimit
                      member={user}
                      saved={(deviceLimit) =>
                        setUsers((current) =>
                          current.map((row) =>
                            row.id === user.id ? { ...row, deviceLimit } : row,
                          ),
                        )
                      }
                    />
                  </Devices>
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
