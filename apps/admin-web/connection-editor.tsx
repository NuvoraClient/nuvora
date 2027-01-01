import { CalendarClock, ListChecks, Puzzle, Users } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import {
  type Connection,
  cloudFiles,
  endpointProblem,
  isIndexed,
  isMetadata,
  isPlaylist,
  presetOrigin,
  proxyOnly,
  routing,
} from "../../core/connections.ts";
import { api } from "../../packages/api/client.ts";
import { dashboardTime } from "./clock.tsx";
import { type Profile, type Run, single } from "./family-fields.ts";
import {
  ProviderFields,
  providerGroups,
  providers,
  StoredCredentials,
} from "./provider-fields.tsx";
import { busy, type RefreshJob, RefreshProgress } from "./refresh-progress.tsx";
import { readSchedule, ScheduleEditor, scheduleLabel } from "./schedule-editor.tsx";
export const routes = { direct: "Direct", api: "Server-managed", full: "Full proxy" };

function CredentialReveal({
  path,
  kind,
  run,
}: {
  path: string;
  kind: Connection["kind"];
  run: Run;
}) {
  const [secret, reveal] = useState<Connection["endpoint"]>();
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);
  useEffect(() => {
    if (!secret) return;
    const timer = setTimeout(() => reveal(undefined), 30000);
    return () => clearTimeout(timer);
  }, [secret]);

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        const data = new FormData(e.currentTarget);
        e.currentTarget.reset();
        request.current?.abort();
        const controller = new AbortController();
        request.current = controller;
        reveal(undefined);
        run(async () => {
          try {
            const result = await api<NonNullable<Connection["endpoint"]>>(
              path + "/reveal",
              "POST",
              { password: data.get("confirm") },
              controller.signal,
            );
            if (!controller.signal.aborted) reveal(result);
          } catch (error) {
            if (!controller.signal.aborted) throw error;
          }
        });
      }}
    >
      <label>
        Confirm administrator password
        <input name="confirm" required type="password" autoComplete="current-password" />
      </label>
      <button type="submit">Reveal for 30 seconds</button>
      {secret && <StoredCredentials kind={kind} endpoint={secret} />}
    </form>
  );
}

