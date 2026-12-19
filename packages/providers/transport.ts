import { lookup } from "node:dns/promises";
import { request as http, type IncomingMessage } from "node:http";
import { request as https } from "node:https";
import ip from "ipaddr.js";
import { directAddress } from "./direct.ts";

export type Endpoint = {
  url: string;
  key?: string;
  username?: string;
  password?: string;
  guide?: string;
};
export type Provider = { kind: string; lan: boolean; endpoint: Endpoint };
export function permittedAddress(address: string, local: boolean) {
  const range = ip.process(address).range();
  return range === "unicast" || (local && (range === "private" || range === "uniqueLocal"));
}
export function providerAddress(value: string, provider: Provider) {
  const url = directAddress(value);
  if (!url || url.hash || url.port === "0") throw Error("Invalid endpoint");
  const local =
    provider.lan &&
    [provider.endpoint.url, provider.endpoint.guide].some(
      (raw) => raw && new URL(raw).origin === url.origin,
    );
  if (!local && url.protocol !== "https:") throw Error("HTTPS required");
  return { url, local };
}
export function authorization(url: URL, provider: Provider): Record<string, string> {
  const { key, username, password } = provider.endpoint;
  if (url.origin !== new URL(provider.endpoint.url).origin) return {};
  if (provider.kind === "webdav" && username)
    return {
      Authorization: "Basic " + Buffer.from(username + ":" + (password ?? "")).toString("base64"),
    };
  if (!key) return {};
  if (provider.kind === "plex") return { "X-Plex-Token": key };
  if (["jellyfin", "emby"].includes(provider.kind)) return { "X-Emby-Token": key };
  if (provider.kind === "m3u" || provider.kind === "xtream") return {};
  return { Authorization: "Bearer " + key };
}
export async function upstream(
  provider: Provider,
  value: string,
  range?: string,
  signal?: AbortSignal,
  method: "GET" | "PROPFIND" = "GET",
): Promise<IncomingMessage> {
  const { url, local } = providerAddress(value, provider);
  const host = url.hostname.replace(/^\[|\]$/g, "");
  const addresses = await lookup(host, { all: true });
  const first = addresses[0];
  if (!first || addresses.some((a) => !permittedAddress(a.address, local)))
    throw Error("Address unavailable");
  if (url.protocol === "http:" && addresses.some((a) => permittedAddress(a.address, false)))
    throw Error("Public HTTP is disabled");
  const headers = authorization(url, provider);
  if (range && /^bytes=\d{0,18}-\d{0,18}$/.test(range)) headers.Range = range;
  return new Promise((resolve, reject) => {
    const send = url.protocol === "https:" ? https : http;
    const req = send(
      url,
      {
        method,
        signal,
        agent: false,
        family: first.family,
        lookup: (_name, _opts, cb) => cb(null, first.address, first.family),
        headers: {
          ...headers,
          ...(method === "PROPFIND" ? { Depth: "1" } : {}),
          "Accept-Encoding": "identity",
          "User-Agent": "Nuvora/1",
        },
      },
      (res) => {
        if (!(method === "PROPFIND" ? [207] : [200, 206]).includes(res.statusCode ?? 0)) {
          res.destroy();
          reject(Error("Provider rejected request"));
          return;
        }
        resolve(res);
      },
    );
    req.setTimeout(20000, () => req.destroy(Error("Provider timed out")));
    req.on("error", reject);
    req.end();
  });
}
export async function bounded(source: AsyncIterable<Uint8Array>, limit = 4194304) {
  let size = 0;
  const parts: Uint8Array[] = [];
  for await (const part of source) {
    size += part.byteLength;
    if (size > limit) throw Error("Provider response too large");
    parts.push(part);
  }
  return Buffer.concat(parts);
}
