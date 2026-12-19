import {
  Cable,
  Clapperboard,
  CloudDownload,
  Eye,
  EyeOff,
  FolderOpen,
  ListVideo,
  Plug,
  RadioTower,
  Server,
  Tv,
} from "lucide-react";
import { useId, useState } from "react";
import {
  type Connection,
  debridOrigin,
  isPlaylist,
  type ProviderKind,
  tmdbOrigin,
} from "../../core/connections.ts";

export const providers = {
  m3u: "M3U playlist",
  xtream: "Xtream Codes",
  stalker: "Stalker Portal (MAG)",
  jellyfin: "Jellyfin",
  emby: "Emby",
  plex: "Plex",
  webdav: "WebDAV",
  addon: "Streaming addon",
  debrid: "Debrid downloads",
  metadata: "TMDB",
} satisfies Record<ProviderKind, string>;
export const providerGroups = {
  "Live TV": ["m3u", "xtream", "stalker"],
  "Media servers and folders": ["jellyfin", "emby", "plex", "webdav"],
  "Streaming and cloud": ["addon", "debrid"],
  "Movie and series details": ["metadata"],
} satisfies Record<string, ProviderKind[]>;

const icons = {
  m3u: ListVideo,
  xtream: Tv,
  stalker: RadioTower,
  jellyfin: Server,
  emby: Server,
  plex: Server,
  webdav: FolderOpen,
  addon: Plug,
  debrid: CloudDownload,
  metadata: Clapperboard,
};
export function ProviderIcon({ kind }: { kind: ProviderKind }) {
  const Icon = icons[kind] ?? Cable;
  return <Icon aria-hidden="true" />;
}

const instructions = {
  m3u: "Use the full M3U or M3U8 channel list URL, including any sign-in details.",
  xtream:
    "Enter the server address and port. Nuvora fetches the playlist and TV guide using your Xtream login.",
  stalker:
    "Live TV only. Use a MAC address your provider has registered for Nuvora Server. The portal URL must end in /portal.php or /server/load.php.",
  jellyfin:
    "Use the user ID from the Jellyfin user page and an access token for this server. Nuvora indexes movies and episodes.",
  emby: "Use the ID of the Emby user whose library you want to share. Leave /emby off the server URL.",
  plex: "Enter the address of your Plex Media Server and its X-Plex-Token.",
  webdav: "Choose the directory to scan. For guest access, leave both sign-in fields empty.",
  addon:
    "Paste the full configured URL ending in /manifest.json. Server-wide host rules live in Addon policy.",
  debrid:
    "Index existing downloads. A custom feed must return a JSON list with filename and download fields.",
  metadata:
    "Use the API read access token from your TMDB account. Nuvora Server looks up movie and series details by IMDb ID.",
};
export function ProviderHelp({ kind }: { kind: ProviderKind }) {
  return (
    <p className="provider-help">
      <ProviderIcon kind={kind} />
      {instructions[kind]}
    </p>
  );
}

type FieldName = keyof NonNullable<Connection["endpoint"]>;
type Field = {
  name: FieldName;
  label: string;
  example?: string;
  visible?: boolean;
  optional?: boolean;
  half?: boolean;
};
const secret = (label: string, optional = false): Field => ({ name: "key", label, optional });
const address = (label: string, example: string, visible = false): Field => ({
  name: "url",
  label,
  example,
  visible,
});
const credentials = (optional = false): Field[] => [
  { name: "username", label: "Username", visible: true, optional, half: true },
  { name: "password", label: "Password", optional, half: true },
];
function fields(kind: ProviderKind, mode: Connection["mode"], custom: boolean): Field[] {
  switch (kind) {
    case "m3u":
      return [address("Playlist URL", "https://tv.example/list.m3u")];
    case "xtream":
      return [address("Xtream server URL", "https://tv.example:8443", true), ...credentials()];
    case "stalker":
      return [
        address("Portal URL", "https://tv.example/portal.php", true),
        { name: "mac", label: "Registered MAC address", example: "XX:XX:XX:XX:XX:XX" },
      ];
    case "jellyfin":
    case "emby":
      return [
        address(providers[kind] + " server URL", "https://" + kind + ".example:8920", true),
        { name: "username", label: providers[kind] + " media user ID", visible: true, half: true },
        { ...secret(providers[kind] + " access token"), half: true },
      ];
    case "plex":
      return [address("Plex server URL", "https://plex.example:32400", true), secret("Plex token")];
    case "webdav":
      return [
        address("WebDAV directory URL", "https://files.example/videos/"),
        ...credentials(true),
      ];
    case "addon":
      return [
        address("Manifest URL", "https://addon.example/config/manifest.json"),
        ...(mode === "direct" ? [] : [secret("Addon bearer token", true)]),
      ];
    case "debrid":
      return custom
        ? [
            address("Downloads feed URL", "https://cloud.example/downloads"),
            secret("Feed bearer token", true),
          ]
        : [secret("Real-Debrid API token")];
    case "metadata":
      return [
        ...(custom ? [address("TMDB API origin", tmdbOrigin, true)] : []),
        secret("TMDB API read access token"),
      ];
  }
}

