import type { Source } from "../../core/media.ts";

import { classify } from "../metadata/classify.ts";
import { directAddress } from "../providers/direct.ts";

// Internal references are accepted only from the dedicated portal upload route.
// They never contain a network location, provider command or device identifier.
export const portalReference = /^nuvora-portal:([a-f0-9]{32}):([0-9]{1,18})$/;

export class PlaylistError extends Error {}

// Bound incomplete lines, including a hostile stream with no newlines.
async function* lines(chunks: AsyncIterable<Uint8Array>) {
  const decoder = new TextDecoder();
  let tail = "";
  for await (const chunk of chunks) {
    for (let i = 0; i < chunk.length; i += 65536) {
      const parts = (tail + decoder.decode(chunk.subarray(i, i + 65536), { stream: true })).split(
        "\n",
      );
      tail = parts.pop() ?? "";
      for (const line of parts) {
        if (line.length > 16384) throw new PlaylistError("Playlist line exceeds 16 KiB");
        yield line.trim();
      }
      if (tail.length > 16384) throw new PlaylistError("Playlist line exceeds 16 KiB");
    }
  }
  if (tail) yield (tail + decoder.decode()).trim();
}

const zones = new Set(["UTC", ...Intl.supportedValuesOf("timeZone")]);

function archive(url: URL, tags?: Map<string, string>) {
  if (
    tags?.get("catchup") !== "xc" ||
    url.protocol !== "https:" ||
    url.search ||
    url.hash ||
    !/^\/live\/[^/]+\/[^/]+\/\d+\.(ts|m3u8)$/.test(url.pathname)
  )
    return {};
  const days = tags.get("catchup-days") ?? "";
  const zone = tags.get("nuvora-zone") ?? "UTC";
  if (!/^[0-9]{1,3}$/.test(days) || +days < 1 || +days > 365 || !zones.has(zone)) return {};
  return { archiveDays: +days, archiveZone: zone };
}

function sequence(url: URL, tags?: Map<string, string>) {
  const id = tags?.get("series-id") ?? "";
  const season = tags?.get("season") ?? "";
  const episode = tags?.get("episode") ?? "";
  if (
    !/^[a-zA-Z0-9._-]{1,128}$/.test(id) ||
    !/^[0-9]{1,4}$/.test(season) ||
    !/^[0-9]{1,5}$/.test(episode)
  )
    return {};
  return { series: `${url.origin}/${id}`, season: +season, episode: +episode };
}

function metadata(line: string) {
  let quoted = false;
  for (let i = 8; i < line.length; i++) {
    if (line[i] === '"') quoted = !quoted;
    if (!quoted && line[i] === ",") {
      const attributes = new Map<string, string>();
      for (const match of line.slice(8, i).matchAll(/(?:^|\s)([\w-]+)="([^"]*)"/g)) {
        if (match[1]) attributes.set(match[1].toLowerCase(), match[2] ?? "");
      }
      const title = line.slice(i + 1).trim() || attributes.get("tvg-name") || "";
      const seconds = line.slice(8, i).trim().split(/\s+/, 1)[0] ?? "";
      const duration = /^\d+(?:\.\d+)?$/.test(seconds) ? Number(seconds) : 0;
      return { title, attributes, duration };
    }
  }
}

