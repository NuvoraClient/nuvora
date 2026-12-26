import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Database } from "../packages/database/index.ts";
import { bounded, upstream } from "../packages/providers/transport.ts";
import { decrypt } from "./connections.ts";
import { Failure } from "./failure.ts";
import { token } from "./security.ts";
import { session } from "./sessions.ts";

export type Artwork = (req: FastifyRequest, playlist: number, value: string) => string | null;
export function registerArt(
  app: FastifyInstance,
  db: Database,
  origin: string | undefined,
  open: (encrypted: string) => string,
): Artwork {
  const requests = new Map<
    string,
    { device: string; playlist: number; url: string; expires: number }
  >();
  app.addHook("onClose", async () => requests.clear());
  app.get("/api/provider-art/:key", async (req, reply) => {
    const key = (req.params as { key: string }).key;
    const grant = requests.get(key);
    const missing = () => new Failure(404, "Artwork unavailable");
    if (!grant || grant.expires < Date.now()) {
      requests.delete(key);
      throw missing();
    }
    const [row] = await db.query<{ kind: string; lan: boolean; secret: string }>(
      `SELECT c.kind,c.lan,c.secret FROM playlists p JOIN connections c ON c.id=p.connection
       JOIN profile_connections pc ON pc.profile=p.owner AND pc.connection=p.connection
       JOIN sessions s ON s.profile=p.owner JOIN profile_access a ON a.profile=s.profile AND a.account=s.account
       JOIN accounts u ON u.id=s.account WHERE s.digest=$1 AND s.expires>now() AND p.id=$2
       AND p.enabled AND pc.enabled AND NOT u.disabled AND c.mode<>'direct'`,
      [grant.device, grant.playlist],
    );
    if (!row || reply.raw.destroyed) throw missing();
    const client = new AbortController();
    reply.raw.once("close", () => client.abort());
    try {
      const data = await upstream(
        { ...row, endpoint: decrypt(row.secret, open) },
        grant.url,
        undefined,
        AbortSignal.any([client.signal, AbortSignal.timeout(8000)]),
      );
      const type = data.headers["content-type"]?.split(";")[0]?.toLowerCase();
      if (
        !type ||
        !["image/jpeg", "image/png", "image/webp", "image/avif", "image/gif"].includes(type)
      ) {
        data.destroy();
        throw missing();
      }
      const result = await bounded(data, 2 * 1024 * 1024);
      return reply
        .header("Cache-Control", "private, max-age=300")
        .header("X-Content-Type-Options", "nosniff")
        .type(type)
        .send(result);
    } catch {
      throw missing();
    }
  });
  return (req, playlist, value) => {
    if (value.startsWith("logo:")) return value.slice(5);
    if (!origin || !value.startsWith("managed-art:")) return null;
    const key = token();
    if (requests.size >= 16384) requests.delete(requests.keys().next().value as string);
    requests.set(key, {
      device: session(req),
      playlist,
      url: value.slice("managed-art:".length),
      expires: Date.now() + 600000,
    });
    return origin.replace(/\/$/, "") + "/api/provider-art/" + key;
  };
}