export function ProviderFields({
  kind,
  mode,
  onGuide,
  custom,
  setCustom,
}: {
  custom: boolean;
  setCustom: (value: boolean) => void;
  kind: ProviderKind;
  mode: Connection["mode"];
  onGuide: (enabled: boolean) => void;
}) {
  const preset = kind === "debrid" ? debridOrigin : kind === "metadata" ? tmdbOrigin : undefined;
  return (
    <div className="family-grid">
      <ProviderHelp kind={kind} />
      {kind === "debrid" && (
        <label className="wide">
          Downloads service
          <select
            value={custom ? "custom" : "real-debrid"}
            onChange={(e) => setCustom(e.target.value === "custom")}
          >
            <option value="real-debrid">Real-Debrid</option>
            <option value="custom">Custom downloads feed</option>
          </select>
        </label>
      )}
      {kind === "metadata" && (
        <label className="wide">
          <input type="checkbox" checked={custom} onChange={(e) => setCustom(e.target.checked)} />
          Use a custom TMDB API origin
        </label>
      )}
      {preset && !custom && <input type="hidden" name="url" value={preset} />}
      {fields(kind, mode, custom).map((f) => (
        <ProviderInput key={f.label + custom} field={f} />
      ))}
      {isPlaylist(kind) && (
        <ProviderInput
          field={{
            name: "guide",
            optional: true,
            label: kind === "xtream" ? "XMLTV guide override" : "XMLTV guide URL",
            example:
              kind === "xtream" ? "Use the built-in Xtream guide" : "https://tv.example/guide.xml",
          }}
          onGuide={onGuide}
        />
      )}
    </div>
  );
}

function ProviderInput({ field, onGuide }: { field: Field; onGuide?: (enabled: boolean) => void }) {
  const [show, toggle] = useState(false);
  const id = useId();
  return (
    <div className={"provider-input" + (field.half ? "" : " wide")}>
      <label htmlFor={id}>
        {field.label}
        {field.optional ? " (optional)" : ""}
      </label>
      <input
        id={id}
        name={field.name}
        required={!field.optional}
        type={field.visible ? (field.name === "url" ? "url" : "text") : show ? "text" : "password"}
        autoComplete={field.visible ? "off" : "new-password"}
        placeholder={field.example}
        spellCheck={false}
        autoCapitalize="none"
        maxLength={field.name === "mac" ? 17 : undefined}
        onChange={onGuide ? (e) => onGuide(!!e.target.value.trim()) : undefined}
      />
      {!field.visible && (
        <button
          type="button"
          aria-controls={id}
          aria-label={(show ? "Hide " : "Show ") + field.label}
          onClick={() => toggle(!show)}
        >
          {show ? <EyeOff /> : <Eye />}
        </button>
      )}
    </div>
  );
}

export function StoredCredentials({
  kind,
  endpoint,
}: {
  kind: ProviderKind;
  endpoint: NonNullable<Connection["endpoint"]>;
}) {
  const custom = kind !== "debrid" || new URL(endpoint.url).origin !== debridOrigin;
  const labels = fields(kind, "full", custom);
  return (
    <dl className="provider-values">
      {Object.entries(endpoint).map(([field, value]) => (
        <div key={field}>
          <dt>
            {labels.find((f) => f.name === field)?.label ??
              (field === "guide" ? "XMLTV guide URL" : field === "url" ? "Service URL" : field)}
          </dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}
