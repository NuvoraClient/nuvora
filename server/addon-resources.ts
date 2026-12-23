import { z } from "zod";
import type { Connection, endpoint } from "../core/connections.ts";
import { manifest, supports } from "../packages/addons/manifest.ts";
import { parsePlaylist } from "../packages/iptv/m3u.ts";
import {
  bounded,
  type ProviderJson,
  providerAddress,
  upstream,
} from "../packages/providers/transport.ts";
import { Failure } from "./failure.ts";
import { digest, type vault } from "./security.ts";

type Source = { endpoint: z.infer<typeof endpoint>; kind: string; lan: boolean };
type Service = Source & Pick<Connection, "id" | "revision" | "addonDisabled">;
type Box = ReturnType<typeof vault>;
const key = z
  .string()
  .min(1)
  .max(256)
  .refine((s) => !/[\\/%\p{Cc}]/u.test(s) && s !== "." && s !== "..");
const query = z.strictObject({
  resource: z.enum(["manifest", "catalog", "meta", "stream", "subtitles", "caption", "playlist"]),
  type: key.optional(),
  id: key.optional(),
  extra: z.record(key, z.string().max(512)).optional(),
  ticket: z.string().max(65536).optional(),
  revision: z.int().optional(),
});
const extra = z.object({
  name: key,
  isRequired: z.boolean().optional(),
  options: z.array(z.string().max(256)).max(500).optional(),
  optionsLimit: z.int().optional(),
});
const declaration = manifest.safeExtend({
  catalogs: z
    .array(
      z.object({
        id: key,
        type: key,
        name: z.string().max(256).optional(),
        extra: z.array(extra).max(32).optional(),
      }),
    )
    .max(500),
  behaviorHints: z
    .object({
      epgProvider: z.boolean().optional(),
      configurationRequired: z.boolean().optional(),
      configurable: z.boolean().optional(),
    })
    .optional(),
});
const denied = () => new Failure(404, "Addon resource unavailable");
const map = z.record(z.string(), z.unknown());
function objects(input: unknown, limit = 500) {
  if (!Array.isArray(input) || input.length > limit) return [];
  return input.flatMap((row) => {
    const parsed = map.safeParse(row);
    return parsed.success ? [parsed.data] : [];
  });
}
function safeText(v: unknown, source: Source) {
  if (typeof v !== "string") return;
  const secrets = [
    source.endpoint.key,
    source.endpoint.url,
    source.endpoint.playlist,
    ...new URL(source.endpoint.url).pathname
      .split("/")
      .filter((x) => x.length >= 12 && x !== "manifest.json"),
  ];
  if (
    secrets.some((s) => s && v.includes(s)) ||
    /https?:\/\/|magnet:|(?:api[_-]?key|token|password|authorization)\s*[:=]/i.test(v)
  )
    return;
  return v.replace(/[\p{Bidi_Control}]/gu, "").slice(0, 4096);
}
export async function inspectAddon(source: Source, request: ProviderJson) {
  const raw = await request(source, source.endpoint.url);
  const info = declaration.parse(raw);
  if (info.behaviorHints?.configurationRequired)
    throw new Failure(400, "Configure this addon with its publisher first");
  info.catalogs = info.catalogs.filter((c) => supports(info, "catalog", c.type, c.id));
  return JSON.parse(
    JSON.stringify(info, (_, v: unknown) => (typeof v === "string" ? safeText(v, source) : v)),
  ) as typeof info;
}

