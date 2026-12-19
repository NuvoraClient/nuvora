import type { FastifyInstance } from "fastify";
import { z } from "zod";
import { type AddonPolicy, permitsAddon } from "../core/addons.ts";
import type { Connection } from "../core/connections.ts";
import type { Query } from "../packages/database/index.ts";
import { bounded, providerAddress, upstream } from "../packages/providers/transport.ts";
import { decrypt } from "./connections.ts";
import { Failure } from "./failure.ts";
import type { Auth } from "./profiles.ts";
import type { vault } from "./security.ts";

const missing = () => new Failure(404, "Provider unavailable");
const media = z.strictObject({
  video: z.string().regex(/^tt[0-9]{7,10}(:[0-9]{1,5}:[0-9]{1,5})?$/),
  type: z.enum(["movie", "series"]),
});
const stream = z.object({
  name: z.string().optional(),
  title: z.string().optional(),
  url: z.string().max(8192),
});
const ticket = z.strictObject({
  profile: z.int(),
  id: z.int(),
  revision: z.int(),
  url: z.string(),
  until: z.int(),
});
type Vault = ReturnType<typeof vault>;

async function assigned(q: Query, profile: number, id: number, open: Vault["open"], lock = false) {
  const [row] = await q<Connection & { secret: string }>(
    `SELECT c.* FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.id=$2 ${lock ? "FOR UPDATE OF c,x" : ""}`,
    [profile, id],
  );
  if (!row || row.kind !== "addon" || (row.mode !== "full" && !row.expose)) throw missing();
  const endpoint = decrypt(row.secret, open);
  const [policy] = await q<AddonPolicy>(
    "SELECT personal,rules FROM addon_policy" + (lock ? " FOR SHARE" : ""),
  );
  if (!policy || !permitsAddon(policy, new URL(endpoint.url).origin)) throw missing();
  return { ...row, endpoint };
}

export async function directService(
  q: Query,
  profile: number,
  id: number,
  open: Vault["open"],
  lock = false,
) {
  const [row] = await q<Connection & { secret: string }>(
    `SELECT c.* FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.id=$2 AND c.mode='direct' AND c.expose ${lock ? "FOR UPDATE OF c,x" : ""}`,
    [profile, id],
  );
  if (!row || !["jellyfin", "emby", "plex", "addon"].includes(row.kind)) throw missing();
  if (row.kind === "addon") return assigned(q, profile, id, open, lock);
  return { ...row, endpoint: decrypt(row.secret, open) };
}

export function registerManagedStreams(app: FastifyInstance, q: Query, auth: Auth, box: Vault) {
  // Only release the minimum client parameters after explicit per-service approval.
  app.post("/api/connections/:id/direct", async (req, reply) => {
    const profile = (await auth(req)).id;
    const id = Number((req.params as { id: string }).id);
    if (!Number.isSafeInteger(id) || id < 1) throw missing();
    const row = await directService(q, profile, id, box.open);
    const { url, username, key } = row.endpoint;
    if (new URL(url).protocol !== "https:") throw missing();
    reply.header("Cache-Control", "private, no-store");
    return row.kind === "addon"
      ? { url, revision: row.revision }
      : { url: new URL(url).origin, username, key, revision: row.revision };
  });
  app.post("/api/connections/:id/streams", async (req) => {
    const profile = (await auth(req)).id;
    const input = media.safeParse(req.body);
    const id = Number((req.params as { id: string }).id);
    if (!input.success || !Number.isSafeInteger(id) || id < 1) throw missing();
    const provider = await assigned(q, profile, id, box.open);
    if (provider.mode === "direct") throw missing();
    const { video, type } = input.data;
    const address = new URL(provider.endpoint.url);
    if (!address.pathname.endsWith("/manifest.json")) throw missing();
    address.pathname = address.pathname.replace(
      /manifest\.json$/,
      "stream/" + type + "/" + encodeURIComponent(video) + ".json",
    );
    try {
      const data = await bounded(await upstream(provider, address.href));
      const { streams } = z
        .object({ streams: z.array(z.unknown()).max(1000) })
        .parse(JSON.parse(data.toString()));
      const items: Array<{ label: string; selection: string }> = [];
      for (const candidate of streams) {
        const result = stream.safeParse(candidate);
        if (!result.success) continue;
        const { name, title, url } = result.data;
        try {
          providerAddress(url, provider);
        } catch {
          continue;
        }
        const details = [name, title].filter(Boolean).join(" · ").slice(0, 200);
        const sensitive = [
          provider.endpoint.key,
          provider.endpoint.password,
          provider.endpoint.url,
        ].some((v) => v && details.includes(v));
        const label =
          (!sensitive && !/https?:|\p{Cc}/iu.test(details) && details) ||
          "Stream " + (items.length + 1);
        items.push({
          label,
          selection: box.seal(
            JSON.stringify({
              profile,
              id,
              revision: provider.revision,
              url,
              until: Date.now() + 1800000,
            }),
          ),
        });
        if (items.length === 100) break;
      }
      return { items };
    } catch {
      throw new Failure(502, "Could not check the addon");
    }
  });
  app.get("/api/metadata/:imdb", async (req) => {
    const profile = (await auth(req)).id;
    const imdb = (req.params as { imdb: string }).imdb;
    if (!/^tt[0-9]{7,10}$/.test(imdb)) throw missing();
    const [row] = await q<Connection & { secret: string }>(
      "SELECT c.* FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.kind='metadata' ORDER BY c.id LIMIT 1",
      [profile],
    );
    if (!row) return { available: false };
    const endpoint = decrypt(row.secret, box.open);
    const url = new URL("/3/find/" + imdb + "?external_source=imdb_id", endpoint.url);
    try {
      const data = await bounded(await upstream({ ...row, endpoint }, url.href));
      const item = z.object({
        id: z.int().positive(),
        overview: z.string().max(6000).nullish(),
        poster_path: z
          .string()
          .regex(/^\/[a-zA-Z0-9_-]+\.jpg$/)
          .nullish(),
        backdrop_path: z
          .string()
          .regex(/^\/[a-zA-Z0-9_-]+\.jpg$/)
          .nullish(),
      });
      const result = z
        .object({ movie_results: z.array(item), tv_results: z.array(item) })
        .parse(JSON.parse(data.toString()));
      return { available: true, movie: result.movie_results[0], series: result.tv_results[0] };
    } catch {
      throw new Failure(502, "Metadata unavailable");
    }
  });
}
export async function selection(q: Query, profile: number, body: unknown, open: Vault["open"]) {
  const input = z.strictObject({ selection: z.string().max(65536) }).safeParse(body);
  if (!input.success) throw missing();
  let entry: z.infer<typeof ticket>;
  try {
    entry = ticket.parse(JSON.parse(open(input.data.selection)));
  } catch {
    throw missing();
  }
  if (entry.profile !== profile || entry.until < Date.now()) throw missing();
  const provider = await assigned(q, profile, entry.id, open, true);
  if (entry.revision !== provider.revision) throw missing();
  return { provider, url: entry.url };
}
