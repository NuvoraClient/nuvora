import { Archive, Cable, ContactRound, History, Menu, Palette, Users, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import type { User } from "../../core/accounts.ts";
import { type ClockFormat, clockFormats } from "../../core/clock.ts";
import type { Account } from "../../core/media.ts";
import { themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";
import { Credentials } from "../web/credentials.tsx";
import { Devices } from "../web/devices.tsx";
import { AccountDirectory } from "./account-directory.tsx";
import { AuditLog } from "./audit-log.tsx";
import { Backups } from "./backups.tsx";
import { dashboardTime, useDashboardClock } from "./clock.tsx";
import { DeviceLimit } from "./device-limit.tsx";
import { Avatar, DirectoryRow, names, PageHeader } from "./directory.tsx";
import { Family } from "./family.tsx";
import type { Profile } from "./family-fields.ts";
import { Overview } from "./overview.tsx";
import { PasswordReset } from "./password-reset.tsx";
import { SettingsTemplates } from "./settings-templates.tsx";
import { Synchronization } from "./synchronization.tsx";

export function Dashboard({
  owner,
  saved,
  initialPage,
}: {
  owner: Account;
  saved: (value: Account) => void;
  initialPage: "Users" | "Connections";
}) {
  const [version, setVersion] = useState(0);
  const clock = useDashboardClock();
  const [created, setCreated] = useState(0);
  const refreshAccounts = useCallback(() => setVersion((v) => v + 1), []);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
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
  async function removeUser(user: User) {
    if (
      !window.confirm(
        `Delete user “${user.username}” and sign out all their devices? All profiles, sources and viewing data will be kept. This cannot be undone.`,
      )
    )
      return;
    setBusy(true);
    setError("");
    try {
      await api("users/" + user.id, "DELETE");
      expand(undefined);
      refreshAccounts();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function update(user: User) {
    setBusy(true);
    setError("");
    try {
      await api("users/" + user.id, "PUT", { disabled: user.disabled });
      refreshAccounts();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  const [page, setPage] = useState<"Users" | "Profiles" | "Connections" | "Backups" | "Audit log">(
    initialPage,
  );
  const [tools, setTools] = useState(false);
  const content = useRef<HTMLElement>(null);
  const previous = useRef(page);
  useEffect(() => {
    if (previous.current === page) return;
    previous.current = page;
    content.current?.focus({ preventScroll: true });
    content.current?.scrollIntoView({ block: "nearest" });
  }, [page]);
  const [expanded, expand] = useState<number>();
  const create = useRef<HTMLDialogElement>(null);
  const appearance = useRef<HTMLDialogElement>(null);
  const [adding, setAdding] = useState(false);
  return (
    <main className="dashboard">
      <a className="dash-skip" href="#dashboard-page">
        Skip to {page}
      </a>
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
          <SettingsTemplates />
          <button type="button" onClick={() => appearance.current?.showModal()}>
            <Palette />
            Appearance
          </button>
          <div className="dash-label">Server</div>
          <Overview />
          <Synchronization />
          {(
            [
              ["Backups", Archive],
              ["Audit log", History],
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
        </div>
      </aside>
      <section ref={content} id="dashboard-page" tabIndex={-1} className="dash-content">
        {error && <p role="alert">{error}</p>}
        {page === "Backups" ? (
          <Backups />
        ) : page === "Audit log" ? (
          <AuditLog />
        ) : page === "Users" ? (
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
                    {user.admin ? (
                      <p>Use the Devices button in the header to manage your own sessions.</p>
                    ) : (
                      <div className="account-actions">
                        <Devices member={user} format={dashboardTime}>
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
                        <button
                          type="button"
                          className="danger"
                          disabled={busy}
                          onClick={() => void removeUser(user)}
                        >
                          Delete user
                        </button>
                      </div>
                    )}
                  </DirectoryRow>
                );
              }}
            </AccountDirectory>
          </>
        ) : (
          <Family key={page} services={page === "Connections"} />
        )}
      </section>
      <dialog ref={create} aria-label="Add user" onClose={() => setAdding(false)}>
        <div className="bar">
          <h2>Add user</h2>
          <button type="button" onClick={() => create.current?.close()}>
            Close
          </button>
        </div>
        {adding && (
          <AddLogin
            done={(id) => {
              setCreated(id);
              expand(id);
              create.current?.close();
            }}
          />
        )}
      </dialog>
      <dialog ref={appearance} aria-label="Appearance">
        <div className="bar">
          <h2>Appearance</h2>
          <button type="button" onClick={() => appearance.current?.close()}>
            Close
          </button>
        </div>
        {error && <p role="alert">{error}</p>}
        <div className="server-default">
          <label>
            Time format
            <select
              value={clock.format}
              onChange={(e) => clock.change(e.target.value as ClockFormat)}
            >
              {clockFormats.map((f) => (
                <option key={f}>{f}</option>
              ))}
            </select>
          </label>
          <span>Saved in this browser. Automatic follows your local time zone.</span>
        </div>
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
          <span>Applies to profiles without a saved theme or an administrator override.</span>
        </div>
      </dialog>
    </main>
  );
}

function AddLogin({ done }: { done: (id: number) => void }) {
  const [profiles, setProfiles] = useState<Profile[]>();
  const [adding, create] = useState(false);
  const [failed, fail] = useState(false);
  function reload() {
    fail(false);
    api<Profile[]>("admin/profiles")
      .then(setProfiles)
      .catch(() => fail(true));
  }
  useEffect(reload, []);
  return (
    <Credentials
      action="Create user"
      submit={async (fields, data) => {
        const grants = (profiles ?? [])
          .filter((p) => data.has("profile-" + p.id))
          .map(({ id, revision }) => ({ profile: id, revision }));
        const name = String(data.get("name") ?? "").trim(),
          pin = String(data.get("pin") ?? "");
        const next = await api<User>("users", "POST", {
          ...fields,
          grants,
          ...(adding ? { newProfile: { name: name || undefined, pin: pin || undefined } } : {}),
        });
        done(next.id);
      }}
    >
      <fieldset className="connection-profiles">
        <legend>Profile access</legend>
        <small>
          Leave everything unchecked to create a login without access. Existing profiles grant Watch
          only. Change permissions later in Profiles.
        </small>
        {failed ? (
          <button type="button" onClick={reload}>
            Retry loading profiles
          </button>
        ) : !profiles ? (
          <p>Loading profiles…</p>
        ) : (
          profiles.map((p) => (
            <label key={p.id}>
              <input type="checkbox" name={"profile-" + p.id} />
              {p.name}
              {p.protected ? " · PIN required" : ""}
            </label>
          ))
        )}
        <label>
          <input type="checkbox" checked={adding} onChange={(e) => create(e.target.checked)} />
          Create a new profile
        </label>
        {adding && (
          <>
            <label>
              Profile name
              <input name="name" maxLength={48} placeholder="Use the username" />
            </label>
            <label>
              Optional profile PIN
              <input
                type="password"
                name="pin"
                inputMode="numeric"
                pattern="[0-9]{4,6}"
                autoComplete="new-password"
                placeholder="4–6 digits"
              />
            </label>
            <small>
              The user can watch, change settings and manage sources on the new profile.
            </small>
          </>
        )}
      </fieldset>
    </Credentials>
  );
}