export const mediaHints = z.object({
  request: z.record(z.string(), z.string()),
  contentType: z.string().optional(),
});
export function mediaHeaders(input: unknown) {
  const out: z.infer<typeof mediaHints> = { request: {} };
  if (input === undefined) return out;
  const headers = z
    .strictObject({
      request: z.record(z.string(), z.string()).optional(),
      response: z.record(z.string(), z.string()).optional(),
    })
    .parse(input);
  for (const [name, value] of Object.entries(headers.request ?? {})) {
    const allowed = ["User-Agent", "Referer", "Origin", "Accept-Language"].find(
      (x) => x.toLowerCase() === name.toLowerCase(),
    );
    if (!allowed || !/^[\x20-\x7e]{1,2048}$/.test(value)) throw Error();
    out.request[allowed] = value;
  }
  for (const [name, value] of Object.entries(headers.response ?? {})) {
    if (name.toLowerCase() === "access-control-allow-origin") continue;
    if (
      name.toLowerCase() !== "content-type" ||
      !/^(video\/[\w.+-]+|application\/(vnd.apple.mpegurl|x-mpegurl|dash\+xml))$/i.test(value)
    )
      throw Error();
    out.contentType = value;
  }
  return out;
}
export function feature(type: string) {
  return type === "tv" ? "live" : type === "movie" ? "movie" : "series";
}
// Coalesce simultaneous Home, metadata and source requests for the same configuration.
// Assignment and profile restrictions are checked independently for every request.
const manifests = new Map<string, { expires: number; pending: ReturnType<typeof inspectAddon> }>();
function declarationFor(source: Service, request: ProviderJson) {
  const key = digest(JSON.stringify([source.id, source.revision, source.endpoint, source.lan]));
  const now = Date.now();
  const cached = manifests.get(key);
  if (cached && cached.expires > now) return cached.pending;
  for (const [id, value] of manifests) if (value.expires <= now) manifests.delete(id);
  const pending = inspectAddon(source, request).catch((error) => {
    if (manifests.get(key)?.pending === pending) manifests.delete(key);
    throw error;
  });
  if (manifests.size < 64) manifests.set(key, { pending, expires: now + 60000 });
  return pending;
}
export async function addonResource(
  source: Service,
  profile: number,
  input: unknown,
  request: ProviderJson,
  box: Box,
) {
  const parsed = query.safeParse(input);
  if (!parsed.success) throw denied();
  const { resource, type, id, extra = {}, ticket, revision } = parsed.data;
  const disabled = new Set(source.addonDisabled);
  if (revision !== undefined && revision !== source.revision) throw denied();
  const allowed = (k: string) => !disabled.has(k);
  const grant = (url: string, capability: string, headers?: ReturnType<typeof mediaHeaders>) => {
    providerAddress(url, source);
    return box.seal(
      JSON.stringify({
        profile,
        id: source.id,
        revision: source.revision,
        url,
        capability,
        policy:
          resource === "playlist"
            ? "playlist"
            : resource === "meta"
              ? "meta"
              : resource === "catalog"
                ? "catalog:" + type + ":" + id
                : undefined,
        headers,
        until: Date.now() + 1800000,
      }),
    );
  };
  const clean = (v: unknown) => safeText(v, source);
  function streamText(v: unknown) {
    if (typeof v !== "string") return;
    return (
      v
        .split(/[\r\n]+/)
        .filter((line) => !/\b[a-f0-9]{32,}\b/i.test(line))
        .map(clean)
        .filter(Boolean)
        .join("\n")
        .slice(0, 4096) || undefined
    );
  }
  function captions(input: unknown) {
    if (!allowed("subtitles")) return [];
    return objects(input).flatMap((row) => {
      if (typeof row.url !== "string" || !row.url.startsWith("https://") || row.url.length > 8192)
        return [];
      try {
        return [
          {
            id: clean(row.id),
            lang: clean(row.lang),
            label: clean(row.label),
            ticket: grant(row.url, "caption"),
          },
        ];
      } catch {
        return [];
      }
    });
  }
  function streams(input: unknown, kind: string) {
    if (!allowed(feature(kind))) return [];
    return objects(input, 1000)
      .map((row) => {
        const h = map.safeParse(row.behaviorHints).data ?? {};
        const base = {
          name: streamText(row.name),
          title: streamText(row.title),
          description: streamText(row.description),
        };
        try {
          if (typeof row.url !== "string" || row.url.length > 8192) throw Error();
          if (
            /\b(spammy ip|blocked ip|ip (address )?(blocked|banned))\b/i.test(
              Object.values(base).join(" "),
            )
          )
            return { unsupported: "Provider blocked this IP address" };
          return {
            ...base,
            selection: grant(row.url, feature(kind), mediaHeaders(h.proxyHeaders)),
            behaviorHints: {
              filename: clean(h.filename),
              videoSize: z.int().positive().safeParse(h.videoSize).data,
              videoHash: clean(h.videoHash),
              bingeGroup: clean(h.bingeGroup),
            },
            subtitles: captions(row.subtitles),
          };
        } catch {
          return {
            ...base,
            unsupported: row.infoHash
              ? "Torrent"
              : row.externalUrl
                ? "External link"
                : row.ytId
                  ? "YouTube"
                  : "Unsupported stream or headers",
          };
        }
      })
      .slice(0, 100);
  }
  if (resource === "caption") {
    if (!ticket || !allowed("subtitles")) throw denied();
    const captionRef = z.object({
      capability: z.literal("caption"),
      policy: z.string().optional(),
      profile: z.int(),
      id: z.int(),
      revision: z.int(),
      until: z.int(),
      url: z.string().url(),
    });
    let ref: z.infer<typeof captionRef>;
    try {
      ref = captionRef.parse(JSON.parse(box.open(ticket)));
    } catch {
      throw denied();
    }
    if (
      ref.capability !== "caption" ||
      (ref.policy && !allowed(ref.policy)) ||
      ref.profile !== profile ||
      ref.id !== source.id ||
      ref.revision !== source.revision ||
      ref.until < Date.now()
    )
      throw denied();
    const response = await upstream(
      source,
      ref.url,
      undefined,
      AbortSignal.timeout(10000),
      "GET",
      undefined,
      {},
    );
    return { bytes: (await bounded(response, 1048576)).toString("base64") };
  }
  if (resource === "playlist") {
    if (!source.endpoint.playlist || !allowed("live") || !allowed("playlist")) throw denied();
    const channels = [];
    const body = await upstream(
      source,
      source.endpoint.playlist,
      undefined,
      AbortSignal.timeout(20000),
    );
    for await (const row of parsePlaylist(body, { skipped: 0 }, false, true)) {
      if (row.kind !== "live") continue;
      if (channels.length >= 10000) throw Error();
      channels.push({
        id: "m3u:" + digest(JSON.stringify([row.providerId, row.title, row.group])),
        name: clean(row.title),
        group: clean(row.group),
        type: "tv",
        streams: streams([{ url: row.url }], "tv"),
      });
    }
    return { metas: channels };
  }
  const info = await declarationFor(source, request);
  if (resource === "manifest")
    return {
      ...info,
      playlist: !!source.endpoint.playlist,
      catalogs: info.catalogs.filter((c) => allowed("catalog:" + c.type + ":" + c.id)),
    };
  if (!type || !id || !supports(info, resource, type, id)) throw denied();
  if (resource === "catalog") {
    const cat = info.catalogs.find((c) => c.type === type && c.id === id);
    if (
      !cat ||
      !allowed("catalog:" + type + ":" + id) ||
      (type === "tv" && !allowed("live")) ||
      ("date" in extra && !allowed("guide")) ||
      ("search" in extra && !allowed("search"))
    )
      throw denied();
    const fields = cat.extra ?? [];
    if (
      fields.some((f) => {
        const value = extra[f.name];
        if (!value) return f.isRequired;
        if (!f.options?.length || f.options.includes(value)) return false;
        const values = value.split(",");
        return values.length > (f.optionsLimit ?? 1) || values.some((v) => !f.options?.includes(v));
      }) ||
      Object.keys(extra).some((k) => !fields.some((f) => f.name === k))
    )
      throw denied();
  } else if (
    !allowed(resource === "stream" ? feature(type) : resource) ||
    (type === "tv" && !allowed("live"))
  )
    throw denied();
  if (
    resource !== "catalog" &&
    Object.keys(extra).some(
      (k) => resource !== "subtitles" || !["filename", "videoHash", "videoSize"].includes(k),
    )
  )
    throw denied();
  const args = Object.entries(extra)
    .map(([k, v]) => encodeURIComponent(k) + "=" + encodeURIComponent(v))
    .join("&");
  const path =
    resource +
    "/" +
    encodeURIComponent(type) +
    "/" +
    encodeURIComponent(id) +
    (args ? "/" + args : "") +
    ".json";
  // TV aggregators may spend more than 12 seconds collecting live links.
  // Leave headroom for the Android connection deadline and manifest lookup.
  const options =
    resource === "stream" && type === "tv" ? { signal: AbortSignal.timeout(20000) } : undefined;
  const data = map.parse(await request(source, path, options));
  if (resource === "subtitles") return { subtitles: captions(data.subtitles) };
  if (resource === "stream") return { streams: streams(data.streams, type) };
  function item(row: Record<string, unknown>, video = false): Record<string, unknown> {
    const fields: Record<string, unknown> = {};
    for (const k of [
      "id",
      "type",
      "name",
      "title",
      "description",
      "releaseInfo",
      "runtime",
      "imdbRating",
      "released",
      "startTime",
      "endTime",
      "posterShape",
    ])
      fields[k] = clean(row[k]);
    for (const k of ["season", "episode", "number", "year"])
      if (typeof row[k] === "number") fields[k] = row[k];
    for (const k of ["genres", "cast", "director"])
      if (Array.isArray(row[k])) fields[k] = row[k].slice(0, 100).map(clean).filter(Boolean);
    for (const k of ["poster", "background", "thumbnail", "logo"]) {
      const v = row[k];
      if (
        typeof v === "string" &&
        /^https:\/\/(images\.metahub\.space|episodes\.metahub\.space|image\.tmdb\.org|artworks\.thetvdb\.com|assets\.fanart\.tv|m\.media-amazon\.com)\//.test(
          v,
        ) &&
        !v.includes("?") &&
        clean(v.slice(8))
      )
        fields[k] = v;
    }
    const h = map.safeParse(row.behaviorHints).data ?? {};
    fields.behaviorHints = {
      isLive: h.isLive === true,
      hasScheduledVideos: h.hasScheduledVideos === true,
      defaultVideoId: clean(h.defaultVideoId),
    };
    if (!video && (allowed("guide") || type !== "tv"))
      fields.videos = objects(row.videos, 5000).map((v) => item(v, true));
    if (Array.isArray(row.streams)) fields.streams = streams(row.streams, type ?? "");
    return fields;
  }
  if (resource === "meta") return { meta: item(map.parse(data.meta)) };
  const field = extra.date ? "metasDetailed" : "metas";
  if (!Array.isArray(data[field])) throw Error();
  return {
    [field]: objects(data[field], 10000)
      .filter((v) => v.type === type)
      .map((v) => item(v)),
  };
}
