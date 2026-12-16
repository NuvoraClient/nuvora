import type { Source } from "../../core/media.ts";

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

function metadata(line: string) {
  let quoted = false;
  for (let i = 8; i < line.length; i++) {
    if (line[i] === '"') quoted = !quoted;
    if (!quoted && line[i] === ",") {
      const attributes = new Map<string, string>();
      for (const match of line.slice(8, i).matchAll(/([\w-]+)="([^"]*)"/g)) {
        if (match[1]) attributes.set(match[1].toLowerCase(), match[2] ?? "");
      }
      const title = line.slice(i + 1).trim() || attributes.get("tvg-name") || "";
      return { title, attributes, duration: Number.parseFloat(line.slice(8)) };
    }
  }
}

export async function* parsePlaylist(
  chunks: AsyncIterable<Uint8Array>,
  stats = { skipped: 0 },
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
    if (line.startsWith("#EXTGRP:")) group = line.slice(8).trim();
    if (line.startsWith("#")) continue;
    const info = pending;
    pending = undefined;
    const category = info?.attributes.get("group-title") || group;
    group = "";
    const url = URL.parse(line);
    if (
      invalid ||
      !url ||
      !/^https?:$/.test(url.protocol) ||
      url.username ||
      url.password ||
      url.href.length > 8192
    ) {
      stats.skipped++;
      invalid = false;
      continue;
    }
    const kind =
      info?.attributes.get("radio") === "true"
        ? "radio"
        : /\/series\//i.test(url.pathname)
          ? "episode"
          : (info?.duration ?? 0) > 0 || /\/movie\/|\.(mp4|mkv|webm|mov|avi)$/i.test(url.pathname)
            ? "vod"
            : "live";
    yield {
      title: (info?.title || url.hostname).slice(0, 512),
      group: category.slice(0, 256),
      kind,
      providerId: info?.attributes.get("tvg-id")?.slice(0, 256) ?? "",
      url: url.href,
    };
  }
  if (pending || invalid) stats.skipped++;
}
