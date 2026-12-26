import type { FastifyInstance } from "fastify";
import { z } from "zod";
import { addonFilters, type Connection, directLayout, metadataKinds } from "../core/connections.ts";
import type { Query } from "../packages/database/index.ts";
import { enrich } from "../packages/providers/metadata.ts";
import {
  bounded,
  type ProviderJson,
  providerAddress,
  upstream,
} from "../packages/providers/transport.ts";
import { addonResource, feature, mediaHints } from "./addon-resources.ts";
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
  name: z.string().nullish(),
  title: z.string().nullish(),
  description: z.string().nullish(),
  url: z.string().max(8192),
});
const ticket = z.strictObject({
  profile: z.int(),
  id: z.int(),
  revision: z.int(),
  url: z.string(),
  until: z.int(),
  capability: z.enum(["movie", "series", "live"]).optional(),
  headers: mediaHints.optional(),
  policy: z.string().optional(),
});
type Vault = ReturnType<typeof vault>;

async function assigned(q: Query, profile: number, id: number, open: Vault["open"], lock = false) {
  const [row] = await q<Connection & { secret: string }>(
    `SELECT c.*, (c.addon_disabled || x.addon_hidden) AS "addonDisabled" FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.id=$2 ${lock ? "FOR UPDATE OF c,x" : ""}`,
    [profile, id],
  );
  if (!row || row.kind !== "addon" || (row.mode !== "full" && !row.expose)) throw missing();
  const endpoint = decrypt(row.secret, open);
  return { ...row, endpoint };
}

export async function directService(
  q: Query,
  profile: number,
  id: number,
  open: Vault["open"],
  lock = false,
) {
  const [row] = await q<Connection & { secret: string; identity: string }>(
    `SELECT c.*,c.provider_progress AS "providerProgress" FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.id=$2 AND c.mode='direct' AND c.expose ${lock ? "FOR UPDATE OF c,x" : ""}`,
    [profile, id],
  );
  if (
    !row ||
    ![
      "jellyfin",
      "emby",
      "plex",
      "addon",
      "m3u",
      "xtream",
      "debrid",
      "alldebrid",
      "premiumize",
      "torbox",
    ].includes(row.kind)
  )
    throw missing();

  return { ...row, endpoint: decrypt(row.secret, open) };
}

