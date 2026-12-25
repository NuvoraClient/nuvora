import { z } from "zod";
import { endpointProblem } from "../../core/connections.ts";
import type { Source } from "../../core/media.ts";
import { portalReference } from "../iptv/m3u.ts";
import { bounded, type Provider, providerAddress, upstream } from "./transport.ts";
import { portalRows } from "./xtream-catalog.ts";

const record = z.record(z.string(), z.unknown());
type Row = z.infer<typeof record>;
const numeric = /^[0-9]{1,18}$/;
const restricted = (row: Row) =>
  ["locked", "censored", "blocked", "expired", "not_subscribed"].some(
    (field) => row[field] != null && !["0", "false"].includes(String(row[field])),
  );
const scalar = (value: unknown) =>
  typeof value === "string" || (typeof value === "number" && Number.isSafeInteger(value))
    ? String(value)
    : "";
const clean = (value: unknown) =>
  scalar(value)
    .replace(/[\p{Cc}"]/gu, " ")
    .trim()
    .slice(0, 256);

function rows(payload: unknown, limit: number) {
  const page = Array.isArray(payload) ? { data: payload } : record.parse(payload);
  const items = z.array(record).max(limit).parse(page.data);
  if (page.total_items != null && Number(page.total_items) !== items.length)
    throw Error("Incomplete portal catalog");
  return items;
}

// Each operation has its own short-lived login. Only the operator's configured
// endpoint sees the registration, session token and opaque channel command.
export async function portalSession(provider: Provider, signal: AbortSignal) {
  const { url, mac } = provider.endpoint;
  if (!mac || endpointProblem("stalker", provider.endpoint, "full")) throw Error("Invalid portal");
  const registration = mac;
  let token: string | undefined;
  async function response(type: "stb" | "itv", action: string, cmd?: string) {
    const params = new URLSearchParams({
      type,
      action,
      ...(cmd ? { cmd } : {}),
      JsHttpRequest: "1-xml",
    });
    return upstream(provider, url + "?" + params, undefined, signal, "GET", {
      mac: registration,
      token,
    });
  }
  async function request(type: "stb" | "itv", action: string, cmd?: string) {
    const body = await bounded(await response(type, action, cmd));
    const { js } = z.object({ js: z.unknown() }).parse(JSON.parse(body.toString()));
    if (!Array.isArray(js)) {
      const row = record.parse(js);
      if (row.error != null && !["", "0"].includes(String(row.error)))
        throw Error("Portal denied access");
    }
    return js;
  }
  const login = record.parse(await request("stb", "handshake"));
  token = z
    .string()
    .regex(/^[A-Za-z0-9._~+/-]{1,2048}={0,2}$/)
    .parse(login.token);
  const profile = record.parse(await request("stb", "get_profile"));
  const end = Number(profile.end_date ?? 0);
  if (
    scalar(profile.status) !== "0" ||
    !numeric.test(scalar(profile.id)) ||
    Number(profile.id) <= 0 ||
    scalar(profile.mac).toUpperCase() !== mac ||
    restricted(profile) ||
    !Number.isFinite(end) ||
    (end > 0 && end <= Date.now() / 1000)
  )
    throw Error("Inactive portal registration");

  async function* catalog(selected?: string) {
    const groups = new Map<string, { name: string; order: number }>();
    for (const row of rows(await request("itv", "get_genres"), 10000)) {
      const id = scalar(row.id);
      const name = clean(row.title);
      if (numeric.test(id) && name && !restricted(row))
        groups.set(id, { name, order: groups.size });
    }
    const input = await response("itv", "get_all_channels");
    const seen = new Set<string>();
    const include = selected === undefined ? undefined : (row: Row) => scalar(row.id) === selected;
    for await (const row of portalRows(input, include)) {
      const id = scalar(row.id);
      const genre = scalar(row.tv_genre_id);
      const group = groups.get(genre);
      if (!group || restricted(row)) continue;
      const name = clean(row.name);
      const cmd = row.cmd;
      if (
        !numeric.test(id) ||
        seen.has(id) ||
        !name ||
        typeof cmd !== "string" ||
        !cmd.trim() ||
        cmd.length > 2048
      )
        throw Error("Invalid portal channel");
      seen.add(id);
      yield {
        id,
        name,
        group: group.name,
        order: group.order,
        genre,
        guide: clean(row.xmltv_id) || id,
        cmd,
      };
    }
  }
  async function resolve(reference: string, identity: string) {
    const match = portalReference.exec(reference);
    if (!match?.[2] || match[1] !== identity.replaceAll("-", "")) throw Error("Unknown portal");
    // Finish reading before exchanging the command. A late error, duplicate
    // or truncated catalogue invalidates the selection.
    let command: string | undefined;
    for await (const row of catalog(match[2])) command = row.cmd;
    if (!command) throw Error("Channel unavailable");
    const link = record.parse(await request("itv", "create_link", command));
    const value = scalar(link.cmd)
      .replace(/^ffmpeg /, "")
      .trim();
    if (restricted(link) || !/^https?:\/\/\S+$/i.test(value)) throw Error("Invalid portal link");
    return providerAddress(value, provider).url.href;
  }
  async function* playlist(identity: string): AsyncGenerator<Source> {
    const scope = identity.replaceAll("-", "");
    if (!/^[a-f0-9]{32}$/.test(scope)) throw Error("Unknown portal");
    for await (const row of catalog()) {
      yield {
        url: "nuvora-portal:" + scope + ":" + row.id,
        kind: "live",
        title: row.name.toWellFormed(),
        group: row.group.toWellFormed(),
        categoryId: row.genre,
        groupOrder: row.order,
        providerId: row.guide.toWellFormed(),
      };
    }
  }
  return { playlist, resolve };
}
