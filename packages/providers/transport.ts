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
  playlist?: string;
  mac?: string;
  pin?: string;
  device?: string;
};
export type Provider = {
  kind: string;
  lan: boolean;
  endpoint: Endpoint;
  addonMedia?: { origin: string; request: Record<string, string>; contentType?: string };
};
export function permittedAddress(address: string, local: boolean) {
  const range = ip.process(address).range();
  return range === "unicast" || (local && (range === "private" || range === "uniqueLocal"));
}
export function providerAddress(value: string, provider: Provider) {
  const url = directAddress(value);
  if (!url || url.hash || url.port === "0") throw Error("Invalid endpoint");
  const configured = [
    provider.endpoint.url,
    provider.endpoint.guide,
    provider.endpoint.playlist,
  ].some((raw) => raw && new URL(raw).origin === url.origin);
  if (!configured && url.protocol === "http:") throw Error("Unconfigured HTTP origin");
  return { url, local: provider.lan && configured };
}
export function authorization(url: URL, provider: Provider): Record<string, string> {
  const { key, username, password } = provider.endpoint;
  if (url.origin !== new URL(provider.endpoint.url).origin) return {};
  if (provider.kind === "webdav" && username)
    return {
      Authorization: "Basic " + Buffer.from(username + ":" + (password ?? "")).toString("base64"),
    };
  if (!key || provider.kind === "stalker") return {};
  if (provider.kind === "fanart") return { "api-key": key };
  if (provider.kind === "omdb" || provider.kind === "tvdb") return {};
  if (provider.kind === "plex")
    return {
      "X-Plex-Token": key,
      ...(provider.endpoint.device ? { "X-Plex-Client-Identifier": provider.endpoint.device } : {}),
    };
  if (provider.kind === "jellyfin" && provider.endpoint.device)
    return {
      Authorization: mediaHeader("jellyfin", provider.endpoint.device) + ', Token="' + key + '"',
    };
  if (["jellyfin", "emby"].includes(provider.kind))
    return {
      "X-Emby-Token": key,
      ...(provider.endpoint.device
        ? { "X-Emby-Authorization": mediaHeader(provider.kind, provider.endpoint.device) }
        : {}),
    };
  if (provider.kind === "m3u" || provider.kind === "xtream") return {};
  return { Authorization: "Bearer " + key };
}
export function mediaHeader(kind: string, device: string) {
  return (
    (kind === "emby" ? "Emby" : "MediaBrowser") +
    ' Client="Nuvora", Device="Nuvora Server", DeviceId="' +
    device +
    '", Version="1.0"'
  );
}
type ApiOptions = { headers?: Record<string, string>; body?: string; signal?: AbortSignal };
export type ProviderJson = (
  provider: Provider,
  path: string,
  options?: ApiOptions,
) => Promise<unknown>;
export const providerJson: ProviderJson = async (provider, path, options = {}) => {
  const url = new URL(path, provider.endpoint.url);
  if (url.origin !== new URL(provider.endpoint.url).origin) throw Error("Provider origin mismatch");
  const input = await upstream(
    provider,
    url.href,
    undefined,
    options.signal ?? AbortSignal.timeout(12000),
    options.body === undefined ? "GET" : "POST",
    undefined,
    options,
  );
  return JSON.parse((await bounded(input, 8 * 1024 * 1024)).toString());
};
export class ProviderStatus extends Error {
  readonly status: number;
  constructor(status: number) {
    super("Provider rejected request");
    this.status = status;
  }
}

export const finalAddress = new WeakMap<IncomingMessage, string>();
export async function upstream(
  provider: Provider,
  value: string,
  range?: string,
  signal?: AbortSignal,
  method: "GET" | "PROPFIND" | "POST" = "GET",
  portal?: { mac: string; token?: string },
  api?: ApiOptions,
  redirects = 0,
  anonymous = false,
): Promise<IncomingMessage> {
  const { url, local } = providerAddress(value, provider);
  const host = url.hostname.replace(/^\[|\]$/g, "");
  const addresses = await lookup(host, { all: true });
  const first = addresses[0];
  if (!first || addresses.some((a) => !permittedAddress(a.address, local)))
    throw Error("Address unavailable");
  const headers: Record<string, string> = anonymous ? {} : authorization(url, provider);
  // A portal login is never attached to a guide or media request, even on the same host.
  if (portal) {
    const target = new URL(provider.endpoint.url);
    if (
      provider.kind !== "stalker" ||
      url.origin !== target.origin ||
      url.pathname !== target.pathname
    )
      throw Error("Invalid portal request");
    headers.Cookie = "mac=" + portal.mac;
    if (portal.token) headers.Authorization = "Bearer " + portal.token;
  }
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
          ...(api
            ? {
                Accept: "application/json",
                ...api.headers,
                ...(api.body !== undefined
                  ? { "Content-Length": Buffer.byteLength(api.body) }
                  : {}),
              }
            : {}),
          ...(method === "PROPFIND" ? { Depth: "1" } : {}),
          "Accept-Encoding": "identity",
          "User-Agent": "Nuvora/1",
          ...(!anonymous && provider.addonMedia?.origin === url.origin
            ? provider.addonMedia.request
            : {}),
        },
      },
      (res) => {
        if (
          method === "GET" &&
          !portal &&
          !api &&
          redirects < 3 &&
          [301, 302, 303, 307, 308].includes(res.statusCode ?? 0) &&
          res.headers.location
        ) {
          res.destroy();
          const target = URL.parse(res.headers.location, url);
          if (!target || (target.protocol !== "https:" && target.origin !== url.origin))
            return reject(Error("Unsafe provider redirect"));
          resolve(
            upstream(
              provider,
              target.href,
              range,
              signal,
              method,
              undefined,
              undefined,
              redirects + 1,
              anonymous || target.origin !== url.origin,
            ),
          );
          return;
        }
        finalAddress.set(res, url.href);
        if (
          !(
            method === "PROPFIND" ? [207] : method === "POST" ? [200, 201, 204] : [200, 206]
          ).includes(res.statusCode ?? 0)
        ) {
          res.destroy();
          reject(new ProviderStatus(res.statusCode ?? 0));
          return;
        }
        resolve(res);
      },
    );
    req.setTimeout(20000, () => req.destroy(Error("Provider timed out")));
    req.on("error", reject);
    req.end(api?.body);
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
