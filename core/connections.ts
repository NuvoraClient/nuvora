import { z } from "zod";
import { scheduleRule } from "./schedule.ts";
export const kinds = [
  "m3u",
  "xtream",
  "stalker",
  "jellyfin",
  "emby",
  "plex",
  "webdav",
  "smb",
  "addon",
  "debrid",
  "alldebrid",
  "premiumize",
  "torbox",
  "metadata",
  "tvdb",
  "fanart",
  "imdb",
  "omdb",
] as const;
const hashes = z.array(z.string().regex(/^[a-f0-9]{64}$/)).max(10000);
export const directLayout = z.strictObject({
  selected: z.partialRecord(z.enum(["live", "vod", "episode", "radio"]), hashes).optional(),
  order: z.partialRecord(z.enum(["live", "vod", "episode", "radio"]), hashes).optional(),
  hidden: hashes.optional(),
  hiddenGroups: hashes.optional(),
  channels: hashes.optional(),
});
export const routing = ["direct", "api", "full"] as const;
const url = z.string().max(8192).url();
export const endpoint = z.strictObject({
  url,
  guide: url.optional(),
  playlist: url.optional(),
  pin: z.string().min(1).max(128).optional(),
  device: z
    .string()
    .regex(/^[0-9a-f]{32}$/)
    .optional(),
  mac: z.string().trim().toUpperCase().max(17).optional(),
  username: z.string().max(512).optional(),
  password: z.string().max(2048).optional(),
  key: z.string().max(4096).optional(),
});
export const addonFilters = z
  .array(
    z
      .string()
      .min(1)
      .max(550)
      .regex(/^[^\p{Cc}]+$/u),
  )
  .max(520);
export const connection = z.strictObject({
  addonDisabled: addonFilters.optional(),
  label: z
    .string()
    .trim()
    .min(1)
    .max(64)
    .regex(/^[^\n\r:/]+$/),
  kind: z.enum(kinds),
  endpoint: endpoint.optional(),
  mode: z.enum(routing).default("full"),
  lan: z.boolean().default(false),
  expose: z.boolean().default(false),
  capacity: z.int().min(1).max(999).nullable().default(null),
  profiles: z.array(z.int().positive()).max(10000).default([]),
  allProfiles: z.boolean().default(false),
  parts: z.int().min(1).max(15).default(15),
  providerProgress: z.boolean().default(false),
  hours: z.int().min(0).max(24).default(24),
  guideHours: z.int().min(0).max(24).default(24),
  schedule: scheduleRule.nullish(),
  guideSchedule: scheduleRule.nullish(),
  revision: z.int().positive().optional(),
});
export type Connection = z.infer<typeof connection> & {
  id: number;
  revision: number;
  owner: number | null;
  refreshed: string | null;
  guided: string | null;
  lastError: string | null;
};

export type ProviderKind = Connection["kind"];
export const tmdbOrigin = "https://api.themoviedb.org";
export const debridOrigin = "https://api.real-debrid.com";
export const fixedOrigins = {
  alldebrid: "https://api.alldebrid.com",
  premiumize: "https://www.premiumize.me",
  torbox: "https://api.torbox.app",
  tvdb: "https://api4.thetvdb.com",
  fanart: "https://webservice.fanart.tv",
  omdb: "https://www.omdbapi.com",
};
export const metadataKinds = ["metadata", "tvdb", "imdb", "omdb", "fanart"] as const;
export type MetadataKind = (typeof metadataKinds)[number];
export function isMetadata(kind: string): kind is MetadataKind {
  return metadataKinds.some((k) => k === kind);
}
export function cloudFiles(kind: string): kind is "alldebrid" | "premiumize" | "torbox" {
  return kind === "alldebrid" || kind === "premiumize" || kind === "torbox";
}
export function presetOrigin(kind: string) {
  return Object.hasOwn(fixedOrigins, kind)
    ? fixedOrigins[kind as keyof typeof fixedOrigins]
    : undefined;
}
export function isPlaylist(kind: ProviderKind) {
  return kind === "m3u" || kind === "xtream" || kind === "stalker";
}
export function isIndexed(kind: ProviderKind) {
  return kind !== "addon" && !isMetadata(kind);
}
export function proxyOnly(kind: ProviderKind) {
  return kind === "smb" || kind === "webdav" || kind === "stalker" || isMetadata(kind);
}

