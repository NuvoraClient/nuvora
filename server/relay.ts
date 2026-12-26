import type { FastifyInstance } from "fastify";
import type { Database } from "../packages/database/index.ts";
import { dash, hls } from "../packages/providers/manifests.ts";
import { shareRead } from "../packages/providers/smb.ts";
import {
  bounded,
  finalAddress,
  type Provider,
  providerAddress,
  upstream,
} from "../packages/providers/transport.ts";
import { Failure } from "./failure.ts";
import { token } from "./security.ts";

const marker = /\$(Number|Time|RepresentationID|Bandwidth)(?:%0\d{1,2}d)?\$/g;
type Grant = { slot: number; provider: Provider; url: string; identity: string };
export function registerRelay(app: FastifyInstance, db: Database, origin: string | undefined) {
  const grants = new Map<string, Grant>();
  const keys = new Map<string, string>();
  function revoke(key: string) {
    const grant = grants.get(key);
    if (grant) keys.delete(grant.identity);
    grants.delete(key);
  }
  const unavailable = () => new Failure(404, "Stream unavailable");
  const prefix = (origin ?? "").replace(/\/$/, "") + "/api/relay/";
  function issue(slot: number, provider: Provider, url: string, template = false) {
    if (!origin) throw new Failure(503, "Configure NUVORA_ORIGIN before proxy playback");
    const { url: target } = providerAddress(url, provider);
    const identity = JSON.stringify([slot, url]);
    const key = keys.get(identity) ?? token();
    const ext = target.pathname.match(/\.[a-z0-9]{1,6}$/i)?.[0] ?? ".bin";
    const fields = template ? Array.from(url.matchAll(marker), (m) => m[0]) : [];
    if (fields.length > 6) throw unavailable();
    grants.delete(key);
    grants.set(key, { slot, provider, url, identity });
    keys.set(identity, key);
    if (grants.size > 32768) revoke(grants.keys().next().value as string);
    return (
      prefix +
      key +
      "/stream" +
      ext +
      (fields.length ? "?" + fields.map((field, i) => "p" + i + "=" + field).join("&") : "")
    );
  }
  async function live(slot: number) {
    const rows = await db.query(
      `SELECT 1 FROM playbacks p JOIN sessions s ON p.device=s.id
 JOIN accounts a ON a.id=s.account JOIN profile_access x ON x.account=a.id AND x.profile=s.profile
 JOIN profile_connections pc ON pc.profile=x.profile AND pc.connection=p.connection
 WHERE p.id=$1 AND NOT p.paused AND NOT a.disabled AND pc.enabled AND p.expires>now() AND s.expires>now()`,
      [slot],
    );
    return rows.length > 0;
  }
  let sweeping = false;
  const sweep = setInterval(async () => {
    if (!grants.size || sweeping) return;
    sweeping = true;
    try {
      const rows = await db.query<{ id: number }>(
        "SELECT id FROM playbacks WHERE connection IS NOT NULL AND expires>now()",
      );
      const alive = new Set(rows.map((r) => r.id));
      for (const [key, g] of grants) if (!alive.has(g.slot)) revoke(key);
    } catch {
      grants.clear();
      keys.clear();
    } finally {
      sweeping = false;
    }
  }, 60000);
  sweep.unref();
  app.addHook("onClose", async () => {
    clearInterval(sweep);
    grants.clear();
    keys.clear();
  });
  app.get("/api/relay/:token/:file", async (req, reply) => {
    const key = (req.params as { token: string }).token;
    const grant = grants.get(key);
    if (!grant || !(await live(grant.slot))) throw unavailable();
    const { provider, slot } = grant;
    grants.delete(key);
    grants.set(key, grant);
    let index = 0;
    const url = grant.url.replace(marker, (_, name) => {
      const value = (req.query as Record<string, string>)["p" + index++];
      if (
        typeof value !== "string" ||
        !(name === "RepresentationID" ? /^[\w-]{1,80}$/ : /^\d{1,24}$/).test(value)
      )
        throw unavailable();
      return value;
    });
    const controller = new AbortController();
    reply.raw.once("close", () => controller.abort());
    try {
      const input =
        provider.kind === "smb"
          ? await shareRead(provider, url, req.headers.range, controller.signal)
          : await upstream(provider, url, req.headers.range, controller.signal);
      const base = "httpVersion" in input ? (finalAddress.get(input) ?? url) : url;
      const hint =
        provider.addonMedia?.origin === new URL(base).origin
          ? provider.addonMedia.contentType
          : undefined;
      const type =
        hint?.toLowerCase() ??
        input.headers["content-type"]?.split(";")[0]?.toLowerCase() ??
        "application/octet-stream";
      const path = new URL(base).pathname;
      const playlist = /mpegurl/.test(type) || /\.m3u8$/i.test(path);
      const mpd = type === "application/dash+xml" || /\.mpd$/i.test(path);
      if (playlist || mpd) {
        const body = (await bounded(input)).toString();
        // The declared MIME type belongs to the selected manifest, never to its keys or segments.
        const child = provider.addonMedia?.contentType
          ? {
              ...provider,
              addonMedia: {
                origin: provider.addonMedia.origin,
                request: provider.addonMedia.request,
              },
            }
          : provider;
        const rewrite = (v: string) => issue(slot, child, new URL(v, base).href, mpd);
        return reply
          .type(playlist ? "application/vnd.apple.mpegurl" : "application/dash+xml")
          .send(playlist ? hls(body, rewrite) : dash(body, base, rewrite));
      }
      for (const field of ["content-range", "accept-ranges", "content-length"]) {
        const value = input.headers[field];
        if (value) reply.header(field, value);
      }
      let checking = false;
      const check = setInterval(async () => {
        // Fail closed when the previous authorization is still outstanding.
        if (checking || controller.signal.aborted) {
          controller.abort();
          return;
        }
        checking = true;
        try {
          if (!(await live(slot))) controller.abort();
        } catch {
          controller.abort();
        } finally {
          checking = false;
        }
      }, 4000);
      input.once("close", () => clearInterval(check));
      return reply
        .code(input.statusCode ?? 200)
        .type(
          /^(audio|video)\//.test(type) || type === "text/vtt" ? type : "application/octet-stream",
        )
        .send(input);
    } catch (cause) {
      throw new Failure(502, "Provider stream unavailable", { cause });
    }
  });
  return issue;
}
export type Relay = ReturnType<typeof registerRelay>;
