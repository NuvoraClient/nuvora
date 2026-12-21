import { createGunzip } from "node:zlib";
import { DOMParser } from "@xmldom/xmldom";
import { z } from "zod";
import { bounded, type Provider, upstream } from "./transport.ts";
import { XtreamUnavailable, xtreamAccount } from "./xtream.ts";

export function feedUrl(provider: Provider, guide = false) {
  const { url, username, password } = provider.endpoint;
  if (guide && provider.endpoint.guide) return provider.endpoint.guide;
  if (provider.kind !== "xtream") return guide ? undefined : url;
  if (!username || !password) throw Error("Credentials required");
  const target = new URL(guide ? "/xmltv.php" : "/get.php", url);
  target.search = new URLSearchParams({
    username,
    password,
    ...(guide ? {} : { type: "m3u_plus", output: "ts" }),
  }).toString();
  return target.href;
}
export async function* feed(provider: Provider, url: string, signal?: AbortSignal) {
  const response = await upstream(provider, url, undefined, signal);
  const source =
    response.headers["content-encoding"] === "gzip" || new URL(url).pathname.endsWith(".gz")
      ? response.pipe(createGunzip())
      : response;
  let size = 0;
  try {
    for await (const part of source) {
      size += part.length;
      if (size > 512 * 1024 * 1024) throw Error("Feed too large");
      yield part as Buffer;
    }
  } finally {
    response.destroy();
  }
}
function downloads({ endpoint }: Provider) {
  const address = new URL(endpoint.url);
  if (address.hostname === "api.real-debrid.com" && address.pathname === "/")
    address.pathname = "/rest/1.0/downloads";
  return address;
}

function libraryPage(
  { endpoint, kind }: Provider,
  start: number,
  limit: number,
  types = "Movie,Episode",
) {
  const user = encodeURIComponent(endpoint.username ?? "");
  const page = new URL(kind === "emby" ? "/emby/Users/" + user + "/Items" : "/Items", endpoint.url);
  page.search = new URLSearchParams({
    UserId: endpoint.username ?? "",
    Recursive: "true",
    IncludeItemTypes: types,
    Fields: "ProviderIds",
    StartIndex: String(start),
    Limit: String(limit),
  }).toString();
  return page;
}

