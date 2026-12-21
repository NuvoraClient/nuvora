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
  presetOrigin,
  tmdbOrigin,
} from "../../core/connections.ts";
import { PlexSignIn } from "./plex-sign-in.tsx";

export const providers = {
  m3u: "M3U playlist",
  xtream: "Xtream Codes",
  stalker: "Stalker Portal (MAG)",
  jellyfin: "Jellyfin",
  emby: "Emby",
  plex: "Plex",
  webdav: "WebDAV",
  smb: "SMB share",
  addon: "Streaming addon",
  debrid: "Real-Debrid or custom feed",
  alldebrid: "AllDebrid",
  premiumize: "Premiumize",
  torbox: "TorBox",
  tvdb: "TheTVDB",
  imdb: "IMDb gateway",
  omdb: "OMDb",
  fanart: "Fanart.tv",
  metadata: "TMDB",
} satisfies Record<ProviderKind, string>;
export const providerGroups = {
  "Live TV": ["m3u", "xtream", "stalker"],
  "Media servers and folders": ["jellyfin", "emby", "plex", "webdav", "smb"],
  Streaming: ["addon"],
  "Debrid downloads": ["debrid", "alldebrid", "premiumize", "torbox"],
  "Movie and series details": ["metadata", "tvdb", "imdb", "omdb", "fanart"],
} satisfies Record<string, ProviderKind[]>;

const icons = {
  m3u: ListVideo,
  xtream: Tv,
  stalker: RadioTower,
  jellyfin: Server,
  emby: Server,
  plex: Server,
  webdav: FolderOpen,
  smb: FolderOpen,
  addon: Plug,
  debrid: CloudDownload,
  premiumize: CloudDownload,
  torbox: CloudDownload,
  alldebrid: CloudDownload,
  tvdb: Clapperboard,
  imdb: Clapperboard,
  fanart: Clapperboard,
  omdb: Clapperboard,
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
    "Sign in with the Jellyfin user whose library you want to share. Nuvora saves the access token and discards the password.",
  emby: "Sign in with an Emby server user. Leave /emby off the URL. Nuvora saves the access token and discards the password.",
  plex: "Approve Nuvora in Plex, then choose a server address that Nuvora Server can reach.",
  alldebrid: "Index videos from ready downloads in your AllDebrid cloud.",
  premiumize: "Index videos from your Premiumize cloud, including subfolders.",
  torbox: "Index available videos from your TorBox torrent, Usenet and web downloads.",
  tvdb: "Look up movies and series by IMDb ID. Enter a subscriber PIN only if your v4 key requires one.",
  imdb: "Connect your licensed IMDb GraphQL gateway for title, year and rating. Enter its HTTP or HTTPS address without /graphql.",
  omdb: "Use your OMDb key to add plot summaries, release years, posters and IMDb ratings.",
  fanart: "Use a Fanart.tv project key for posters, backgrounds and logos.",
  smb: "Use a read-only login for a signed SMB 2 or 3 share on the server’s LAN. You can include a subfolder.",
  webdav: "Choose the directory to scan. For guest access, leave both sign-in fields empty.",
  addon:
    "Paste the full configured URL ending in /manifest.json. Choose which profiles can use this addon.",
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
function fields(
  kind: ProviderKind,
  mode: Connection["mode"],
  custom: boolean,
  manual = true,
): Field[] {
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
    case "alldebrid":
    case "premiumize":
    case "torbox":
    case "omdb":
      return [secret(providers[kind] + " API key")];
    case "tvdb":
      return [
        secret("TheTVDB v4 API key"),
        { name: "pin", label: "Subscriber PIN", optional: true },
      ];
    case "imdb":
      return [
        address("IMDb gateway URL", "https://imdb.example", true),
        secret("Gateway bearer token"),
      ];
    case "fanart":
      return [secret("Fanart.tv project API key")];
    case "jellyfin":
    case "emby":
      return [
        address(providers[kind] + " server URL", "https://" + kind + ".example:8920", true),
        ...(manual
          ? [
              {
                name: "username" as const,
                label: providers[kind] + " media user ID",
                visible: true,
                half: true,
              },
              { ...secret(providers[kind] + " access token"), half: true },
            ]
          : credentials()),
      ];
    case "plex":
      if (!manual) return [];
      return [address("Plex server URL", "https://plex.example:32400", true), secret("Plex token")];
    case "smb":
      return [address("SMB share URL", "smb://nas/Movies"), ...credentials()];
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
  const [manual, setManual] = useState(false);
  const preset =
    kind === "debrid" ? debridOrigin : kind === "metadata" ? tmdbOrigin : presetOrigin(kind);
  return (
    <div className="family-grid">
      {manual ? (
        <p className="provider-help">
          <ProviderIcon kind={kind} />
          {kind === "plex"
            ? "Enter your server address and X-Plex-Token."
            : "Use the media user ID and the existing access token for this server."}
        </p>
      ) : (
        <ProviderHelp kind={kind} />
      )}
      {["jellyfin", "emby", "plex"].includes(kind) && (
        <label className="wide">
          <input type="checkbox" checked={manual} onChange={(e) => setManual(e.target.checked)} />
          Advanced · use an existing token
        </label>
      )}
      {kind === "plex" && !manual && <PlexSignIn />}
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
      {fields(kind, mode, custom, manual).map((f) => (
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
  const [http, setHttp] = useState(false);
  const id = useId();
  return (
    <div className={"provider-input" + (field.half ? "" : " wide")}>
      <label htmlFor={id}>
        {field.label}
        {field.optional ? " (optional)" : ""}
      </label>
      {http && (
        <small role="alert">
          Unencrypted HTTP. Anyone on the network could read or change credentials and media. Use
          HTTPS when possible.
        </small>
      )}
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
        onChange={(e) => {
          if (field.name !== "url" && field.name !== "guide") return;
          const value = e.target.value.trim();
          setHttp(URL.parse(value)?.protocol === "http:");
          onGuide?.(!!value);
        }}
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
      {Object.entries(endpoint)
        .filter(([field]) => field !== "device")
        .map(([field, value]) => (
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
