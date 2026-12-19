import { z } from "zod";
import { endpointProblem } from "../../core/connections.ts";
import { portalReference } from "../iptv/m3u.ts";
import { bounded, type Provider, providerAddress, upstream } from "./transport.ts";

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
  async function request(type: "stb" | "itv", action: string, cmd?: string) {
    const params = new URLSearchParams({
      type,
      action,
      ...(cmd ? { cmd } : {}),
      JsHttpRequest: "1-xml",
    });
    const res = await upstream(provider, url + "?" + params, undefined, signal, "GET", {
      mac: registration,
      token,
    });
    const body = await bounded(res, action === "get_all_channels" ? 64 * 1024 * 1024 : 4194304);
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

  async function catalog(selected?: string) {
    const groups = new Map<string, { name: string; order: number }>();
    for (const row of rows(await request("itv", "get_genres"), 10000)) {
      const id = scalar(row.id);
      const name = clean(row.title);
      if (numeric.test(id) && name && !restricted(row))
        groups.set(id, { name, order: groups.size });
    }
    const items = rows(await request("itv", "get_all_channels"), 200000);
    const channels = new Map<
      string,
      { name: string; group: string; order: number; genre: string; guide: string; cmd: string }
    >();
    for (const row of items) {
      const id = scalar(row.id);
      if (selected !== undefined && id !== selected) continue;
      const genre = scalar(row.tv_genre_id);
      const group = groups.get(genre);
      if (!group || restricted(row)) continue;
      const name = clean(row.name);
      const cmd = row.cmd;
      if (
        !numeric.test(id) ||
        channels.has(id) ||
        !name ||
        typeof cmd !== "string" ||
        !cmd.trim() ||
        cmd.length > 2048
      )
        throw Error("Invalid portal channel");
      channels.set(id, {
        name,
        group: group.name,
        order: group.order,
        genre,
        guide: clean(row.xmltv_id) || id,
        cmd,
      });
    }
    return channels;
  }
  async function resolve(reference: string, identity: string) {
    const match = portalReference.exec(reference);
    if (!match?.[2] || match[1] !== identity.replaceAll("-", "")) throw Error("Unknown portal");
    const channel = (await catalog(match[2])).get(match[2]);
    if (!channel) throw Error("Channel unavailable");
    const link = record.parse(await request("itv", "create_link", channel.cmd));
    const value = scalar(link.cmd)
      .replace(/^ffmpeg /, "")
      .trim();
    if (restricted(link) || !/^https?:\/\/\S+$/i.test(value)) throw Error("Invalid portal link");
    return providerAddress(value, provider).url.href;
  }
  async function playlist(identity: string) {
    const scope = identity.replaceAll("-", "");
    const lines: Buffer[] = [];
    for (const [id, row] of await catalog()) {
      lines.push(
        Buffer.from(
          '#EXTINF:-1 nuvora-category="' +
            row.genre +
            '" nuvora-order="' +
            row.order +
            '" tvg-id="' +
            row.guide +
            '" group-title="' +
            row.group +
            '",' +
            row.name +
            "\nnuvora-portal:" +
            scope +
            ":" +
            id +
            "\n",
        ),
      );
    }
    return lines;
  }
  return { playlist, resolve };
}