// Probe the same resource and authentication used for browsing. A successful
// response from a provider's public landing page says nothing about API access.
export async function testFeed(provider: Provider, signal: AbortSignal) {
  const { kind, endpoint } = provider;
  let target = endpoint.url;
  switch (kind) {
    case "jellyfin":
    case "emby":
      target = libraryPage(provider, 0, 1).href;
      break;
    case "plex":
      target = new URL("/library/sections", target).href;
      break;
    case "metadata":
      target = new URL("/3/configuration", target).href;
      break;
    case "debrid":
      target = downloads(provider).href;
      break;
    case "xtream":
      try {
        await xtreamAccount(provider, signal);
        return;
      } catch (error) {
        if (!(error instanceof XtreamUnavailable)) throw error;
      }
      // Legacy servers can offer only an M3U export. Never accept a login page as a playlist.
      {
        let prefix = Buffer.alloc(0);
        for await (const chunk of feed(provider, feedUrl(provider) as string, signal)) {
          prefix = Buffer.concat([prefix, chunk.subarray(0, 512 - prefix.length)]);
          if (/^#EXT(?:M3U|INF:)/.test(prefix.toString("utf8").trimStart())) return;
          if (prefix.length >= 512) break;
        }
      }
      throw new Error("Invalid Xtream playlist");
  }
  const res = await upstream(
    provider,
    target,
    undefined,
    signal,
    kind === "webdav" ? "PROPFIND" : "GET",
  );
  res.destroy();
}

function entry(
  title: string,
  url: string,
  group: string,
  seconds: number,
  series?: string | null,
  season?: number,
  episode?: number,
  providerId?: string | null,
) {
  const tags =
    series &&
    /^[a-zA-Z0-9._-]{1,128}$/.test(series) &&
    Number.isInteger(season) &&
    Number.isInteger(episode)
      ? ` series-id="${series}" season="${season}" episode="${episode}"`
      : "";
  const clean = (v: string) => v.replace(/[\r\n"]/g, " ").slice(0, 250);
  return Buffer.from(
    "#EXTINF:" +
      Math.max(1, Math.floor(seconds)) +
      tags +
      (providerId &&
      /^(?:\d+|tvdb:[1-9]\d{0,8}|(?:tt\d{7,10}|tmdb:[1-9]\d{0,8})(?::\d{1,4}:\d{1,5})?)$/.test(
        providerId,
      )
        ? ' tvg-id="' + providerId + '"'
        : "") +
      ' group-title="' +
      clean(group) +
      '",' +
      clean(title) +
      "\n" +
      url +
      "\n",
  );
}
const item = z.object({
  Id: z.string().regex(/^[a-zA-Z0-9_-]+$/),
  Name: z.string(),
  RunTimeTicks: z.number().optional(),
  SeriesName: z.string().optional(),
  SeriesId: z.string().optional(),
  IndexNumber: z.number().optional(),
  ParentIndexNumber: z.number().optional(),
  ProviderIds: z.record(z.string(), z.unknown()).nullish(),
});

type LibraryItem = z.infer<typeof item>;

function catalogId({ ProviderIds: ids }: LibraryItem) {
  if (typeof ids?.Imdb === "string" && /^tt\d{7,10}$/.test(ids.Imdb)) return ids.Imdb;
  if (typeof ids?.Tmdb === "string" && /^[1-9]\d{0,8}$/.test(ids.Tmdb)) return "tmdb:" + ids.Tmdb;
}

async function* libraryItems(provider: Provider, types: string) {
  for (let start = 0; start < 1000000; start += 100) {
    const page = libraryPage(provider, start, 100, types);
    const data = z
      .object({ Items: z.array(item).max(100), TotalRecordCount: z.number().optional() })
      .parse(JSON.parse((await bounded(await upstream(provider, page.href))).toString()));
    yield* data.Items;
    if (data.Items.length < 100 || start + 100 >= (data.TotalRecordCount ?? Infinity)) return;
  }
}

// Fetch one paged series index, only if an episode needs it. Episode-level
// IMDb and TMDB IDs cannot stand in for their parent's ID.
async function seriesIds(provider: Provider) {
  const ids = new Map<string, string>();
  try {
    for await (const show of libraryItems(provider, "Series")) {
      const id = catalogId(show);
      if (id) ids.set(show.Id, id);
    }
  } catch {
    // Missing access to optional show metadata must not drop playable files.
  }
  return ids;
}

export async function* libraryFeed(provider: Provider) {
  const { url } = provider.endpoint;
  if (provider.kind === "m3u" || provider.kind === "xtream") {
    yield* feed(provider, feedUrl(provider) as string);
    return;
  }
  if (provider.kind === "webdav") {
    const root = new URL(url);
    const dirs = [root],
      seen = new Set<string>();
    for (const dir of dirs) {
      if (seen.has(dir.href)) continue;
      if (seen.size >= 500) throw Error("Too many folders");
      seen.add(dir.href);
      const data = (
        await bounded(await upstream(provider, dir.href, undefined, undefined, "PROPFIND"))
      ).toString();
      if (/<!DOCTYPE|<!ENTITY/i.test(data)) throw Error("Invalid WebDAV");
      const doc = new DOMParser().parseFromString(data, "application/xml");
      for (const row of Array.from(doc.getElementsByTagNameNS("DAV:", "response"))) {
        const href = row.getElementsByTagNameNS("DAV:", "href").item(0)?.textContent;
        if (!href) continue;
        const target = new URL(href, dir);
        if (
          target.origin !== root.origin ||
          !target.pathname.startsWith(root.pathname.replace(/\/?$/, "/")) ||
          /%2f|%5c/i.test(target.pathname)
        )
          continue;
        if (row.getElementsByTagNameNS("DAV:", "collection").length) dirs.push(target);
        else if (/\.(mp4|mkv|mov|ts|m4v|webm|avi|m3u8|mpd)$/i.test(target.pathname)) {
          yield entry(
            decodeURIComponent(target.pathname.split("/").pop() ?? "Video"),
            target.href,
            "WebDAV",
            1,
          );
        }
      }
    }
    return;
  }
  if (provider.kind === "debrid") {
    // Accept a provider's authorized downloads feed, never arbitrary client links.
    const list = z.array(z.object({ filename: z.string(), download: z.string().url() })).max(10000);
    const address = downloads(provider);
    const rows = list.parse(
      JSON.parse((await bounded(await upstream(provider, address.href))).toString()),
    );
    for (const row of rows) yield entry(row.filename, new URL(row.download).href, "Debrid", 1);
    return;
  }
  if (provider.kind === "plex") {
    const address = new URL("/library/sections", url);
    const parse = async (target: URL) => {
      const data = (await bounded(await upstream(provider, target.href), 16777216)).toString();
      if (/<!DOCTYPE|<!ENTITY/i.test(data)) throw Error("Invalid XML");
      return new DOMParser().parseFromString(data, "application/xml");
    };
    const libraries = await parse(address);
    for (const dir of Array.from(libraries.getElementsByTagName("Directory"))) {
      const key = dir.getAttribute("key") ?? "";
      if (!/^\d+$/.test(key)) continue;
      const rows = await parse(
        new URL(
          "/library/sections/" + key + "/all?type=" + (dir.getAttribute("type") === "show" ? 4 : 1),
          url,
        ),
      );
      for (const video of Array.from(rows.getElementsByTagName("Video"))) {
        const path = video.getElementsByTagName("Part").item(0)?.getAttribute("key");
        if (!path?.startsWith("/library/parts/")) continue;
        const target = new URL(path, url);
        if (target.origin !== address.origin) continue;
        yield entry(
          video.getAttribute("title") ?? "Video",
          target.href,
          dir.getAttribute("title") ?? "Plex",
          Number(video.getAttribute("duration") ?? 1000) / 1000,
          video.getAttribute("grandparentRatingKey"),
          Number(video.getAttribute("parentIndex")),
          Number(video.getAttribute("index")),
          video.getAttribute("ratingKey"),
        );
      }
    }
    return;
  }
  if (provider.kind !== "jellyfin" && provider.kind !== "emby") throw Error("No library feed");
  const emby = provider.kind === "emby";
  const prefix = emby ? "/emby" : "";
  let shows: Map<string, string> | undefined;
  for await (const row of libraryItems(provider, "Movie,Episode")) {
    let id: string | undefined;
    if (!row.SeriesId && !row.SeriesName) id = catalogId(row);
    else if (
      typeof row.ProviderIds?.Tvdb === "string" &&
      /^[1-9]\d{0,8}$/.test(row.ProviderIds.Tvdb)
    )
      id = "tvdb:" + row.ProviderIds.Tvdb;
    else if (row.SeriesId && row.ParentIndexNumber && row.IndexNumber) {
      shows ??= await seriesIds(provider);
      const parent = shows.get(row.SeriesId);
      if (parent) id = parent + ":" + row.ParentIndexNumber + ":" + row.IndexNumber;
    }
    const title = row.SeriesName
      ? row.SeriesName +
        " S" +
        String(row.ParentIndexNumber ?? 1).padStart(2, "0") +
        "E" +
        String(row.IndexNumber ?? 1).padStart(2, "0") +
        " " +
        row.Name
      : row.Name;
    yield entry(
      title,
      new URL(prefix + "/Videos/" + row.Id + "/stream?Static=true", url).href,
      row.SeriesName ?? "Movies",
      (row.RunTimeTicks ?? 1e7) / 1e7,
      row.SeriesId,
      row.ParentIndexNumber,
      row.IndexNumber,
      id,
    );
  }
}
