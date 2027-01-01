import { Cable, LockKeyhole, LockKeyholeOpen, MonitorPlay, Users } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import { type Connection, isMetadata } from "../../core/connections.ts";
import type { Account } from "../../core/media.ts";

import { api, message } from "../../packages/api/client.ts";
import { ConnectionEditor, routes } from "./connection-editor.tsx";
import {
  Avatar,
  Directory,
  DirectoryRow,
  DirectorySearch,
  names,
  PageHeader,
} from "./directory.tsx";
import { type Profile, type Run, single } from "./family-fields.ts";
import { Policy } from "./profile-settings.tsx";
import { ProviderIcon, providers } from "./provider-fields.tsx";
import { status, useRefreshJobs } from "./refresh-progress.tsx";

const label = (v: string) => v.replace(/([A-Z])/g, " $1").replace(/^./, (c) => c.toUpperCase());
export function Family({ services }: { services: boolean }) {
  const progress = useRefreshJobs(services);
  const activity = (id: number) => progress.jobs.find((job) => job.connection === id);
  const modal = useRef<HTMLDialogElement>(null);
  const [query, search] = useState("");
  const [tab, setTab] = useState("Details");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [profiles, show] = useState<Profile[]>([]);
  const [users, members] = useState<Account[]>([]);
  const [connections, setConnections] = useState<Connection[]>([]);
  const [id, choose] = useState(0);
  const [notice, report] = useState("");
  const [busy, wait] = useState(false);
  const [open, setOpen] = useState(false);
  const profile = profiles.find((p) => p.id === id);
  const service = connections.find((c) => c.id === id);
  const run: Run = async (job) => {
    wait(true);
    report("");
    try {
      await job();
    } catch (e) {
      report(message(e));
    } finally {
      wait(false);
    }
  };
  const reload = useCallback(
    async (signal?: AbortSignal) => {
      const [p, u, c] = await Promise.all([
        api<Profile[]>("admin/profiles", "GET", undefined, signal),
        services ? [] : api<Account[]>("users", "GET", undefined, signal),
        services ? api<Connection[]>("admin/connections", "GET", undefined, signal) : [],
      ]);
      if (signal?.aborted) return;
      show(p);
      members(u);
      setConnections(c);
    },
    [services],
  );
  const load = useCallback(
    (signal?: AbortSignal) => {
      setLoading(true);
      setError("");
      reload(signal)
        .catch((e) => {
          if (!signal?.aborted) setError(message(e));
        })
        .finally(() => {
          if (!signal?.aborted) setLoading(false);
        });
    },
    [reload],
  );
  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal);
    return () => controller.abort();
  }, [load]);
  function start(next = 0) {
    choose(next);
    report("");
    setTab("Details");
    setOpen(true);
    modal.current?.showModal();
  }
  const title = services ? "Connections" : "Profiles";
  const matches = (value: string) => value.toLowerCase().includes(query.trim().toLowerCase());
  const rows = services
    ? connections
        .filter((c) =>
          matches(c.label + " " + providers[c.kind] + (c.allProfiles ? " All profiles" : "")),
        )
        .map((c) => (
          <DirectoryRow
            key={c.id}
            name={c.label}
            detail={[
              providers[c.kind],
              status(activity(c.id)) || (c.lastError ? "Refresh failed" : ""),
            ]
              .filter(Boolean)
              .join(" · ")}
            avatar={
              <span className="dash-avatar">
                <ProviderIcon kind={c.kind} />
              </span>
            }
            access={
              c.allProfiles
                ? "All profiles"
                : names(profiles.filter((p) => c.profiles.includes(p.id)).map((p) => p.name))
            }
            status={isMetadata(c.kind) ? "Server only" : routes[c.mode]}
            onClick={() => start(c.id)}
          />
        ))
    : profiles
        .filter((p) => matches(p.name))
        .map((p) => (
          <DirectoryRow
            key={p.id}
            name={p.name}
            accessLabel="Users"
            detail={
              p.access.length === 0
                ? "Unassigned"
                : p.access.length === 1
                  ? "1 user"
                  : p.access.length + " users"
            }
            avatar={<Avatar name={p.name} color={p.avatar} />}
            access={names(
              users.filter((u) => p.access.some((a) => a.account === u.id)).map((u) => u.username),
            )}
            status={
              p.protected ? (
                <>
                  <LockKeyhole />
                  PIN
                </>
              ) : (
                <>
                  <LockKeyholeOpen />
                  No PIN
                </>
              )
            }
            onClick={() => start(p.id)}
          />
        ));
  return (
    <>
      <PageHeader
        title={title}
        description={
          services
            ? "Connect a provider once, then choose which profiles can use it."
            : "People sharing a profile share its settings, sources, lists and watch progress."
        }
        action={services ? "Add connection" : "Add profile"}
        disabled={loading || !!error || busy}
        add={() => start()}
      />
      {services && progress.warning}
      {loading ? (
        <p role="status">Loading {title.toLowerCase()}…</p>
      ) : error ? (
        <p role="alert">
          {error}{" "}
          <button type="button" onClick={() => load()}>
            Retry
          </button>
        </p>
      ) : services && connections.length === 0 ? (
        <section className="connection-guide">
          <h2>No connections yet.</h2>
          <ol>
            <li>
              <Cable aria-hidden="true" />
              <div>
                <strong>Add a connection</strong>
                <p>Choose a playlist, media server or addon and enter its details.</p>
              </div>
            </li>
            <li>
              <Users aria-hidden="true" />
              <div>
                <strong>Choose profiles</strong>
                <p>Share with specific profiles or give access to everyone.</p>
              </div>
            </li>
            <li>
              <MonitorPlay aria-hidden="true" />
              <div>
                <strong>Pair a device</strong>
                <p>Open Devices to get a code for Nuvora on Android.</p>
              </div>
            </li>
          </ol>
        </section>
      ) : (
        <>
          <div className="account-filters">
            <DirectorySearch name={"Search " + title.toLowerCase()} query={query} change={search} />
          </div>
          {rows.length ? (
            <>
              <div className="account-count bar">
                <small role="status">
                  {rows.length}{" "}
                  {services
                    ? rows.length === 1
                      ? "connection"
                      : "connections"
                    : rows.length === 1
                      ? "profile"
                      : "profiles"}
                </small>
              </div>
              <Directory
                name={services ? "Connection" : "Profile"}
                access={services ? "Assigned profiles" : "Users with access"}
                status={services ? "Routing" : "Protection"}
              >
                {rows}
              </Directory>
            </>
          ) : (
            <p className="empty-directory" role="status">
              {query
                ? "No matches. Try another name."
                : "Add a profile to give users a place to watch."}
            </p>
          )}
        </>
      )}

      <dialog
        ref={modal}
        className="overview family"
        aria-label={title}
        onClose={() => {
          setOpen(false);
          report("");
        }}
        onCancel={(e) => {
          if (busy) e.preventDefault();
        }}
      >
        <div className="bar">
          <h2>
            {services ? (service?.label ?? "Add connection") : (profile?.name ?? "Add profile")}
          </h2>
          <button type="button" disabled={busy} onClick={() => modal.current?.close()}>
            Close
          </button>
        </div>
        {(notice || busy) && <p role="status">{busy ? "Working…" : notice}</p>}
        {open && (
          <fieldset disabled={busy}>
            {!services && profile && (
              <div className="profile-tabs">
                {["Details", "Access", "Settings"].map((t) => (
                  <button
                    type="button"
                    key={t}
                    aria-pressed={tab === t}
                    onClick={() => {
                      setTab(t);
                      report("");
                    }}
                  >
                    {t}
                  </button>
                ))}
              </div>
            )}
            {services ? (
              <ConnectionEditor
                job={activity(id)}
                refresh={progress.refresh}
                key={service?.revision + "-" + id}
                profiles={profiles}
                service={service}
                run={run}
                report={report}
                saved={async (next) => {
                  await reload();
                  progress.refresh();
                  choose(next);
                  if (!next) modal.current?.close();
                  if (!id) search("");
                  modal.current?.scrollTo(0, 0);
                }}
              />
            ) : (
              <>
                {tab === "Details" && (
                  <form
                    key={profile?.revision}
                    autoComplete="off"
                    onSubmit={(e) => {
                      e.preventDefault();
                      const data = new FormData(e.currentTarget);
                      const pin = single(data, "pin");
                      run(async () => {
                        const row = await api<{ id: number }>(
                          "admin/profiles" + (id ? "/" + id : ""),
                          id ? "PUT" : "POST",
                          {
                            name: single(data, "name"),
                            avatar: single(data, "avatar"),
                            revision: profile?.revision,
                            pin: data.has("remove") ? null : pin || undefined,
                          },
                        );
                        await reload();
                        choose(row.id ?? id);
                        if (!id) {
                          search("");
                          setTab("Access");
                        }
                        report("Profile saved");
                      });
                    }}
                  >
                    <div className="family-grid">
                      <label>
                        Name
                        <input name="name" required maxLength={48} defaultValue={profile?.name} />
                      </label>
                      <label>
                        Avatar
                        <select name="avatar" defaultValue={profile?.avatar}>
                          {["violet", "sky", "rose", "amber", "mint", "blue"].map((a) => (
                            <option key={a} value={a}>
                              {label(a)}
                            </option>
                          ))}
                        </select>
                      </label>
                      <label>
                        {profile?.protected ? "Replace PIN" : "Optional PIN"}
                        <input
                          name="pin"
                          type="password"
                          autoComplete="new-password"
                          pattern="[0-9]{4,6}"
                          inputMode="numeric"
                          placeholder="4 to 6 digits"
                        />
                      </label>
                    </div>
                    {profile?.protected && (
                      <label>
                        <input type="checkbox" name="remove" />
                        Remove PIN
                      </label>
                    )}
                    <div className="template-actions">
                      <button type="submit" className="primary">
                        {id ? "Save profile" : "Create profile"}
                      </button>
                      {profile && (
                        <button
                          type="button"
                          className="danger"
                          onClick={() => {
                            if (
                              !window.confirm(
                                `Delete profile “${profile.name}” for everyone? This permanently removes its settings, history, lists, favorites and profile-only connections. Users and shared connections will be kept.`,
                              )
                            )
                              return;
                            run(async () => {
                              await api(
                                "admin/profiles/" + profile.id + "?revision=" + profile.revision,
                                "DELETE",
                              );
                              modal.current?.close();
                              choose(0);
                              await reload();
                            });
                          }}
                        >
                          Delete profile
                        </button>
                      )}
                    </div>
                  </form>
                )}
                {profile && tab === "Access" && (
                  <>
                    <h3>Who has access?</h3>
                    <p>
                      Watch grants entry. Manage sources includes playlist imports. Applying changes
                      signs that user out of this profile.
                    </p>
                    {users.map((user) => (
                      <Grant
                        key={user.id}
                        profile={profile}
                        user={user}
                        save={(data) =>
                          run(async () => {
                            await api("admin/profiles/" + id + "/access", "PUT", {
                              revision: profile.revision,
                              account: user.id,
                              ...data,
                            });
                            await reload();
                            report("Access updated");
                          })
                        }
                      />
                    ))}
                  </>
                )}
                {profile && tab === "Settings" && (
                  <>
                    <Policy
                      key={profile.id + "-" + profile.revision}
                      profile={profile}
                      run={run}
                      report={report}
                    />
                  </>
                )}
              </>
            )}
          </fieldset>
        )}
      </dialog>
    </>
  );
}
function Grant({
  profile,
  user,
  save,
}: {
  profile: Profile;
  user: Account;
  save: (data: { watch: boolean; settings: boolean; sources: boolean }) => void;
}) {
  const grant = profile.access.find((a) => a.account === user.id);
  const [watch, setWatch] = useState(!!grant);
  const [settings, setSettings] = useState(!!grant?.settings);
  const [sources, setSources] = useState(!!grant?.sources);
  return (
    <form
      className="grant"
      onSubmit={(e) => {
        e.preventDefault();
        save({ watch, settings, sources });
      }}
    >
      <strong>{user.username}</strong>
      <label>
        <input
          type="checkbox"
          name="watch"
          checked={watch}
          onChange={(e) => {
            setWatch(e.target.checked);
            if (!e.target.checked) {
              setSettings(false);
              setSources(false);
            }
          }}
        />
        Watch
      </label>
      <label>
        <input
          type="checkbox"
          name="settings"
          checked={settings}
          disabled={!watch}
          onChange={(e) => setSettings(e.target.checked)}
        />
        Change settings
      </label>
      <label>
        <input
          type="checkbox"
          name="sources"
          checked={sources}
          disabled={!watch}
          onChange={(e) => setSources(e.target.checked)}
        />
        Manage sources
      </label>
      <button
        type="submit"
        disabled={
          watch === !!grant && settings === !!grant?.settings && sources === !!grant?.sources
        }
      >
        Apply
      </button>
    </form>
  );
}