export function ConnectionEditor({
  job,
  refresh,
  profiles,
  service,
  run,
  report,
  saved,
}: {
  job?: RefreshJob;
  refresh: () => void;
  profiles: Profile[];
  service?: Connection;
  run: Run;
  report: (msg: string) => void;
  saved: (id: number) => Promise<void>;
}) {
  const [kind, setKind] = useState<Connection["kind"]>(service?.kind ?? "m3u");
  const [edit, setEdit] = useState(!service);
  const [allProfiles, setAllProfiles] = useState(service?.allProfiles ?? false);
  const [replace, setReplace] = useState(!service);
  const [disabled, setDisabled] = useState(service?.addonDisabled ?? []);
  const [manifest, setManifest] = useState<{
    name: string;
    types: string[];
    resources: (string | { name: string; types: string[] })[];
    playlist: boolean;
    catalogs: {
      id: string;
      type: string;
      name?: string;
      extra?: { name: string; isRequired?: boolean }[];
    }[];
    behaviorHints?: { epgProvider?: boolean };
  }>();
  const [linked, setLinked] = useState(false);
  const hasPlaylist = replace ? linked : manifest?.playlist;
  const hasChannels = manifest?.catalogs.some((c) => c.type === "tv");
  const hasSchedule =
    manifest?.behaviorHints?.epgProvider &&
    manifest.catalogs.some((c) => c.type === "tv" && c.extra?.some((e) => e.name === "date"));
  function supports(key: string, type?: string) {
    return manifest?.resources.some(
      (r) =>
        (typeof r === "string" ? r : r.name) === key &&
        (!type || (typeof r === "string" ? manifest.types : r.types).includes(type)),
    );
  }
  function toggle(key: string, label: string) {
    return (
      <label key={key}>
        <input
          type="checkbox"
          checked={!disabled.includes(key)}
          onChange={(e) =>
            setDisabled(e.target.checked ? disabled.filter((k) => k !== key) : [...disabled, key])
          }
        />
        {label}
      </label>
    );
  }
  const playlist = isPlaylist(kind);
  const indexed = isIndexed(kind);
  const [guide, setGuide] = useState(false);

  const hints = {
    full: "Nuvora Server loads the catalog and relays video to each device. Provider credentials stay on the server.",
    api: "Nuvora Server handles browsing and library updates. Each device streams video directly from the provider, so video traffic skips your server. Video links can contain passwords.",
    direct:
      "Each Android device uses provider credentials to load its own catalog and stream video directly. Playback still requires permission from Nuvora Server.",
  };
  const [mode, setMode] = useState<Connection["mode"]>(
    proxyOnly(kind) ? "full" : (service?.mode ?? "full"),
  );
  const [showReveal, setShowReveal] = useState(false);
  const [custom, setCustom] = useState(false);
  const [lan, setLan] = useState(service?.lan ?? false);
  const preset =
    !!presetOrigin(kind) || (replace && !custom && (kind === "metadata" || kind === "debrid"));
  const path = "admin/connections" + (service ? "/" + service.id : "");
  return (
    <>
      {edit ? (
        <form
          autoComplete="off"
          onSubmit={(e) => {
            e.preventDefault();
            const form = e.currentTarget,
              data = new FormData(form);
            run(async () => {
              const url =
                kind === "addon"
                  ? single(data, "url").replace(/^stremio:\/\//i, "https://")
                  : single(data, "url");
              const plexSelection = single(data, "plexSelection") || undefined;
              if (replace && kind === "plex" && !url && !plexSelection) {
                report("Sign in with Plex and choose a server, or use an existing token.");
                form.closest("dialog")?.scrollTo(0, 0);
                return;
              }
              const endpoint =
                replace && !plexSelection
                  ? {
                      url,
                      playlist: single(data, "addonPlaylist") || undefined,
                      pin: single(data, "pin") || undefined,
                      username: single(data, "username") || undefined,
                      password: String(data.get("password") ?? "") || undefined,
                      key: single(data, "key") || undefined,
                      guide: single(data, "guide") || undefined,
                      mac: single(data, "mac").toUpperCase() || undefined,
                    }
                  : undefined;
              if (endpoint) {
                const problem = endpointProblem(kind, endpoint, mode);
                if (problem) {
                  report(problem);
                  form.closest("dialog")?.scrollTo(0, 0);
                  return;
                }
              }
              const assigned = data.getAll("profile").map(Number);
              if (
                service &&
                !service.owner &&
                !allProfiles &&
                service.profiles.some((id) => !assigned.includes(id)) &&
                !window.confirm(
                  "Unassigning a profile removes its access. Progress and favorites are kept for matching titles. Continue?",
                )
              )
                return;
              const row = await api<{ id: number }>(path, service ? "PUT" : "POST", {
                revision: service?.revision,
                label: single(data, "label"),
                kind,
                mode,
                lan: data.has("lan"),
                expose: mode !== "full" && data.has("expose"),
                capacity: data.has("capacity")
                  ? Number(data.get("capacity")) || null
                  : (service?.capacity ?? null),
                parts: data.has("parts")
                  ? data.getAll("parts").reduce<number>((mask, part) => mask | Number(part), 0)
                  : ["m3u", "xtream"].includes(kind)
                    ? 0
                    : 15,
                providerProgress: data.has("providerProgress"),
                hours: Number(data.get("hours") ?? service?.hours ?? 0),
                guideHours: Number(data.get("guideHours") ?? service?.guideHours ?? 0),
                schedule: data.has("schedule") ? readSchedule(data, "schedule") : service?.schedule,
                guideSchedule: data.has("guideSchedule")
                  ? readSchedule(data, "guideSchedule")
                  : service?.guideSchedule,
                endpoint,
                addonDisabled: kind === "addon" ? disabled : undefined,
                plexSelection,
                profiles: allProfiles ? [] : assigned,
                allProfiles,
              });
              form.reset();
              setShowReveal(false);
              await saved(row.id);
              report("Connection saved");
            });
          }}
        >
          <div className="family-grid">
            <label>
              Provider
              <select
                name="kind"
                disabled={!!service}
                value={kind}
                onChange={(e) => {
                  setManifest(undefined);
                  setDisabled([]);
                  setKind(e.target.value as Connection["kind"]);
                  setCustom(false);
                  setLan(false);
                  setMode("full");
                  setGuide(false);
                  report("");
                }}
              >
                {Object.entries(providerGroups).map(([group, items]) => (
                  <optgroup key={group} label={group}>
                    {items.map((k) => (
                      <option key={k} value={k}>
                        {providers[k]}
                      </option>
                    ))}
                  </optgroup>
                ))}
              </select>
            </label>
            <label>
              Connection name
              <input
                name="label"
                required
                defaultValue={service?.label}
                maxLength={64}
                placeholder={providers[kind]}
              />
            </label>
          </div>
          {service && (
            <label>
              <input
                type="checkbox"
                checked={replace}
                onChange={(e) => {
                  setManifest(undefined);
                  setLinked(false);
                  setReplace(e.target.checked);
                  setLan(service.lan);
                  setCustom(false);
                  setGuide(false);
                }}
              />
              Replace address and credentials
            </label>
          )}
          {replace && (
            <>
              {service && <small>Enter all details again to replace the saved credentials.</small>}
              <ProviderFields
                key={kind}
                kind={kind}
                mode={mode}
                onGuide={setGuide}
                custom={custom}
                setCustom={setCustom}
              />
            </>
          )}
          {kind === "addon" && (
            <section className="addon-review">
              {replace && (
                <label>
                  Live TV playlist URL (optional)
                  <input
                    name="addonPlaylist"
                    onChange={(e) => setLinked(Boolean(e.target.value.trim()))}
                    type="password"
                    autoComplete="new-password"
                    placeholder="https://example.org/channels.m3u"
                  />
                </label>
              )}
              <div className="feature-heading">
                <div>
                  <h3>
                    <Puzzle size={18} />
                    {manifest?.name ?? "Addon features"}
                  </h3>
                  <small>
                    {manifest
                      ? "Choose what profiles can use. Each profile can hide more features."
                      : "Check the addon’s streams and catalogs before sharing it."}
                  </small>
                </div>
                <button
                  type="button"
                  onClick={(e) => {
                    const data = new FormData(e.currentTarget.form!);
                    run(async () =>
                      setManifest(
                        await api<NonNullable<typeof manifest>>(
                          "admin/connections/inspect-addon",
                          "POST",
                          {
                            id: service?.id,
                            lan,
                            endpoint: replace
                              ? {
                                  url: single(data, "url").replace(/^stremio:\/\//i, "https://"),
                                  key: single(data, "key") || undefined,
                                }
                              : undefined,
                          },
                        ),
                      ),
                    );
                  }}
                >
                  {manifest ? "Check again" : "Review addon features"}
                </button>
              </div>
              {manifest && (
                <>
                  <div className="feature-options">
                    {supports("stream", "movie") && toggle("movie", "Movie streams")}
                    {supports("stream", "series") && toggle("series", "Series streams")}
                    {supports("meta") && toggle("meta", "Metadata")}
                    {supports("subtitles") && toggle("subtitles", "Subtitles")}
                    {(hasChannels || hasPlaylist) && toggle("live", "Live TV")}
                    {hasPlaylist && toggle("playlist", "Linked M3U channels")}
                    {hasSchedule && toggle("guide", "Programme guide")}
                    {manifest.catalogs.some(
                      (c) =>
                        (c.type === "movie" || c.type === "series") &&
                        c.extra?.some((e) => e.name === "search") &&
                        c.extra.every((e) => !e.isRequired || ["skip", "search"].includes(e.name)),
                    ) && toggle("search", "Include in Search")}
                    {manifest.catalogs.some(
                      (c) => !c.extra?.some((e) => e.isRequired && e.name !== "skip"),
                    ) && toggle("home", "Show default Home rows")}
                  </div>
                  {!hasChannels && !hasPlaylist && (
                    <small>Link an M3U playlist to add Live TV channels.</small>
                  )}
                  {manifest.catalogs.length > 0 ? (
                    <h3>Catalogs</h3>
                  ) : (
                    <small>No catalogs published by this configuration.</small>
                  )}
                  <div className="feature-options">
                    {manifest.catalogs.map((c) =>
                      toggle("catalog:" + c.type + ":" + c.id, (c.name ?? c.id) + " · " + c.type),
                    )}
                  </div>
                </>
              )}
              <small>
                Enabled movie and series search catalogs receive global search terms. Review before
                sharing.
              </small>
            </section>
          )}
          {!service?.owner && (
            <div className="connection-profiles">
              <h3>Assign to profiles</h3>
              <label>
                <input
                  type="checkbox"
                  checked={allProfiles}
                  onChange={(e) => setAllProfiles(e.target.checked)}
                />
                All current and future profiles
              </label>
              {allProfiles && (
                <small>
                  Everyone with profile access can use this connection. Each profile can hide it
                  independently.
                </small>
              )}
              <div hidden={allProfiles}>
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
                  {!profiles.length && (
                    <small>Create a profile or choose all current and future profiles.</small>
                  )}
                </div>
              </div>
            </div>
          )}
          {(!preset || !proxyOnly(kind)) && (
            <details
              key={"network-" + kind}
              className="network-settings"
              open={kind === "smb" || !!service?.lan || service?.expose}
            >
              <summary>
                {proxyOnly(kind) ? "Network" : "Routing and network"}{" "}
                <small>
                  {isMetadata(kind) ? "Server only" : routes[mode]}
                  {kind === "stalker" ? " · 1 stream" : ""}
                  {lan && !preset ? " · LAN allowed" : ""}
                </small>
              </summary>
              <div className="route-options">
                {proxyOnly(kind) ? (
                  <p>
                    {isMetadata(kind)
                      ? "Metadata requests go through Nuvora Server."
                      : kind === "stalker"
                        ? "Full proxy only. One stream at a time across assigned profiles."
                        : "Folder shares use Full proxy. Credentials stay on the server."}
                  </p>
                ) : (
                  <>
                    <label>
                      Routing
                      <select
                        value={mode}
                        onChange={(e) => setMode(e.target.value as Connection["mode"])}
                      >
                        {routing.map((v) => (
                          <option key={v} value={v}>
                            {routes[v]}
                          </option>
                        ))}
                      </select>
                    </label>
                    <p>{hints[mode]}</p>
                    {mode !== "full" && (
                      <label className="exposure" key={mode}>
                        <input
                          name="expose"
                          type="checkbox"
                          required
                          defaultChecked={service?.mode === mode && service.expose}
                        />
                        I allow playback devices to receive reusable credentials.
                      </label>
                    )}
                  </>
                )}
                {!preset && (
                  <>
                    <label>
                      <input
                        name="lan"
                        type="checkbox"
                        checked={lan}
                        onChange={(e) => setLan(e.target.checked)}
                      />
                      Allow private addresses on the server’s LAN
                    </label>
                    <p>Required for private addresses on the server’s network, even with HTTPS.</p>
                  </>
                )}
              </div>
            </details>
          )}
          {["m3u", "xtream"].includes(kind) && (
            <fieldset key={"parts-" + kind} className="import-options">
              <legend>
                <ListChecks size={18} />
                Import content
              </legend>
              <div className="feature-options">
                {["Channels", "Movies", "Series", "Radio"].map((label, i) => (
                  <label key={label}>
                    <input
                      type="checkbox"
                      name="parts"
                      value={1 << i}
                      defaultChecked={!!((service?.parts ?? 15) & (1 << i))}
                    />
                    {label}
                  </label>
                ))}
              </div>
            </fieldset>
          )}
          {indexed && (
            <details className="refresh-settings" key={"refresh-" + kind}>
              <summary>
                <CalendarClock size={18} />
                Refresh schedule
              </summary>
              {mode === "direct" && (
                <small>
                  Each Android device refreshes when you next open the source after the scheduled
                  time.
                </small>
              )}
              <ScheduleEditor
                title={
                  playlist
                    ? "Channel list"
                    : kind === "debrid" || cloudFiles(kind)
                      ? "Downloads"
                      : "Library"
                }
                name="hours"
                isNew={!service}
                interval={service?.hours ?? 24}
                plan={service?.schedule}
              />
              {playlist && (kind === "xtream" || guide || !replace) && (
                <ScheduleEditor
                  title="Programme guide"
                  name="guideHours"
                  isNew={!service || (replace && !service.guideHours)}
                  interval={service && (!replace || service.guideHours) ? service.guideHours : 24}
                  plan={service?.guideSchedule}
                />
              )}
            </details>
          )}
          {!isMetadata(kind) && kind !== "stalker" && (
            <label className="stream-limit">
              <span>
                <strong>
                  <Users size={18} />
                  Stream limit
                </strong>
                <small>Maximum simultaneous streams across profiles.</small>
              </span>
              <input
                type="number"
                min={1}
                max={999}
                name="capacity"
                defaultValue={service?.capacity ?? ""}
                placeholder="Unlimited"
              />
            </label>
          )}
          {service?.owner && ["jellyfin", "emby", "plex"].includes(kind) && (
            <label>
              <input
                type="checkbox"
                name="providerProgress"
                defaultChecked={service.providerProgress}
              />
              Send this profile’s progress to the media server
            </label>
          )}
          <div className="template-actions connection-save">
            <button type="submit" className="primary">
              Save connection
            </button>
            {service && (
              <button
                type="button"
                onClick={() => {
                  setReplace(false);
                  setCustom(false);
                  setGuide(false);
                  setLan(service.lan);
                  setMode(proxyOnly(kind) ? "full" : service.mode);
                  setAllProfiles(service.allProfiles);
                  setEdit(false);
                  report("");
                }}
              >
                Cancel
              </button>
            )}
          </div>
        </form>
      ) : (
        service && (
          <>
            <p>
              {providers[service.kind]} · {isMetadata(kind) ? "Server only" : routes[mode]}
              {kind === "stalker" ? " · 1 stream" : ""}
              {service.lan ? " · LAN allowed" : ""}
            </p>
            {!proxyOnly(kind) && <p>{hints[mode]}</p>}
            <h3>{service.owner ? "Profile-only connection" : "Assigned profiles"}</h3>
            <p>
              {service.allProfiles
                ? "All current and future profiles"
                : profiles
                    .filter((p) => service.profiles.includes(p.id))
                    .map((p) => p.name)
                    .join(", ") || "None assigned. Edit this connection to give profiles access."}
            </p>
            {service.schedule && <p>Refresh · {scheduleLabel(service.schedule)}</p>}
            {service.guideSchedule && <p>Guide · {scheduleLabel(service.guideSchedule)}</p>}
            {indexed &&
              mode !== "direct" &&
              (job ? (
                <RefreshProgress job={job} />
              ) : (
                <p>
                  {service.lastError ??
                    (service.refreshed
                      ? "Updated " + dashboardTime(new Date(service.refreshed))
                      : "Not refreshed yet")}
                </p>
              ))}
            <div className="template-actions">
              <button
                className="primary"
                type="button"
                onClick={() => {
                  setEdit(true);
                  setShowReveal(false);
                  report("");
                }}
              >
                Edit connection
              </button>
              <button
                type="button"
                onClick={() =>
                  run(async () => {
                    await api(path + "/test", "POST");
                    report(
                      kind === "stalker"
                        ? "Portal registration verified."
                        : providers[kind] + " responded successfully.",
                    );
                  })
                }
              >
                Test connection
              </button>
              {indexed && mode !== "direct" && service.profiles.length > 0 && (
                <button
                  type="button"
                  disabled={busy(job)}
                  onClick={() =>
                    run(async () => {
                      await api(path + "/refresh-job", "POST");
                      report("");
                      refresh();
                    })
                  }
                >
                  {busy(job)
                    ? "Refreshing…"
                    : job?.state === "failed"
                      ? "Retry refresh"
                      : "Refresh now"}
                </button>
              )}
            </div>
            <details onToggle={(e) => setShowReveal(e.currentTarget.open)}>
              <summary>Reveal stored credentials</summary>
              {showReveal && <CredentialReveal path={path} kind={kind} run={run} />}
            </details>
            <button
              className="danger"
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
                  });
              }}
            >
              Remove connection
            </button>
          </>
        )
      )}
    </>
  );
}
