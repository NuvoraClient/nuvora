import { useEffect, useState } from "react";
import { isPlaylist, type ProviderKind } from "../../core/connections.ts";
import { appearance, destination, source } from "../../core/customization.ts";
import { releaseTypes, subtitleTypes } from "../../core/sync.ts";
import { api } from "../../packages/api/client.ts";
import { settingName } from "./family-fields.ts";

type Fields = Record<string, unknown>;
type Channel = { id: number; title: string; name: string; playlist: number; identity: string };
type SourceChoice = { name: string; ref: string; kind: ProviderKind | null };
function guidePlaylist(row: SourceChoice) {
  return row.kind === null || isPlaylist(row.kind);
}
type Choices = {
  playlists: (SourceChoice & { id: number })[];
  channels: Channel[];
  direct: SourceChoice[];
};
type Update = (v: Fields) => void;
const commands: Record<string, string[]> = {
  Home: ["Search", "Settings", "Live TV", "Movies", "Series", "My list", "Favorites", "Recordings"],
  "TV guide": ["Now", "Next day", "Previous day", "Groups", "Favorites", "Programme details"],
  "Live player": [
    "Channel up",
    "Channel down",
    "Last channel",
    "Mini guide",
    "Multiview",
    "Playback options",
    "Stream type",
    "Tracks",
    "Play or pause",
  ],
  "Movie or episode": [
    "Play or pause",
    "Rewind",
    "Fast forward",
    "Tracks",
    "Subtitles",
    "Playback speed",
    "Episodes",
    "Next episode",
    "Previous episode",
    "Playback options",
  ],
};
const buttons: Record<string, string> = {
  82: "Menu",
  165: "Info",
  172: "Guide",
  166: "Channel up",
  167: "Channel down",
  229: "Last channel",
  175: "Captions",
  222: "Audio",
  174: "Bookmark",
  85: "Play or pause",
  126: "Play",
  127: "Pause",
  86: "Stop",
  87: "Next",
  88: "Previous",
  89: "Rewind",
  90: "Fast forward",
  183: "Red",
  184: "Green",
  185: "Yellow",
  186: "Blue",
  ...Object.fromEntries(Array.from({ length: 12 }, (_, i) => [131 + i, "F" + (i + 1)])),
};
const arrows = { 19: "Up", 20: "Down", 21: "Left", 22: "Right", 23: "Select" };
function Remote({ data, save }: { data: Fields; save: Update }) {
  const [screen, set] = useState("Home");
  const [code, key] = useState("183");
  const [hold, press] = useState(false);
  const mapping = (data[screen] ?? {}) as Fields;
  const names: Record<string, string> = ["Home", "TV guide"].includes(screen)
    ? buttons
    : { ...buttons, ...arrows };
  const id = code + (hold ? "+" : "");
  function bind(id: string, value?: string) {
    const next = { ...mapping, [id]: value };
    if (!value) delete next[id];
    save({ ...data, [screen]: next });
  }
  return (
    <>
      <label>
        Screen
        <select
          value={screen}
          onChange={(e) => {
            set(e.target.value);
            key("183");
          }}
        >
          {Object.keys(commands).map((v) => (
            <option key={v}>{v}</option>
          ))}
        </select>
      </label>
      <div className="family-grid">
        <label>
          Button
          <select value={code} onChange={(e) => key(e.target.value)}>
            {Object.entries(names).map(([v, n]) => (
              <option key={v} value={v}>
                {n}
              </option>
            ))}
          </select>
        </label>
        <label>
          Gesture
          <select
            value={hold ? "hold" : "press"}
            onChange={(e) => press(e.target.value === "hold")}
          >
            <option value="press">Press</option>
            <option value="hold">Hold</option>
          </select>
        </label>
      </div>
      <label>
        Shortcut
        <select value={String(mapping[id] ?? "")} onChange={(e) => bind(id, e.target.value)}>
          <option value="">Default</option>
          {commands[screen]?.map((v) => (
            <option key={v}>{v}</option>
          ))}
        </select>
      </label>
      {Object.entries(mapping).map(([id, v]) => (
        <button type="button" key={id} onClick={() => bind(id)}>
          {id.endsWith("+") ? "Hold" : "Press"} {names[id.replace("+", "")] ?? id} · {String(v)} ·
          Remove
        </button>
      ))}
    </>
  );
}
function GuideFields({
  data,
  save,
  choices,
  channel,
  search,
}: {
  data: Fields;
  save: Update;
  choices: Choices;
  channel: boolean;
  search: (s: string) => void;
}) {
  return (
    <>
      <label>
        Playlist
        <select
          value={String(data.playlist ?? "")}
          onChange={(e) => save({ playlist: Number(e.target.value) || undefined })}
        >
          <option value="">All playlists</option>
          {choices.playlists.filter(guidePlaylist).map((p) => (
            <option key={p.id} value={p.id}>
              {p.name}
            </option>
          ))}
        </select>
      </label>
      <label>
        Group name
        <input
          value={String(data.group ?? "")}
          onChange={(e) => save({ ...data, group: e.target.value || undefined })}
        />
      </label>
      <label>
        <input
          type="checkbox"
          checked={!!data.favorites}
          onChange={(e) => save({ ...data, favorites: e.target.checked })}
        />
        Favorites only
      </label>
      {channel && (
        <ChannelPicker
          choices={choices}
          label="Channel"
          search={search}
          value={Number(data.channel)}
          playlist={Number(data.playlist)}
          choose={(c) =>
            save({ ...data, channel: c.id, identity: c.identity, playlist: c.playlist })
          }
        />
      )}
    </>
  );
}
function ChannelPicker({
  choices,
  label,
  search,
  value,
  playlist,
  choose,
}: {
  choices: Choices;
  label: string;
  search: (v: string) => void;
  value?: number;
  playlist?: number;
  choose: (c: Channel) => void;
}) {
  const rows = choices.channels.filter((c) => !playlist || c.playlist === playlist);
  return (
    <>
      <label>
        Find {label.toLowerCase()}
        <input
          type="search"
          onChange={(e) => search(e.target.value)}
          placeholder="Search channels"
        />
      </label>
      <label>
        {label}
        <select
          value={value || ""}
          onChange={(e) => {
            const c = rows.find((r) => r.id === Number(e.target.value));
            if (c) choose(c);
          }}
        >
          <option value="" disabled>
            Choose channel
          </option>
          {!!value && !rows.some((r) => r.id === value) && (
            <option value={value}>Channel #{value}</option>
          )}
          {rows.map((c) => (
            <option key={c.playlist + "-" + c.id} value={c.id}>
              {c.title} · {c.name}
            </option>
          ))}
        </select>
      </label>
    </>
  );
}
function Theme({ data, save }: { data: Fields; save: Update }) {
  const style = (data.values ?? {}) as Fields;
  return (
    <>
      <label>
        Theme name
        <input
          required
          value={String(data.name ?? "")}
          onChange={(e) => save({ ...data, name: e.target.value })}
        />
      </label>
      <div
        className="theme-sample"
        style={{
          background: String(style.canvas ?? "#101018"),
          color: String(style.ink ?? "#ffffff"),
          fontSize: Number(style.fontScale ?? 100) + "%",
          borderColor: String(style.accent ?? "#8b5cf6"),
        }}
      >
        Nuvora · Featured
      </div>
      <div className="family-grid">
        {Object.entries(appearance).map(([key, rule]) => {
          const schema = rule.toJSONSchema();
          const set = (v: unknown) => save({ ...data, values: { ...style, [key]: v } });
          const options = schema.type === "boolean" ? [true, false] : schema.enum;
          return (
            <label key={key} htmlFor={"theme-" + key}>
              {settingName(key)}
              {options ? (
                <select
                  id={"theme-" + key}
                  value={JSON.stringify(style[key]) ?? ""}
                  onChange={(e) => set(e.target.value ? JSON.parse(e.target.value) : undefined)}
                >
                  <option value="">Inherit</option>
                  {options.map((v) => (
                    <option key={String(v)} value={JSON.stringify(v)}>
                      {String(v)}
                    </option>
                  ))}
                </select>
              ) : (
                <span className="bar">
                  <input
                    type="color"
                    id={"theme-" + key}
                    value={String(style[key] ?? "#101018")}
                    onChange={(e) => set(e.target.value)}
                  />
                  <button type="button" onClick={() => set(undefined)}>
                    Reset
                  </button>
                </span>
              )}
            </label>
          );
        })}
      </div>
    </>
  );
}
export function base(name: string): unknown {
  if (name === "navigation")
    return ["home", "movies", "series", "live"].map((page) => ({
      page,
      id: page,
      title: settingName(page),
    }));
  if (name === "shelves")
    return ["list", "movies", "series", "newMovies", "newSeries"].map((source) => ({
      source,
      id: source,
      title: settingName(source),
    }));
  if (name === "sourceReleaseOrder") return releaseTypes;
  if (name === "subtitleTypeOrder") return subtitleTypes;
  if (name === "rows") return ["list", "movies", "series", "newMovies", "newSeries"];
  if (name === "tabs") return ["home", "movies", "series", "live"];
  return name === "customThemes" ? [] : {};
}
export function VisualSetting({
  name,
  value,
  profile,
  includeRemux,
  onChange,
}: {
  name: string;
  value: unknown;
  profile?: number;
  includeRemux?: boolean;
  onChange?: (value: unknown) => void;
}) {
  const [local, store] = useState<unknown>(() => value ?? base(name));
  const draft = onChange ? value : local;
  function set(next: unknown) {
    if (onChange) onChange(next);
    else store(next);
  }
  const [index, focus] = useState(0);
  const [term, search] = useState("");
  const [choices, show] = useState<Choices>({ playlists: [], channels: [], direct: [] });
  const [error, warn] = useState(false);
  const [channel, select] = useState(0);
  const nav = name === "navigation",
    themes = name === "customThemes",
    layout = nav || name === "shelves";
  const allRows = Array.isArray(draft) ? (draft as (Fields | string)[]) : [];
  const remux = name === "sourceReleaseOrder" && !includeRemux ? allRows.indexOf("Remux") : -1;
  const rows = remux < 0 ? allRows : allRows.filter((_, i) => i !== remux);
  const item = rows[index];
  const fields = (typeof item === "object" ? item : {}) as Fields;
  const data = draft as Fields;
  const list = nav ? (fields.scope as Fields)?.playlist : data.playlist;
  useEffect(() => {
    if (
      !profile ||
      ![
        "navigation",
        "shelves",
        "startGroup",
        "startChannel",
        "backupChannels",
        "channelFormats",
      ].includes(name)
    )
      return;
    let current = true;
    const timer = setTimeout(
      () =>
        api<Choices>(
          "admin/profiles/" +
            profile +
            "/options?q=" +
            encodeURIComponent(term) +
            (list ? "&playlist=" + list : ""),
        )
          .then((v) => {
            if (current) {
              show(v);
              warn(false);
            }
          })
          .catch(() => {
            if (current) warn(true);
          }),
      200,
    );
    return () => {
      current = false;
      clearTimeout(timer);
    };
  }, [profile, name, term, list]);
  function update(next: Fields) {
    set(rows.map((v, i) => (i === index ? next : v)));
  }
  function move(to: number) {
    const next = rows.slice();
    next.splice(to, 0, ...next.splice(index, 1));
    if (remux >= 0) next.splice(remux, 0, "Remux");
    set(next);
    focus(to);
  }
  function add() {
    const id = crypto.randomUUID();
    set([
      ...rows,
      themes
        ? { name: "New theme", values: {} }
        : nav
          ? { id, page: "search", title: "Search" }
          : { id, source: "movies", title: "Movies" },
    ]);
    focus(rows.length);
  }
  const picker = { choices, search };
  const addons = choices.direct.filter((row) => row.kind === "addon");
  const servers = [...choices.playlists, ...choices.direct].filter((row) =>
    ["jellyfin", "emby", "plex", "webdav", "smb"].includes(row.kind ?? ""),
  );
  const current = nav ? fields.page : fields.source;
  const sources =
    current === "addon"
      ? addons
      : current === "server"
        ? servers
        : ["now", "upcoming", "liveFavorites"].includes(String(current))
          ? choices.playlists.filter(guidePlaylist)
          : choices.playlists;
  const remove = (id: string) => {
    const copy = { ...data };
    delete copy[id];
    set(copy);
  };
  return (
    <fieldset className="visual-setting">
      <legend>{settingName(name)}</legend>
      <input name="value" type="hidden" value={JSON.stringify(draft)} />
      {error && <p role="alert">Could not load playlists. Retry the search.</p>}
      {name === "remote" ? (
        <Remote data={data} save={set} />
      ) : name === "startGroup" || name === "startChannel" ? (
        <GuideFields data={data} save={set} channel={name === "startChannel"} {...picker} />
      ) : name === "channelFormats" || name === "backupChannels" ? (
        <>
          <ChannelPicker {...picker} label="Channel" value={channel} choose={(c) => select(c.id)} />
          {!!channel &&
            (name === "channelFormats" ? (
              <label>
                Stream type
                <select
                  value={String(data[channel] ?? "")}
                  onChange={(e) =>
                    e.target.value
                      ? set({ ...data, [channel]: e.target.value })
                      : remove(String(channel))
                  }
                >
                  <option value="">Automatic</option>
                  <option>HLS</option>
                  <option>TS</option>
                  <option>DASH</option>
                </select>
              </label>
            ) : (
              <ChannelPicker
                {...picker}
                label="Backup channel"
                value={Number((data[channel] as Fields)?.id)}
                choose={(c) => {
                  if (c.id !== channel)
                    set({ ...data, [channel]: { id: c.id, playlist: c.playlist } });
                }}
              />
            ))}
          {Object.entries(data).map(([id, v]) => (
            <button type="button" key={id} onClick={() => remove(id)}>
              #{id} → {typeof v === "string" ? v : "#" + (v as Fields).id} · Remove
            </button>
          ))}
        </>
      ) : (
        <>
          {remux >= 0 && <p>Turn on “Include Remux in automatic playback” to set its priority.</p>}
          <div className="setting-preview">
            {rows.map((row, i) => (
              <button
                type="button"
                key={typeof row === "string" ? row : String(row.id ?? i)}
                aria-pressed={i === index}
                onClick={() => focus(i)}
              >
                {typeof row === "string" ? row : String(row.title ?? row.name)}
                {typeof row === "object" && row.hidden ? " · Hidden" : ""}
              </button>
            ))}
          </div>
          <div className="bar">
            {(layout || themes) && (
              <button type="button" onClick={add}>
                Add {nav ? "tab" : themes ? "theme" : "row"}
              </button>
            )}
            {item && (
              <>
                <button type="button" disabled={!index} onClick={() => move(index - 1)}>
                  Earlier
                </button>
                <button
                  type="button"
                  disabled={index === rows.length - 1}
                  onClick={() => move(index + 1)}
                >
                  Later
                </button>
                {(layout || themes) && (
                  <button
                    type="button"
                    disabled={fields.page === "home"}
                    onClick={() => {
                      set(rows.filter((_, i) => i !== index));
                      focus(Math.max(0, index - 1));
                    }}
                  >
                    Remove
                  </button>
                )}
              </>
            )}
          </div>
          {item && themes && <Theme data={fields} save={update} />}
          {item && layout && (
            <>
              <label>
                Title
                <input
                  required
                  maxLength={80}
                  value={String(fields.title)}
                  onChange={(e) => update({ ...fields, title: e.target.value })}
                />
              </label>
              <label>
                {nav ? "Destination" : "Source"}
                <select
                  value={String(current)}
                  disabled={fields.page === "home"}
                  onChange={(e) =>
                    update({
                      id: fields.id,
                      title: fields.title,
                      [nav ? "page" : "source"]: e.target.value,
                      ...(nav && e.target.value === "addon" ? { ref: addons[0]?.ref } : {}),
                    })
                  }
                >
                  {(nav ? [...destination.options, "group", "addon"] : source.options).map((v) => (
                    <option key={v} value={v} disabled={v === "addon" && !addons.length}>
                      {settingName(v)}
                    </option>
                  ))}
                </select>
              </label>
              {nav && current === "addon" && (
                <label>
                  Direct addon
                  <select
                    required
                    value={String(fields.ref ?? "")}
                    onChange={(e) => update({ ...fields, ref: e.target.value })}
                  >
                    <option value="">Select an addon</option>
                    {addons.map((a) => (
                      <option key={a.ref} value={a.ref}>
                        {a.name}
                      </option>
                    ))}
                  </select>
                  Opens the first available catalog. Choose a specific catalog on Android.
                </label>
              )}
              {nav && current === "group" && (
                <GuideFields
                  {...picker}
                  channel={false}
                  data={(fields.scope as Fields) ?? {}}
                  save={(scope) => update({ ...fields, scope })}
                />
              )}
              {!nav && (
                <>
                  <div className="family-grid">
                    {["genre", "filter", "year", "count"].map((key) => (
                      <label key={key}>
                        {settingName(key)}
                        <input
                          type={["count", "year"].includes(key) ? "number" : "text"}
                          value={String(fields[key] ?? "")}
                          onChange={(e) =>
                            update({
                              ...fields,
                              [key]: e.target.value
                                ? e.target.type === "number"
                                  ? Number(e.target.value)
                                  : e.target.value
                                : undefined,
                            })
                          }
                        />
                      </label>
                    ))}
                  </div>
                  {Object.entries({
                    style: ["Auto", "Poster", "Landscape", "Compact"],
                    size: ["Small", "Normal", "Large"],
                    sort: ["Provider", "Title", "Newest", "Oldest"],
                  }).map(([key, values]) => (
                    <label key={key}>
                      {settingName(key)}
                      <select
                        value={String(fields[key] ?? "")}
                        onChange={(e) => update({ ...fields, [key]: e.target.value || undefined })}
                      >
                        <option value="">Default</option>
                        {values.map((v) => (
                          <option key={v}>{v}</option>
                        ))}
                      </select>
                    </label>
                  ))}
                  {["now", "upcoming", "liveFavorites", "shows", "vod", "addon", "server"].includes(
                    String(current),
                  ) &&
                    sources.map((p) => (
                      <label key={p.ref}>
                        <input
                          type="checkbox"
                          checked={((fields.refs ?? []) as string[]).includes(p.ref)}
                          onChange={(e) => {
                            const refs = (fields.refs ?? []) as string[];
                            update({
                              ...fields,
                              refs: e.target.checked
                                ? [...refs, p.ref]
                                : refs.filter((v) => v !== p.ref),
                            });
                          }}
                        />
                        {p.name}
                      </label>
                    ))}
                </>
              )}
              <label>
                <input
                  type="checkbox"
                  disabled={fields.page === "home"}
                  checked={!!fields.hidden}
                  onChange={(e) => update({ ...fields, hidden: e.target.checked })}
                />
                Hidden
              </label>
            </>
          )}
        </>
      )}
      {!onChange && (
        <button
          type="button"
          onClick={() => {
            focus(0);
            set(value ?? base(name));
          }}
        >
          Discard edits
        </button>
      )}
    </fieldset>
  );
}
