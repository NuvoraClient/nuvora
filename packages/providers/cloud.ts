import { z } from "zod";
import type { Source } from "../../core/media.ts";
import { type Provider, type ProviderJson, providerAddress } from "./transport.ts";

const id = z
  .union([z.int().nonnegative(), z.string().regex(/^[A-Za-z0-9_-]{1,256}$/)])
  .transform(String);
const name = z
  .string()
  .min(1)
  .max(2048)
  .regex(/^[^\p{Cc}]+$/u);
const size = z.coerce.number().int().nonnegative();
const record = z.record(z.string(), z.unknown());
const rows = z.array(record).max(10000);
const torRoutes = {
  torrent: ["torrents", "torrent_id"],
  usenet: ["usenet", "usenet_id"],
  webdl: ["webdl", "web_id"],
} as const;
const download = z.enum(["torrent", "usenet", "webdl"]);
const file = z.strictObject({ id, name, size, parent: id.optional(), type: download.optional() });
type File = z.infer<typeof file>;
export const cloudPrefix = "nuvora-cloud:";
export function readCloudAddress(address: string) {
  if (!address.startsWith(cloudPrefix) || address.length > 16384) throw Error("Invalid file");
  return file.parse(
    JSON.parse(Buffer.from(address.slice(cloudPrefix.length), "base64url").toString()),
  );
}

