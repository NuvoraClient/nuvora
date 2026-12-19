import { Cable, ContactRound, Menu, Palette, Users, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import type { User } from "../../core/accounts.ts";
import type { Account } from "../../core/media.ts";
import { type AppearanceGroup, themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";
import { Credentials } from "../web/credentials.tsx";
import { Devices } from "../web/devices.tsx";
import { AccountDirectory } from "./account-directory.tsx";
import { Addons } from "./addons.tsx";
import { AuditLog } from "./audit-log.tsx";
import { Backups } from "./backups.tsx";
import { DeviceLimit } from "./device-limit.tsx";
import { Avatar, DirectoryRow, names, PageHeader } from "./directory.tsx";
import { Family } from "./family.tsx";
import { Groups } from "./groups.tsx";
import { Overview } from "./overview.tsx";
import { PasswordReset } from "./password-reset.tsx";
import { SettingsTemplates } from "./settings-templates.tsx";
import { Synchronization } from "./synchronization.tsx";
import { Templates } from "./templates.tsx";

export function Dashboard({ owner, saved }: { owner: Account; saved: (value: Account) => void }) {
  const [version, setVersion] = useState(0);
  const [created, setCreated] = useState(0);
  const refreshAccounts = useCallback(() => setVersion((v) => v + 1), []);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [groups, setGroups] = useState<AppearanceGroup[]>([]);
  const refresh = useCallback(
    async (reloadAccounts = true) => {
      const groups = await api<AppearanceGroup[]>("groups");
      setGroups(groups);
      setError("");
      if (reloadAccounts) refreshAccounts();
    },
    [refreshAccounts],
  );
  useEffect(() => {
    refresh(false).catch((e) => setError(message(e)));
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
      permissions: [
        path,
        "PUT",
        { canImport: user.canImport, canRecord: user.canRecord, disabled: user.disabled },
      ],
      lock: [`${path}/appearance`, "PUT", { lockedTheme: user.lockedTheme }],
      reset: [`${path}/appearance`, "DELETE", undefined],
      group: [`${path}/group`, "PUT", { groupId: user.groupId }],
    } satisfies Record<typeof mode, [string, string, object | undefined]>;
    try {
      const [url, method, data] = changes[mode];
      await api<User>(url, method, data);
      refreshAccounts();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  const [page, setPage] = useState<"Users" | "Profiles" | "Connections">("Users");
  const [tools, setTools] = useState(false);
  const [expanded, expand] = useState<number>();
  const create = useRef<HTMLDialogElement>(null);
  const theme = useRef<HTMLDialogElement>(null);
  const [adding, setAdding] = useState(false);
  return (
    <main className="dashboard">
      <aside aria-label="Dashboard">
        <div className="dash-label">Dashboard</div>
        <div className="dash-nav">
          {(
            [
              ["Users", Users],
              ["Profiles", ContactRound],
              ["Connections", Cable],
            ] as const
          ).map(([name, Icon]) => (
            <button
              type="button"
              key={name}
              aria-current={page === name ? "page" : undefined}
              onClick={() => {
                setPage(name);
                setTools(false);
              }}
            >
              <Icon />
              {name}
            </button>
          ))}
          <button
            type="button"
            className="dash-menu"
            aria-label="More tools"
            aria-expanded={tools}
            aria-controls="server-tools"
            onClick={() => setTools(!tools)}
          >
            {tools ? <X /> : <Menu />}
          </button>
        </div>
        <div className="dash-nav dash-tools" id="server-tools" data-open={tools}>
          <div className="dash-label">Customization</div>
          <Groups groups={groups} refresh={refresh} />
          <SettingsTemplates groups={groups} />
          <Templates saved={refreshAccounts} />
          <button type="button" onClick={() => theme.current?.showModal()}>
            <Palette />
            Server theme
          </button>
          <div className="dash-label">Server</div>
          <Overview />
          <Synchronization />
          <Addons />
          <Backups />
          <AuditLog />
        </div>
      </aside>
      <section className="dash-content">
        {error && (
          <p role="alert">
            {error}{" "}
            <button type="button" onClick={() => refresh().catch((e) => setError(message(e)))}>
              Reload
            </button>
          </p>
        )}
        {page === "Users" ? (
          <>
            <PageHeader
              title="Users"
              description="Manage sign-ins and devices. Open Profiles to change who can watch."
              action="Add user"
              add={() => {
                setAdding(true);
                create.current?.showModal();
              }}
            />
            <AccountDirectory version={version} busy={busy} key={created}>
              {(user, profiles, profileError) => {
                const assigned = profiles?.filter((p) =>
                  p.access.some((a) => a.account === user.id),
                );
                return (
                  <DirectoryRow
                    key={user.id}
                    name={user.username}
                    detail={user.admin ? "Administrator" : "Member"}
                    avatar={
                      <Avatar
                        name={user.username}
                        color={
                          ["violet", "sky", "rose", "amber", "mint", "blue"][user.id % 6] ??
                          "violet"
                        }
                      />
                    }
                    access={
                      profileError
                        ? "Unavailable"
                        : assigned
                          ? names(assigned.map((p) => p.name))
                          : "Loading…"
                    }
                    status={
                      <span className="user-status" data-disabled={user.disabled}>
                        {user.disabled ? "Disabled" : "Enabled"}
                      </span>
                    }
                    expanded={expanded === user.id}
                    onClick={() => expand(expanded === user.id ? undefined : user.id)}
                  >
                    <div className="bar">
                      <strong>Profile access</strong>
                      <button
                        type="button"
                        onClick={() => {
                          setPage("Profiles");
                          setTools(false);
                        }}
                      >
                        Manage profiles
                      </button>
                    </div>
                    {assigned?.map((p) => {
                      const grant = p.access.find((a) => a.account === user.id);
                      return (
                        <div key={p.id}>
                          <b>{p.name}</b> · Watch{grant?.settings ? " · Change settings" : ""}
                          {grant?.sources ? " · Manage sources" : ""}
                        </div>
                      );
                    })}
                    {!user.admin && (
                      <>
                        <h3>Personal profile</h3>
                        <p>
                          These controls apply to{" "}
                          {profiles?.find((p) => p.id === user.id)?.name ?? "the original profile"}.
                        </p>
                        <label className="account-import">
                          <input
                            type="checkbox"
                            checked={user.canImport}
                            disabled={busy}
                            onChange={() => update({ ...user, canImport: !user.canImport })}
                          />{" "}
                          Allow playlist imports
                        </label>
                        <label className="account-import">
                          <input
                            type="checkbox"
                            checked={user.canRecord}
                            disabled={busy}
                            onChange={() => update({ ...user, canRecord: !user.canRecord })}
                          />{" "}
                          Allow recording and timeshift
                        </label>
                        <div className="account-settings">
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
                        </div>
                        <div className="account-actions">
                          <Devices member={user}>
                            <DeviceLimit member={user} saved={refreshAccounts} />
                            <DeviceLimit playback member={user} saved={refreshAccounts} />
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
                        </div>
                      </>
                    )}
                  </DirectoryRow>
                );
              }}
            </AccountDirectory>
          </>
        ) : (
          <Family key={page} services={page === "Connections"} groups={groups} />
        )}
      </section>
      <dialog ref={create} aria-label="Add user" onClose={() => setAdding(false)}>
        <div className="bar">
          <h2>Add user</h2>
          <button type="button" onClick={() => create.current?.close()}>
            Close
          </button>
        </div>
        <p>
          Each user gets a private profile with the same name. To share another profile, open
          Profiles and choose Access.
        </p>
        {adding && (
          <Credentials
            action="Create user"
            submit={async (fields) => {
              const next = await api<User>("users", "POST", fields);
              setCreated(next.id);
              expand(next.id);
              create.current?.close();
            }}
          />
        )}
      </dialog>
      <dialog ref={theme} aria-label="Server theme">
        <div className="bar">
          <h2>Server theme</h2>
          <button type="button" onClick={() => theme.current?.close()}>
            Close
          </button>
        </div>
        {error && <p role="alert">{error}</p>}
        <div className="server-default">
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
      </dialog>
    </main>
  );
}