export async function* parsePlaylist(
  chunks: AsyncIterable<Uint8Array>,
  stats = { skipped: 0 },
  portal = false,
  managed = false,
): AsyncGenerator<Source> {
  let pending: ReturnType<typeof metadata>;
  let group = "";
  let invalid = false;
  for await (const line of lines(chunks)) {
    if (!line) continue;
    if (line.startsWith("#EXT-X-"))
      throw new PlaylistError("Select a channel list instead of an HLS manifest");
    if (line.startsWith("#EXTINF:")) {
      if (pending || invalid) stats.skipped++;
      pending = metadata(line);
      invalid = !pending;
      group = "";
      continue;
    }
    const hint = /^#KODIPROP:(?:inputstream\.adaptive\.)?(manifest_type|mimetype)=(.*)$/i.exec(
      line,
    );
    if (hint?.[1] && hint[2]) pending?.attributes.set(hint[1].toLowerCase(), hint[2].trim());
    if (line.startsWith("#EXTGRP:")) group = line.slice(8).trim();
    if (line.startsWith("#")) continue;
    const info = pending;
    pending = undefined;
    const category = info?.attributes.get("group-title") || group;
    group = "";
    const link = info?.attributes.get("tvg-logo");
    const logo = link ? directAddress(link) : undefined;
    const artwork =
      (logo?.protocol === "https:" || (managed && logo?.protocol === "http:")) &&
      !logo.hash &&
      logo.port !== "0"
        ? { logo: logo.href }
        : {};
    const key = info?.attributes.get("nuvora-category");
    const position = info?.attributes.get("nuvora-order");
    const identity = {
      ...(key && /^[0-9]{1,18}$/.test(key) ? { categoryId: key } : {}),
      ...(position && /^[0-9]{1,4}$/.test(position) ? { groupOrder: Number(position) } : {}),
    };
    if (
      !portal &&
      /^nuvora-show:[0-9]{1,18}$/.test(line) &&
      info?.title &&
      !invalid &&
      !category.includes("\0")
    ) {
      yield {
        url: line,
        showRef: line.slice(12),
        title: info.title.slice(0, 512).toWellFormed(),
        group: category.slice(0, 256).toWellFormed(),
        providerId: "",
        kind: "episode",
        ...identity,
        ...artwork,
      };
      continue;
    }
    if (portal) {
      const providerId = info?.attributes.get("tvg-id");
      if (
        !portalReference.test(line) ||
        invalid ||
        !info?.title ||
        !category ||
        !providerId ||
        [info.title, category, providerId].some((value) => value?.includes("\0"))
      )
        throw new PlaylistError("Invalid portal channel");
      yield {
        title: info.title.slice(0, 512).toWellFormed(),
        ...identity,
        group: category.slice(0, 256).toWellFormed(),
        kind: "live",
        providerId: providerId.slice(0, 256).toWellFormed(),
        ...artwork,
        url: line,
      };
      continue;
    }
    const url = directAddress(line);
    if (
      invalid ||
      !url ||
      category.includes("\0") ||
      info?.title.includes("\0") ||
      info?.attributes.get("tvg-name")?.includes("\0") ||
      info?.attributes.get("tvg-id")?.includes("\0")
    ) {
      stats.skipped++;
      invalid = false;
      continue;
    }
    const dash =
      /^(mpd|dash)$/i.test(info?.attributes.get("manifest_type") ?? "") ||
      info?.attributes.get("mimetype")?.toLowerCase() === "application/dash+xml";
    const formats: NonNullable<Source["formats"]> = { dash };
    for (const type of ["mpd", "m3u8", "ts"] as const) {
      const link = info?.attributes.get(`nuvora-${type}`);
      if (link === undefined) continue;
      const alternate = directAddress(link);
      if (alternate?.protocol !== "https:" || alternate.origin !== url.origin) {
        invalid = true;
        break;
      }
      formats[type] = alternate.href;
    }
    if (invalid) {
      stats.skipped++;
      invalid = false;
      continue;
    }
    const connections = info?.attributes.get("nuvora-connections") ?? "";
    const classified = classify(
      url.pathname,
      info?.attributes.get("radio") === "true",
      info?.duration,
    );
    const order =
      classified === "episode" || classified === "vod" ? sequence(url, info?.attributes) : {};
    const kind = "series" in order ? "episode" : classified;
    const duration = Math.floor(info?.duration ?? 0);
    yield {
      ...((kind === "vod" || kind === "episode") && duration > 0 && duration <= 31536000
        ? { duration }
        : {}),
      title: (info?.title || url.hostname).slice(0, 512).toWellFormed(),
      ...identity,
      group: category.slice(0, 256).toWellFormed(),
      kind,
      providerId: (
        info?.attributes.get("tvg-id")?.trim() ||
        (kind === "live" && info?.attributes.get("tvg-name")?.trim()) ||
        ""
      )
        .slice(0, 256)
        .toWellFormed(),
      ...artwork,
      ...(kind === "live" ? { ...archive(url, info?.attributes) } : {}),
      ...(/^[1-9]\d{0,5}$/.test(connections) ? { connections: Number(connections) } : {}),
      ...(kind === "live" &&
      url.protocol === "https:" &&
      !dash &&
      url.pathname.endsWith(".m3u8") &&
      info?.attributes.get("nuvora-record") === "true"
        ? { recordable: true }
        : {}),
      ...order,
      ...(dash || formats.mpd || formats.m3u8 || formats.ts ? { formats } : {}),
      url: url.href,
    };
  }
  if (pending || invalid) stats.skipped++;
  if (portal && stats.skipped) throw new PlaylistError("Incomplete portal import");
}