export function registerManagedStreams(
  app: FastifyInstance,
  q: Query,
  auth: Auth,
  box: Vault,
  request: ProviderJson,
) {
  const quota = new Map<string, number[]>();
  app.post("/api/connections/:id/addon", async (req, reply) => {
    const profile = (await auth(req)).id;
    const id = Number((req.params as { id: string }).id);
    if (!Number.isSafeInteger(id) || id < 1) throw missing();
    const provider = await assigned(q, profile, id, box.open);
    if (provider.mode === "direct") throw missing();
    const now = Date.now();
    const bucket = profile + "/" + id;
    for (const [key, times] of quota) if ((times.at(-1) ?? 0) < now - 60000) quota.delete(key);
    const calls = (quota.get(bucket) ?? []).filter((t) => t > now - 60000);
    if (calls.length >= 60) throw new Failure(429, "Wait before retrying this addon");
    quota.set(bucket, [...calls, now]);
    reply.header("Cache-Control", "private, no-store");
    try {
      const data = await addonResource(provider, profile, req.body, request, box);
      const fresh = await assigned(q, profile, id, box.open);
      if (
        fresh.revision !== provider.revision ||
        JSON.stringify(fresh.addonDisabled) !== JSON.stringify(provider.addonDisabled)
      )
        throw missing();
      return data;
    } catch (e) {
      if (e instanceof Failure) throw e;
      throw new Failure(502, "Could not read the addon resource", { cause: e });
    }
  });
  app.put("/api/connections/:id/addon-hidden", async (req) => {
    const user = await auth(req);
    const body = z.object({ revision: z.int(), hidden: addonFilters }).safeParse(req.body);
    const id = Number((req.params as { id: string }).id);
    if (!body.success || !Number.isSafeInteger(id) || user.canEdit === false) throw missing();
    const rows = await q(
      "UPDATE profile_connections x SET addon_hidden=$1::jsonb FROM connections c WHERE c.id=x.connection AND x.profile=$2 AND c.id=$3 AND c.kind='addon' AND c.revision=$4 RETURNING x.connection",
      [JSON.stringify(body.data.hidden), user.id, id, body.data.revision],
    );
    if (!rows.length) throw missing();
    return { saved: true };
  });
  // Only release the minimum client parameters after explicit per-service approval.
  app.post("/api/connections/:id/direct", async (req, reply) => {
    const profile = (await auth(req)).id;
    const id = Number((req.params as { id: string }).id);
    if (!Number.isSafeInteger(id) || id < 1) throw missing();
    const row = await directService(q, profile, id, box.open);
    const { url, username, key } = row.endpoint;
    if (!/^https?:$/.test(new URL(url).protocol)) throw missing();
    reply.header("Cache-Control", "private, no-store");
    if (["m3u", "xtream", "debrid", "alldebrid", "premiumize", "torbox"].includes(row.kind)) {
      const { password, guide } = row.endpoint;
      return {
        url,
        identity: row.identity,
        revision: row.revision,
        layout: (
          await q<{ layout: unknown }>(
            "SELECT direct_layout AS layout FROM profile_connections WHERE profile=$1 AND connection=$2 AND enabled",
            [profile, id],
          )
        )[0]?.layout,
        parts: row.parts,
        ...(row.kind === "xtream"
          ? { username, password, guide }
          : row.kind === "m3u"
            ? { guide }
            : { key }),
      };
    }
    return row.kind === "addon"
      ? { url, playlist: row.endpoint.playlist, revision: row.revision }
      : {
          url: new URL(url).origin,
          username,
          key,
          revision: row.revision,
          providerProgress: row.owner != null && row.providerProgress === true,
        };
  });
  app.put("/api/connections/:id/direct-layout", { bodyLimit: 1024 * 1024 }, async (req) => {
    const user = await auth(req);
    if (!user.canEdit) throw new Failure(403, "Profile settings are locked");
    const id = Number((req.params as { id: string }).id);
    const input = z.strictObject({ revision: z.int(), layout: directLayout }).safeParse(req.body);
    if (!Number.isSafeInteger(id) || !input.success)
      throw new Failure(400, "Review the group selection");
    const [saved] = await q(
      `UPDATE profile_connections x SET direct_layout=$4::jsonb FROM connections c
       WHERE x.profile=$1 AND c.id=$2 AND c.revision=$3 AND c.id=x.connection AND x.enabled AND c.mode='direct'
       AND c.kind IN ('m3u','xtream') AND c.expose RETURNING x.connection`,
      [user.id, id, input.data.revision, JSON.stringify(input.data.layout)],
    );
    if (!saved) throw missing();
    return { ok: true };
  });
  const ref = z.string().regex(/^[a-f0-9]{64}$/);
  const statePath = "/api/connections/:id/direct-activity";
  app.post(statePath, async (req, reply) => {
    const profile = (await auth(req)).id;
    const id = Number((req.params as { id: string }).id);
    if (!Number.isSafeInteger(id) || id < 1) throw missing();
    const service = await directService(q, profile, id, box.open);
    const input = z.strictObject({ revision: z.int(), after: ref.optional() }).safeParse(req.body);
    if (!input.success || input.data.revision !== service.revision)
      throw new Failure(409, "Reload connection");
    reply.header("Cache-Control", "private, no-store");
    return {
      items: await q(
        "SELECT ref,revision,seconds,completed,favorite,(extract(epoch from visited)*1000000)::bigint::float8 AS visited FROM direct_activity WHERE owner=$1 AND service=$2 AND ref>$3 ORDER BY ref LIMIT 250",
        [profile, service.identity, input.data.after ?? ""],
      ),
    };
  });
  app.put(statePath, async (req) => {
    const profile = (await auth(req)).id;
    const id = Number((req.params as { id: string }).id);
    if (!Number.isSafeInteger(id) || id < 1) throw missing();
    const service = await directService(q, profile, id, box.open);
    const common = z.object({ revision: z.int(), ref });
    const parsed = z
      .union([
        common.extend({ favorite: z.boolean() }).strict(),
        common.extend({ visited: z.literal(true) }).strict(),
        common
          .extend({
            position: z.int().nonnegative(),
            seconds: z.number().min(0).max(31536000),
            completed: z.boolean(),
          })
          .strict(),
      ])
      .safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Invalid activity");
    const v = parsed.data;
    if (v.revision !== service.revision) throw new Failure(409, "Reload connection");
    const position = "position" in v ? v.position : null;
    const [saved] = await q(
      `INSERT INTO direct_activity(owner,service,ref,revision,favorite,visited,seconds,completed)
      SELECT $1,c.identity,$2,CASE WHEN $3::int IS NULL THEN 0 ELSE 1 END,coalesce($4,false),CASE WHEN $5 THEN now() END,$6,$7
      FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.profile=$1 AND c.id=$8 AND x.enabled AND c.revision=$9 AND c.mode='direct' AND c.expose
      AND (coalesce($3,0)=0 OR EXISTS(SELECT 1 FROM direct_activity WHERE owner=$1 AND service=c.identity AND ref=$2))
      ON CONFLICT(owner,service,ref) DO UPDATE SET
      favorite=coalesce($4,direct_activity.favorite),visited=coalesce(excluded.visited,direct_activity.visited),
      seconds=CASE WHEN $3 IS NULL THEN direct_activity.seconds ELSE $6 END,
      completed=CASE WHEN $3 IS NULL THEN direct_activity.completed ELSE $7 END,
      revision=direct_activity.revision+CASE WHEN $3 IS NULL THEN 0 ELSE 1 END
      WHERE $3 IS NULL OR direct_activity.revision=$3 RETURNING revision`,
      [
        profile,
        v.ref,
        position,
        "favorite" in v ? v.favorite : null,
        "visited" in v,
        "seconds" in v ? v.seconds : 0,
        "completed" in v ? v.completed : false,
        id,
        v.revision,
      ],
    );
    if (!saved) throw new Failure(409, "Reload playback progress");
    return saved;
  });
  app.post("/api/connections/:id/streams", async (req) => {
    const profile = (await auth(req)).id;
    const input = media.safeParse(req.body);
    const id = Number((req.params as { id: string }).id);
    if (!input.success || !Number.isSafeInteger(id) || id < 1) throw missing();
    const provider = await assigned(q, profile, id, box.open);
    if (provider.mode === "direct") throw missing();
    const { video, type } = input.data;
    if (provider.addonDisabled?.includes(feature(type))) throw missing();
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
      let blocked = false;
      for (const candidate of streams) {
        const result = stream.safeParse(candidate);
        if (!result.success) continue;
        const { name, title, description, url } = result.data;
        // Some addons return an IP refusal and a support page as a stream.
        // Never send that page or its query string to the media player.
        if (
          /\b(?:spammy ip|ip (?:address )?(?:blocked|banned)|blocked ip)\b/i.test(
            [name, title, description].join(" "),
          )
        ) {
          blocked = true;
          continue;
        }
        try {
          providerAddress(url, provider);
        } catch {
          continue;
        }
        const secrets = [
          provider.endpoint.key,
          provider.endpoint.password,
          provider.endpoint.url,
          url,
        ];
        const lines = [name, title, description]
          .flatMap((part) => (part ?? "").split(/[\r\n]+/))
          .map((line) => line.trim())
          .filter(
            (line) =>
              line &&
              !/https?:|magnet:|\p{Cc}|\p{Bidi_Control}|\b[a-f0-9]{32,}\b|\b(?:api[_-]?key|token|password|authorization)\s*[:=]/iu.test(
                line,
              ) &&
              !secrets.some((value) => value && line.includes(value)),
          );
        const label =
          [...new Set(lines)].join("\n").slice(0, 4096).toWellFormed() ||
          "Stream " + (items.length + 1);
        items.push({
          label,
          selection: box.seal(
            JSON.stringify({
              profile,
              id,
              revision: provider.revision,
              url,
              capability: feature(type),
              until: Date.now() + 1800000,
            }),
          ),
        });
        if (items.length === 100) break;
      }
      return {
        items,
        ...(blocked && !items.length ? { unavailable: "ip_blocked" } : {}),
      };
    } catch (cause) {
      throw new Failure(502, "Could not check the addon", { cause });
    }
  });
  app.get("/api/metadata/:imdb", async (req) => {
    const profile = (await auth(req)).id;
    const imdb = (req.params as { imdb: string }).imdb;
    if (!/^tt[0-9]{7,10}$/.test(imdb)) throw missing();
    const params = z
      .object({
        type: z.enum(["movie", "series"]).optional(),
        provider: z
          .string()
          .regex(/^[1-9]\d{0,9}$/)
          .transform(Number)
          .pipe(z.int().max(2147483647))
          .optional(),
      })
      .safeParse(req.query);
    if (!params.success) throw missing();
    const { type, provider } = params.data;
    const rows = await q<Connection & { secret: string }>(
      "SELECT DISTINCT ON (c.kind) c.kind,c.lan,c.secret FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.enabled AND x.profile=$1 AND c.kind=ANY($2::text[]) AND ($3::int IS NULL OR c.id=$3) ORDER BY c.kind,c.id",
      [profile, metadataKinds, provider ?? null],
    );
    if (!rows.length) return { available: false };
    const services = metadataKinds.flatMap((kind) =>
      rows
        .filter((r) => r.kind === kind)
        .map((row) => ({ kind, lan: row.lan, endpoint: decrypt(row.secret, box.open) })),
    );
    const details = await enrich(services, request, imdb, type);
    return { available: !!(details.movie || details.series), ...details };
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
  if (entry.policy && provider.addonDisabled?.includes(entry.policy)) throw missing();
  if (entry.capability && provider.addonDisabled?.includes(entry.capability)) throw missing();
  const addonMedia = entry.headers
    ? { ...entry.headers, origin: new URL(entry.url).origin }
    : undefined;
  return { provider: { ...provider, addonMedia }, url: entry.url };
}