export function endpointProblem(
  kind: ProviderKind,
  data: z.infer<typeof endpoint>,
  mode: Connection["mode"],
) {
  const { url, username, password, key, mac, guide } = data;
  if (data.playlist && kind !== "addon") return "Playlist links require an addon.";
  const address = URL.parse(url);
  if (kind === "smb") {
    if (
      !address ||
      !/^smb:\/\/[^/?#\\]+\//i.test(url) ||
      !address.hostname ||
      address.port === "0" ||
      address.username ||
      address.password ||
      address.search ||
      address.hash ||
      address.port ||
      /%2f|%5c|\\/i.test(url) ||
      key ||
      mac ||
      guide ||
      data.pin ||
      data.device ||
      mode !== "full" ||
      !username?.trim() ||
      !password
    )
      return "Enter smb://host/share, a username and password. Use Full proxy.";
    try {
      if (
        decodeURIComponent(url.slice(url.indexOf("/", 6) + 1))
          .replace(/\/$/, "")
          .split("/")
          .some((part) => !part || /[\\:*?"<>|\p{Cc}]|[. ]$/u.test(part))
      )
        return "Enter a share and optional folder without relative paths.";
    } catch {
      return "Invalid share path.";
    }
    return;
  }
  if (
    !address ||
    !/^https?:$/.test(address.protocol) ||
    address.port === "0" ||
    address.username ||
    address.password ||
    address.hash
  )
    return "Enter an HTTP or HTTPS address without embedded login details or a fragment.";
  for (const value of [guide, data.playlist]) {
    if (!value) continue;
    const feed = URL.parse(value);
    if (
      !feed ||
      !/^https?:$/.test(feed.protocol) ||
      feed.username ||
      feed.password ||
      feed.hash ||
      feed.port === "0"
    )
      return "Enter an HTTP or HTTPS feed URL without embedded login details or a fragment.";
  }
  if (guide && !isPlaylist(kind)) return "Only live TV providers support an XMLTV guide.";
  if (mac !== undefined && kind !== "stalker") return "Only Stalker Portal uses a MAC address.";
  if (key && /[^\x21-\x7e]/.test(key)) return "Enter the token without spaces or a Bearer prefix.";
  const originOnly = address.pathname === "/" && !address.search;
  if (data.pin !== undefined && kind !== "tvdb") return "Only TheTVDB supports a subscriber PIN.";
  if (password !== undefined && !["xtream", "webdav", "jellyfin", "emby"].includes(kind))
    return "This service does not use a password.";
  const fixed = presetOrigin(kind);
  if (fixed && (!originOnly || address.origin !== fixed || !key))
    return "Use the provider API address and enter your API key.";
  switch (kind) {
    case "stalker":
      if (
        !/^https?:\/\/[^/?#\\]+\/(?:[a-zA-Z0-9._~-]+\/)*(?:portal\.php|server\/load\.php)$/.test(
          url,
        ) ||
        /\/\.{1,2}\//.test(url)
      )
        return "Use the full portal URL ending in /portal.php or /server/load.php.";
      if (
        !mac ||
        !/^(?:[A-F0-9]{2}:){5}[A-F0-9]{2}$/.test(mac) ||
        mac === "00:00:00:00:00:00" ||
        Number.parseInt(mac.slice(0, 2), 16) & 1
      )
        return "Enter the registered MAC address as six pairs separated by colons.";
      if (username || password || key)
        return "Use only the portal URL and registered MAC address to sign in.";
      break;
    case "xtream":
      if (!originOnly) return "Enter the Xtream server address and port without a path or query.";
      if (!username?.trim() || !password) return "Enter the Xtream username and password.";
      break;
    case "jellyfin":
    case "emby":
    case "plex":
      if (!originOnly) return "Enter the media server address and port without a path or query.";
      if (kind === "plex") {
        if (!key) return "Enter the Plex access token.";
      } else if (!username?.trim() || (!key && !password))
        return "Enter a username and password or a media user ID and access token.";
      break;
    case "webdav":
      if (!!username?.trim() !== !!password || username?.includes(":"))
        return "Enter a WebDAV username and password, or leave both blank for guest access.";
      break;
    case "imdb":
      if (!originOnly || !key)
        return "Enter the HTTP or HTTPS origin and bearer token for your licensed IMDb gateway.";
      break;
    case "metadata":
      if (!originOnly || !key) return "Enter the TMDB API origin and API read access token.";
      break;
    case "addon":
      if (!address.pathname.endsWith("/manifest.json"))
        return "Enter the configured addon URL ending in /manifest.json.";
      if (mode === "direct" && key)
        return "Direct addons require a manifest without a separate bearer token.";
      break;
    case "debrid":
      if (address.hostname === "api.real-debrid.com" && !key)
        return "Enter your Real-Debrid API token.";
      break;
  }
}
