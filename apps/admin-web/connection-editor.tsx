import { useState } from "react";
import { type Connection, kinds, routing } from "../../core/connections.ts";
import { api } from "../../packages/api/client.ts";
import { type Profile, type Run, single } from "./family-fields.ts";
export const providers = {
  m3u: "M3U playlist",
  xtream: "Xtream Codes",
  jellyfin: "Jellyfin",
  emby: "Emby",
  plex: "Plex",
  webdav: "WebDAV",
  addon: "Streaming addon",
  debrid: "Debrid",
  metadata: "TMDB",
};
export const routes = { direct: "Direct", api: "API proxy", full: "Full proxy" };
export function ConnectionEditor({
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
  const [kind, setKind] = useState<Connection["kind"]>(service?.kind ?? "m3u");
  const [edit, setEdit] = useState(!service);
  const [replace, setReplace] = useState(!service);
  const playlist = kind === "m3u" || kind === "xtream";
  const media = kind === "jellyfin" || kind === "emby";
  const indexed = kind !== "addon" && kind !== "metadata";
  const addresses = {
    m3u: "Playlist URL",
    xtream: "Server URL",
    jellyfin: "Server URL",
    emby: "Server URL",
    plex: "Server URL",
    webdav: "Directory URL",
    addon: "Manifest URL",
    debrid: "Downloads feed or API URL",
    metadata: "TMDB API URL",
  };
  const hints = {
    full: "Nuvora handles browsing and streams video through the server. Provider credentials stay on the server.",
    api: "Nuvora handles browsing. Devices play video directly and must be able to reach the provider. Video links can contain passwords.",
    direct:
      "Devices connect directly for playback and supported browsing. This can share tokens and private links. Nuvora still refreshes indexed sources.",
  };
  const [mode, setMode] = useState(service?.mode ?? "full");
  const [secret, reveal] = useState<string>();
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
              const url = single(data, "url");
              const assigned = data.getAll("profile").map(Number);
              if (
                service &&
                !service.owner &&
                service.profiles.some((id) => !assigned.includes(id)) &&
                !window.confirm(
                  "Unassigning a profile removes its indexed titles and progress for this connection. Continue?",
                )
              )
                return;
              const row = await api<{ id: number }>(path, service ? "PUT" : "POST", {
                revision: service?.revision,
                label: single(data, "label"),
                kind: service?.kind ?? single(data, "kind"),
                mode,
                lan: data.has("lan"),
                expose: mode !== "full" && data.has("expose"),
                capacity: data.has("capacity")
                  ? Number(data.get("capacity")) || null
                  : (service?.capacity ?? null),
                hours: Number(data.get("hours") ?? service?.hours ?? 0),
                guideHours: Number(data.get("guideHours") ?? service?.guideHours ?? 0),
                endpoint: url
                  ? {
                      url,
                      username: single(data, "user") || undefined,
                      password: String(data.get("password") ?? "") || undefined,
                      key: single(data, "key") || undefined,
                      guide: single(data, "guide") || undefined,
                    }
                  : undefined,
                profiles: assigned,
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
              <select
                name="kind"
                disabled={!!service}
                value={kind}
                onChange={(e) => {
                  setKind(e.target.value as Connection["kind"]);
                  setMode("full");
                }}
              >
                {kinds.map((k) => (
                  <option key={k} value={k}>
                    {providers[k]}
                  </option>
                ))}
              </select>
            </label>
          </div>
          {kind === "addon" && (
            <p>
              Use the full manifest URL, including any configuration. Assign it to profiles below.
              Server-wide host rules live in Addon policy.
            </p>
          )}
          {service && (
            <label>
              <input
                type="checkbox"
                checked={replace}
                onChange={(e) => setReplace(e.target.checked)}
              />
              Replace address and credentials
            </label>
          )}
          {replace && (
            <div key={kind} className="family-grid">
              {service && (
                <small className="wide">
                  Enter all credentials again. These fields replace the saved connection details.
                </small>
              )}
              <label>
                {addresses[kind]}
                <input
                  name="url"
                  required
                  type="password"
                  autoComplete="new-password"
                  placeholder={kind === "addon" ? "https://…/manifest.json" : "https://"}
                />
              </label>
              {(kind === "xtream" || kind === "webdav" || media) && (
                <label>
                  {media ? "Media user ID" : "Username"}
                  <input name="user" required={kind === "xtream"} />
                </label>
              )}
              {(kind === "xtream" || kind === "webdav") && (
                <label>
                  Password
                  <input
                    type="password"
                    required={kind === "xtream"}
                    name="password"
                    autoComplete="new-password"
                  />
                </label>
              )}
              {!playlist && (
                <label>
                  {kind === "plex" ? "Plex token" : "API key or token"}
                  <input type="password" name="key" autoComplete="new-password" />
                </label>
              )}
              {playlist && (
                <label>
                  XMLTV guide URL (optional)
                  <input type="password" name="guide" autoComplete="new-password" />
                </label>
              )}
            </div>
          )}
          <div className="route-options">
            <label>
              Routing
              <select
                value={mode}
                disabled={kind === "webdav"}
                onChange={(e) => setMode(e.target.value as Connection["mode"])}
              >
                {routing.map((v) => (
                  <option key={v} value={v}>
                    {routes[v]}
                  </option>
                ))}
              </select>
            </label>
            <p>
              {kind === "webdav" ? "WebDAV requires Full proxy. " : null}
              {hints[mode]}
            </p>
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
            <label>
              <input key={kind} name="lan" type="checkbox" defaultChecked={service?.lan} />
              Allow private addresses on the server’s LAN
            </label>
            <p>
              Enable this if the address resolves to a private IP, even with HTTPS. Nuvora uses the
              server’s network. This also allows unencrypted local HTTP.
            </p>
          </div>
          {indexed && (
            <details>
              <summary>Refresh schedule</summary>
              <p>Enter 1–24 hours between updates or 0 to turn off automatic updates.</p>
              <div className="family-grid">
                <label>
                  {playlist ? "Playlist" : "Library"} refresh (hours)
                  <input
                    name="hours"
                    type="number"
                    min={0}
                    max={24}
                    defaultValue={service?.hours ?? 24}
                  />
                </label>
                {playlist && (
                  <label>
                    Guide refresh (hours)
                    <input
                      name="guideHours"
                      type="number"
                      min={0}
                      max={24}
                      defaultValue={service?.guideHours ?? 24}
                    />
                  </label>
                )}
              </div>
            </details>
          )}
          {kind !== "metadata" && (
            <label>
              Stream limit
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
          {!service?.owner && (
            <div>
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
            </div>
          )}
          <div className="template-actions">
            <button type="submit" className="primary">
              Save connection
            </button>
            {service && (
              <button
                type="button"
                onClick={() => {
                  setReplace(false);
                  setMode(service.mode);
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
              {providers[service.kind]} · {routes[mode]}
              {service.lan ? " · LAN allowed" : ""}
            </p>
            <h3>{service.owner ? "Profile-only connection" : "Assigned profiles"}</h3>
            <p>
              {profiles
                .filter((p) => service.profiles.includes(p.id))
                .map((p) => p.name)
                .join(", ") || "None assigned. Edit this connection to give profiles access."}
            </p>
            {indexed && (
              <p>
                {service.lastError ??
                  (service.refreshed
                    ? "Updated " + new Date(service.refreshed).toLocaleString()
                    : "Not refreshed yet")}
              </p>
            )}
            <div className="template-actions">
              <button
                className="primary"
                type="button"
                onClick={() => {
                  setEdit(true);
                  reveal(undefined);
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
                      "The provider responded. Playback and guide data still need to be checked.",
                    );
                  })
                }
              >
                Test connection
              </button>
              {indexed && service.profiles.length > 0 && (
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
            </div>
            <details
              onToggle={(e) => {
                if (!e.currentTarget.open) reveal(undefined);
              }}
            >
              <summary>Reveal stored credentials</summary>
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
