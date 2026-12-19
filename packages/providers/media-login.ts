import { randomUUID } from "node:crypto";
import { z } from "zod";
import { directAddress } from "./direct.ts";
import { mediaHeader, type Provider, type ProviderJson } from "./transport.ts";

const credential = z.string().regex(/^[A-Za-z0-9._~+=/-]{1,2048}$/);
const id = z.string().regex(/^[A-Za-z0-9_-]{1,128}$/);
const newDevice = () => randomUUID().replaceAll("-", "");

export async function mediaLogin(request: ProviderJson, provider: Provider) {
  const { kind, endpoint } = provider;
  const device = newDevice();
  const emby = kind === "emby";
  const data = await request(provider, (emby ? "/emby" : "") + "/Users/AuthenticateByName", {
    headers: {
      "Content-Type": "application/json",
      [emby ? "X-Emby-Authorization" : "Authorization"]: mediaHeader(kind, device),
    },
    body: JSON.stringify({ Username: endpoint.username, Pw: endpoint.password }),
  });
  const result = z.object({ User: z.object({ Id: id }), AccessToken: credential }).parse(data);
  return { url: endpoint.url, username: result.User.Id, key: result.AccessToken, device };
}

const plex = { kind: "plex", lan: false, endpoint: { url: "https://plex.tv" } };
const plexHeaders = (device: string) => ({
  "X-Plex-Product": "Nuvora",
  "X-Plex-Client-Identifier": device,
  "X-Plex-Version": "1.0",
  "X-Plex-Platform": "Server",
});
export async function startPlex(request: ProviderJson) {
  const device = newDevice();
  const result = await request(plex, "/api/v2/pins?strong=false", {
    headers: { ...plexHeaders(device), "Content-Type": "application/x-www-form-urlencoded" },
    body: "",
  });
  const pin = z
    .object({
      id: z.coerce.number().int().positive(),
      code: z.string().regex(/^[A-Za-z0-9]{4,12}$/),
      expiresIn: z.number().positive().optional(),
    })
    .parse(result);
  return {
    device,
    id: pin.id,
    code: pin.code,
    until: Date.now() + 1000 * Math.min(300, pin.expiresIn ?? 300),
  };
}

export async function plexServers(request: ProviderJson, device: string, pin: number) {
  const headers = plexHeaders(device);
  const auth = z
    .object({ authToken: credential.nullish() })
    .parse(await request(plex, "/api/v2/pins/" + pin, { headers }));
  if (!auth.authToken) return null;
  const data = await request(plex, "/api/v2/resources?includeHttps=1&includeRelay=0", {
    headers: { ...headers, "X-Plex-Token": auth.authToken },
  });
  const servers = z.array(z.unknown()).max(1000).parse(data);
  const options = [];
  for (const entry of servers) {
    const row = z
      .object({
        provides: z.string(),
        name: z.string().min(1).max(256),
        accessToken: credential,
        connections: z.array(
          z.object({
            uri: z.string(),
            relay: z.boolean().optional(),
            local: z.boolean().optional(),
          }),
        ),
      })
      .safeParse(entry);
    if (!row.success || !row.data.provides.split(",").includes("server")) continue;
    for (const connection of row.data.connections) {
      const target = directAddress(connection.uri);
      if (
        target?.protocol !== "https:" ||
        target.pathname !== "/" ||
        target.search ||
        target.hash ||
        connection.relay
      )
        continue;
      options.push({
        name: row.data.name,
        host: target.host,
        local: !!connection.local,
        endpoint: { url: target.origin, key: row.data.accessToken, device },
      });
      if (options.length >= 64) return options;
    }
  }
  return options;
}