// Only the account's existing files can enter the index. Neither the temporary
// media URL nor the provider's raw unlock command is part of the stored identity.
export function cloud(service: Provider, request: ProviderJson, signal: AbortSignal) {
  const { kind } = service;
  async function call(path: string, form?: Record<string, string>, queryAuth = false) {
    signal.throwIfAborted();
    const provider = queryAuth ? { ...service, endpoint: { url: service.endpoint.url } } : service;
    const value = record.parse(
      await request(provider, path, {
        signal,
        ...(form
          ? {
              body: new URLSearchParams(form).toString(),
              headers: { "Content-Type": "application/x-www-form-urlencoded" },
            }
          : {}),
      }),
    );
    if (kind === "torbox" ? value.success !== true : value.status !== "success")
      throw Error("Cloud request declined");
    return kind === "premiumize" ? value : value.data;
  }

  async function test() {
    const path =
      kind === "alldebrid"
        ? "/v4/user"
        : kind === "premiumize"
          ? "/api/account/info"
          : "/v1/api/user/me";
    record.parse(await call(path));
  }
  async function allFiles(parent: string) {
    const { magnets } = record.parse(await call("/v4/magnet/files", { "id[]": parent }));
    const matches = rows.parse(magnets).filter((r) => id.parse(r.id) === parent);
    if (matches.length !== 1) throw Error("Cloud entry missing");
    const result: { item: File; link: string }[] = [];
    function flatten(entries: unknown, prefix: string, depth: number) {
      if (depth > 32) throw Error("Folder limit");
      for (const row of rows.parse(entries)) {
        const path = name.parse(prefix + name.parse(row.n));
        if (row.e) flatten(row.e, path + "/", depth + 1);
        else
          result.push({
            item: { id: parent, name: path, size: size.parse(row.s) },
            link: z.string().url().max(8192).parse(row.l),
          });
      }
    }
    flatten(matches[0]?.files, "", 0);
    return result;
  }

  async function torFiles(parent: string, type: z.infer<typeof download>) {
    const row = record.parse(
      await call(
        "/v1/api/" + torRoutes[type][0] + "/myitem?id=" + parent + "&files=true&bypass_cache=true",
      ),
    );
    if (id.parse(row.id) !== parent || !row.download_present || row.airlocked)
      throw Error("File not available");
    return rows
      .parse(row.files)
      .filter((f) => !f.infected && !f.zipped)
      .map((f) => file.parse({ id: f.id, name: f.name, size: f.size, parent, type }));
  }
  // The caller stages rows transactionally. Yield as each provider page arrives
  // so cancellation and consumer backpressure also stop further page requests.
  async function* list(): AsyncGenerator<Source> {
    let count = 0;
    function media(item: File): Source | undefined {
      signal.throwIfAborted();
      if (!/\.(mkv|mp4|mov|avi|m4v|ts|webm|m2ts|mpg|mpeg|wmv)$/i.test(item.name)) return;
      if (++count > 100000) throw Error("Too many files");
      const title = item.name.split("/").pop() ?? item.name;
      const episode = /(?<![\p{L}\p{N}])s(\d{1,4})[ ._-]*e(\d{1,5})(?!\d)/iu.exec(title);
      const series =
        episode &&
        title
          .slice(0, episode.index)
          .replace(/[ ._-]+$/, "")
          .trim();
      return {
        title: title.slice(0, 512).toWellFormed(),
        group: kind === "alldebrid" ? "AllDebrid" : kind === "premiumize" ? "Premiumize" : "TorBox",
        kind: episode ? "episode" : "vod",
        ...(episode && series
          ? { series: kind + "/" + series, season: Number(episode[1]), episode: Number(episode[2]) }
          : {}),
        providerId: "",
        url: cloudPrefix + Buffer.from(JSON.stringify(item)).toString("base64url"),
      };
    }
    if (kind === "premiumize") {
      const queue = new Set([""]);
      for (const folder of queue) {
        const result = record.parse(
          await call("/api/folder/list" + (folder ? "?id=" + folder : "")),
        );
        for (const row of rows.parse(result.content)) {
          if (row.type === "folder") {
            queue.add(id.parse(row.id));
            if (queue.size > 500) throw Error("Folder limit");
          } else if (row.type === "file") {
            const source = media(file.parse({ id: row.id, name: row.name, size: row.size }));
            if (source) yield source;
          }
        }
      }
    } else if (kind === "alldebrid") {
      const result = record.parse(await call("/v4.1/magnet/status", { status: "ready" }));
      for (const row of rows.parse(result.magnets)) {
        if (Number(row.statusCode) !== 4) continue;
        for (const { item } of await allFiles(id.parse(row.id))) {
          const source = media(item);
          if (source) yield source;
        }
      }
    } else {
      const seen = new Set<string>();
      for (let offset = 0; ; offset += 100) {
        if (offset >= 10000) throw Error("Download limit");
        const page = rows.parse(
          await call("/v1/api/downloads/mylist?offset=" + offset + "&limit=100&cached=true"),
        );
        for (const row of page) {
          if (!row.cached || row.airlocked) continue;
          const type = download.parse(row.download_type),
            parent = id.parse(row.id);
          const key = type + "/" + parent;
          if (seen.has(key)) throw Error("Repeated download page");
          seen.add(key);
          for (const item of await torFiles(parent, type)) {
            const source = media(item);
            if (source) yield source;
          }
        }
        if (page.length < 100) break;
      }
    }
  }
  async function resolve(address: string) {
    const item = readCloudAddress(address);
    let link: unknown;
    if (kind === "premiumize") {
      const row = record.parse(await call("/api/item/details?id=" + item.id));
      if (
        id.parse(row.id) !== item.id ||
        row.name !== item.name ||
        size.parse(row.size) !== item.size
      )
        throw Error("File changed");
      link = row.link;
    } else if (kind === "alldebrid") {
      const matches = (await allFiles(item.id)).filter(
        (f) => f.item.name === item.name && f.item.size === item.size,
      );
      if (matches.length !== 1 || !matches[0]) throw Error("File changed");
      link = record.parse(await call("/v4/link/unlock", { link: matches[0].link })).link;
    } else {
      if (
        !item.parent ||
        !item.type ||
        !(await torFiles(item.parent, item.type)).some(
          (f) => f.id === item.id && f.name === item.name && f.size === item.size,
        )
      )
        throw Error("File changed");
      const [route, parameter] = torRoutes[item.type];
      const params = new URLSearchParams({
        [parameter]: item.parent,
        file_id: item.id,
        redirect: "false",
        token: service.endpoint.key ?? "",
      });
      link = await call("/v1/api/" + route + "/requestdl?" + params, undefined, true);
    }
    if (typeof link !== "string" || !link.startsWith("https://")) throw Error("Invalid download");
    return providerAddress(link, service).url.href;
  }
  return { list, resolve, test };
}
