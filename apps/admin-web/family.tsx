import { Cable, ContactRound, LockKeyhole } from "lucide-react";
import { useRef, useState } from "react";
import { type Connection, kinds, routing } from "../../core/connections.ts";
import type { Account } from "../../core/media.ts";
import type { AppearanceGroup } from "../../core/settings.ts";
import { portable } from "../../core/sync.ts";
import { api, message } from "../../packages/api/client.ts";

type Access = { account: number; settings: boolean; sources: boolean };
type Profile = {
  id: number;
  revision: number;
  name: string;
  avatar: string;
  protected: boolean;
  group: number | null;
  access: Access[];
};
type Values = Record<string, unknown>;
type Settings = { values: Values; defaults: Values; locks: Values };
const label = (v: string) => v.replace(/([A-Z])/g, " $1").replace(/^./, (c) => c.toUpperCase());
const single = (form: FormData, key: string) => String(form.get(key) ?? "").trim();
type Run = (job: () => Promise<void>) => void;
export function Family({ groups }: { groups: AppearanceGroup[] }) {
  const modal = useRef<HTMLDialogElement>(null);
  const [services, setServices] = useState(false);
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
  async function reload() {
    const [p, u, c] = await Promise.all([
      api<Profile[]>("admin/profiles"),
      api<Account[]>("users"),
      api<Connection[]>("admin/connections"),
    ]);
    show(p);
    members(u);
    setConnections(c);
  }
  function start(view: boolean) {
    setServices(view);
    choose(0);
    setOpen(true);
    modal.current?.showModal();
    run(reload);
  }
  const title = services ? "Connections" : "Profiles";
  return (
    <>
      <button type="button" onClick={() => start(false)}>
        <ContactRound />
        Profiles
      </button>
      <button type="button" onClick={() => start(true)}>
        <Cable />
        Connections
      </button>
      <dialog
        ref={modal}
        className="overview family"
        aria-label={title}
        onClose={() => setOpen(false)}
      >
        <div className="bar">
          <h2>{title}</h2>
          <button type="button" onClick={() => modal.current?.close()}>
            Close
          </button>
        </div>
        {notice && <p role="status">{notice}</p>}
        {open && (
          <fieldset disabled={busy}>
            <label>
              {services ? "Service" : "Profile"}
              <select
                value={id}
                onChange={(e) => {
                  choose(Number(e.target.value));
                  report("");
                }}
              >
                <option value="0">{services ? "Add a connection" : "Create a profile"}</option>
                {services
                  ? connections.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.label} · {c.mode}
                      </option>
                    ))
                  : profiles.map((p) => (
                      <option key={p.id} value={p.id}>
                        {p.name}
                        {p.protected ? " · PIN" : ""}
                      </option>
                    ))}
              </select>
            </label>
            {services ? (
              <ConnectionEditor
                key={id}
                profiles={profiles}
                service={service}
                run={run}
                report={report}
                saved={async (next) => {
                  await reload();
                  choose(next);
                }}
              />
            ) : (
              <>
                <form
                  key={id}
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
                          group: Number(data.get("group")) || null,
                          pin: data.has("remove") ? null : pin || undefined,
                        },
                      );
                      await reload();
                      choose(row.id ?? id);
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
                      Profile group
                      <select name="group" defaultValue={profile?.group ?? 0}>
                        <option value="0">Server defaults</option>
                        {groups.map((g) => (
                          <option key={g.id} value={g.id}>
                            {g.name}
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
                  <button type="submit" className="primary">
                    {id ? "Save profile" : "Create profile"}
                  </button>
                </form>
                {profile && (
                  <>
                    <h3>Who has access?</h3>
                    {users.map((user) => {
                      const grant = profile.access.find((a) => a.account === user.id);
                      return (
                        <form
                          className="template-actions"
                          key={user.id + "-" + profile.id + "-" + profile.revision}
                          onSubmit={(e) => {
                            e.preventDefault();
                            const form = new FormData(e.currentTarget);
                            run(async () => {
                              await api("admin/profiles/" + id + "/access", "PUT", {
                                revision: profile.revision,
                                account: user.id,
                                watch: form.has("watch"),
                                settings: form.has("settings"),
                                sources: form.has("sources"),
                              });
                              await reload();
                              report("Access updated");
                            });
                          }}
                        >
                          <strong>{user.username}</strong>
                          <label>
                            <input type="checkbox" name="watch" defaultChecked={!!grant} />
                            Watch
                          </label>
                          <label>
                            <input
                              type="checkbox"
                              name="settings"
                              defaultChecked={grant?.settings}
                            />
                            Change settings
                          </label>
                          <label>
                            <input type="checkbox" name="sources" defaultChecked={grant?.sources} />
                            Manage sources
                          </label>
                          <button type="submit">Apply</button>
                        </form>
                      );
                    })}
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
function Policy({
  profile,
  run,
  report,
}: {
  profile: Profile;
  run: Run;
  report: (msg: string) => void;
}) {
  const [state, show] = useState<Settings>();
  const [key, select] = useState<keyof typeof portable>("audio");
  const [target, scope] = useState("profile");
  const load = async () => show(await api<Settings>("admin/profiles/" + profile.id + "/settings"));
  const schema = portable[key].toJSONSchema();
  const options = schema.type === "boolean" ? [true, false] : schema.enum;
  const value = state?.values[key];
  const lock = state?.locks[key];
  const base = state?.defaults[key];
  const describe = (v: unknown) =>
    v === undefined ? "Inherited" : typeof v === "string" ? v : JSON.stringify(v);
  return (
    <section>
      <h3>Profile settings</h3>
      {!state ? (
        <button type="button" onClick={() => run(load)}>
          Review settings
        </button>
      ) : (
        <>
          <label>
            Setting
            <select
              aria-label="Setting"
              value={key}
              onChange={(e) => select(e.target.value as keyof typeof portable)}
            >
              {Object.keys(portable)
                .sort()
                .map((k) => (
                  <option value={k} key={k}>
                    {label(k)}
                  </option>
                ))}
            </select>
          </label>
          <p>
            Saved · {describe(value)}
            <br />
            Default · {describe(base)}
            <br />
            Effective · {describe(lock ?? value ?? base ?? "App default")}
          </p>
          {lock !== undefined && (
            <p>
              <LockKeyhole /> Managed by administrator
            </p>
          )}
          <form
            key={key}
            onSubmit={(e) => {
              e.preventDefault();
              const data = new FormData(e.currentTarget);
              const raw = single(data, "value");
              run(async () => {
                const mode = single(data, "mode");
                const value = data.has("clear")
                  ? null
                  : options || schema.type !== "string"
                    ? JSON.parse(raw)
                    : raw;
                await api("admin/settings", "PUT", {
                  profile: target === "profile" ? profile.id : undefined,
                  group: target === "group" ? profile.group : undefined,
                  name: key,
                  mode,
                  value,
                });
                await load();
                report("Setting updated");
              });
            }}
          >
            <label>
              Apply to
              <select value={target} onChange={(e) => scope(e.target.value)}>
                <option value="profile">{profile.name}</option>
                {profile.group && <option value="group">Profile group</option>}
                <option value="all">All profiles</option>
              </select>
            </label>
            <label>
              Action
              <select key={target} name="mode">
                <option value={target === "profile" ? "value" : "default"}>
                  {target === "profile" ? "Set preference" : "Set default"}
                </option>
                <option value="lock">Enforce value</option>
              </select>
            </label>
            <label htmlFor="policy-value">
              Value
              {options ? (
                <select
                  id="policy-value"
                  aria-label="Value"
                  name="value"
                  defaultValue={JSON.stringify(value)}
                >
                  {options.map((v) => (
                    <option key={String(v)} value={JSON.stringify(v)}>
                      {String(v)}
                    </option>
                  ))}
                </select>
              ) : (
                <input
                  id="policy-value"
                  aria-label="Value"
                  name="value"
                  defaultValue={value === undefined ? "" : describe(value)}
                  placeholder={
                    schema.type === "string" ? "Enter value" : "Enter a valid JSON value"
                  }
                />
              )}
            </label>
            <label>
              <input name="clear" type="checkbox" />
              Clear the selected preference, default or lock
            </label>
            <button type="submit">Apply setting</button>
          </form>
        </>
      )}
    </section>
  );
}
function ConnectionEditor({
  profiles,
  service,
  run,
  report,
  saved,
}: {
  profiles: Profile[];
  service?: Connection;
  run: Run;
  report: (msg: string) => void;
  saved: (id: number) => Promise<void>;
}) {
  const [mode, setMode] = useState(service?.mode ?? "full");
  const [secret, reveal] = useState<string>();
  const path = "admin/connections" + (service ? "/" + service.id : "");
  return (
    <>
      <form
        autoComplete="off"
        onSubmit={(e) => {
          e.preventDefault();
          const form = e.currentTarget,
            data = new FormData(form);
          run(async () => {
            const url = single(data, "url");
            const row = await api<{ id: number }>(path, service ? "PUT" : "POST", {
              revision: service?.revision,
              label: single(data, "label"),
              kind: service?.kind ?? single(data, "kind"),
              mode,
              lan: data.has("lan"),
              expose: mode !== "full" && data.has("expose"),
              capacity: Number(data.get("capacity")) || null,
              hours: Number(data.get("hours")),
              guideHours: Number(data.get("guideHours")),
              endpoint: url
                ? {
                    url,
                    username: single(data, "user") || undefined,
                    password: String(data.get("password")) || undefined,
                    key: single(data, "key") || undefined,
                    guide: single(data, "guide") || undefined,
                  }
                : undefined,
              profiles: data.getAll("profile").map(Number),
            });
            form.reset();
            reveal(undefined);
            await saved(row.id);
            report("Connection saved");
          });
        }}
      >
        <div className="family-grid">
          <label>
            Connection name
            <input name="label" required defaultValue={service?.label} maxLength={64} />
          </label>
          <label>
            Provider
            <select name="kind" disabled={!!service} defaultValue={service?.kind}>
              {kinds.map((k) => (
                <option value={k} key={k}>
                  {label(k)}
                </option>
              ))}
            </select>
          </label>
        </div>
        <label>
          {service
            ? "Replacement endpoint · leave blank to keep credentials"
            : "Service or playlist URL"}
          <input name="url" required={!service} type="password" placeholder="https://" />
        </label>
        <div className="family-grid">
          <label>
            Username or media user ID
            <input name="user" />
          </label>
          <label>
            Password
            <input type="password" name="password" autoComplete="new-password" />
          </label>
          <label>
            API key or token
            <input type="password" name="key" />
          </label>
          <label>
            XMLTV URL
            <input type="password" name="guide" />
          </label>
          <label>
            Routing
            <select value={mode} onChange={(e) => setMode(e.target.value as Connection["mode"])}>
              {routing.map((v, i) => (
                <option key={v} value={v}>
                  {["Direct", "API proxy", "Full proxy"][i]}
                </option>
              ))}
            </select>
          </label>
          <label>
            Stream limit
            <input
              type="number"
              min={1}
              name="capacity"
              defaultValue={service?.capacity ?? ""}
              placeholder="Unlimited"
            />
          </label>
          <label>
            Refresh interval in hours
            <input
              name="hours"
              type="number"
              min={0}
              max={24}
              defaultValue={service?.hours ?? 24}
            />
          </label>
          <label>
            Guide interval in hours
            <input
              name="guideHours"
              type="number"
              min={0}
              max={24}
              defaultValue={service?.guideHours ?? 24}
            />
          </label>
        </div>
        <label>
          <input name="lan" type="checkbox" defaultChecked={service?.lan} />
          Allow this endpoint on the server’s LAN, including local HTTP
        </label>
        {mode !== "full" && (
          <label>
            <input name="expose" type="checkbox" required defaultChecked={service?.expose} />
            Allow devices to receive reusable credentials. Direct can send API tokens or configured
            addon links. API proxy can expose credentials in video links.
          </label>
        )}
        {!service?.owner && (
          <>
            <h3>Assign to profiles</h3>
            <div className="template-actions">
              {profiles.map((p) => (
                <label key={p.id}>
                  <input
                    type="checkbox"
                    name="profile"
                    value={p.id}
                    defaultChecked={service?.profiles.includes(p.id)}
                  />
                  {p.name}
                </label>
              ))}
            </div>
          </>
        )}
        <button type="submit" className="primary">
          Save connection
        </button>
      </form>
      {service && (
        <>
          <p>
            {service.lastError ??
              (service.refreshed
                ? "Updated " + new Date(service.refreshed).toLocaleString()
                : "Waiting for first refresh")}
          </p>
          <div className="template-actions">
            <button
              type="button"
              onClick={() =>
                run(async () => {
                  await api(path + "/test", "POST");
                  report("Endpoint reachable");
                })
              }
            >
              Test connection
            </button>
            {!["addon", "metadata"].includes(service.kind) && (
              <button
                type="button"
                onClick={() =>
                  run(async () => {
                    await api(path + "/refresh", "POST");
                    await saved(service.id);
                    report("Library refreshed");
                  })
                }
              >
                Refresh now
              </button>
            )}
            <button
              type="button"
              onClick={() => {
                if (
                  window.confirm(
                    "Remove this connection and its indexed titles from every assigned profile?",
                  )
                )
                  run(async () => {
                    await api(path + "?revision=" + service.revision, "DELETE");
                    await saved(0);
                    report("Connection removed");
                  });
              }}
            >
              Remove connection
            </button>
          </div>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              const data = new FormData(e.currentTarget);
              e.currentTarget.reset();
              run(async () => {
                reveal(
                  JSON.stringify(
                    await api(path + "/reveal", "POST", { password: data.get("confirm") }),
                  ),
                );
                setTimeout(() => reveal(undefined), 30000);
              });
            }}
          >
            <label>
              Confirm administrator password
              <input name="confirm" required type="password" autoComplete="current-password" />
            </label>
            <button type="submit">Reveal for 30 seconds</button>
            {secret && <pre>{secret}</pre>}
          </form>
        </>
      )}
    </>
  );
}
