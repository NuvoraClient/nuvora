import { Readable } from "node:stream";
import type { FastifyInstance } from "fastify";
import { z } from "zod";
import {
  type Connection,
  cloudFiles,
  connection,
  endpoint,
  endpointProblem,
  isIndexed,
  isMetadata,
  proxyOnly,
} from "../core/connections.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { xmltv } from "../packages/iptv/xmltv.ts";
import { cloud } from "../packages/providers/cloud.ts";
import { feed, feedUrl, libraryFeed, testFeed } from "../packages/providers/feeds.ts";
import { mediaLogin } from "../packages/providers/media-login.ts";
import { testMetadata } from "../packages/providers/metadata.ts";
import { portalSession } from "../packages/providers/stalker.ts";
import {
  type ProviderJson,
  providerAddress,
  providerJson,
} from "../packages/providers/transport.ts";
import { Failure } from "./failure.ts";
import { publishGuide } from "./guide.ts";
import { ingest, retainActivity } from "./library.ts";
import { change } from "./playlists.ts";
import { plexEndpoint, registerPlex } from "./plex.ts";
import { type Auth, audit, lockAssignments } from "./profiles.ts";
import { matches, token, type vault } from "./security.ts";

const idOf = (params: unknown) => {
  const v = z.object({ id: z.coerce.number().int().positive() }).safeParse(params);
  if (!v.success) throw new Failure(400, "Invalid connection");
  return v.data.id;
};
type Vault = ReturnType<typeof vault>;
type Stored = Omit<Connection, "endpoint"> & { secret: string };
const fields = `c.id,c.label,c.kind,c.mode,c.all_profiles AS "allProfiles",c.capacity,c.revision,c.owner,c.lan,c.expose,c.hours,c.guide_hours AS "guideHours",c.refreshed,c.guided,c.last_error AS "lastError"`;
const list = `SELECT ${fields},ARRAY(SELECT profile FROM profile_connections WHERE connection=c.id ORDER BY profile) AS profiles`;
const unavailable = () => new Failure(404, "Connection unavailable");

export function decrypt(secret: string, open: Vault["open"]) {
  return endpoint.parse(JSON.parse(open(secret)));
}
async function load(q: Query, id: number, open: Vault["open"]) {
  const [row] = await q<Stored & { identity: string }>(
    list + ",c.identity,c.secret FROM connections c WHERE c.id=$1",
    [id],
  );
  if (!row) throw unavailable();
  return { ...row, endpoint: decrypt(row.secret, open) };
}

export async function refreshConnection(
  db: Database,
  box: Vault,
  id: number,
  force = true,
  request: ProviderJson = providerJson,
) {
  const [claim] = await db.query<{ revision: number; playlist: boolean; guide: boolean }>(
    `UPDATE connections SET lease=now()+interval '30 minutes',last_error=null
 WHERE id=$1 AND (lease IS NULL OR lease<now() OR ($2 AND last_error IS NOT NULL)) RETURNING revision,
 (hours>0 AND (refreshed IS NULL OR refreshed+hours*interval '1 hour'<=now())) AS playlist,
 (guide_hours>0 AND (guided IS NULL OR guided+guide_hours*interval '1 hour'<=now())) AS guide`,
    [id, force],
  );
  if (!claim) throw new Failure(409, "Refresh already running");
  try {
    const service = await load(db.query, id, box.open);
    const url = feedUrl(service, true);
    if (!service.profiles.length) throw new Failure(409, "Assign a profile first");
    let channels: Buffer[] | undefined;
    let files: import("../core/media.ts").Source[] | undefined;
    for (const owner of service.profiles) {
      const row = async () =>
        (
          await db.query<{ id: number; revision: number }>(
            "SELECT id,revision FROM playlists WHERE owner=$1 AND connection=$2",
            [owner, id],
          )
        )[0];
      let previous = await row();
      const initial = !previous;
      if (force || claim.playlist || initial) {
        const upload = token();
        await db.query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)", [owner, upload]);
        try {
          if (service.kind === "stalker" && !channels) {
            const session = await portalSession(service, AbortSignal.timeout(60000));
            channels = await session.playlist(service.identity);
          }
          if (cloudFiles(service.kind) && !files)
            files = await cloud(service, request, AbortSignal.timeout(600000)).list();
          await ingest(
            db,
            owner,
            files ? { files } : channels ? Readable.from(channels) : libraryFeed(service),
            box.seal,
            upload,
            !!channels,
            15,
            id,
          );
          await change(
            db,
            owner,
            previous?.id,
            previous ? { revision: previous.revision, upload } : { name: service.label, upload },
            id,
          );
          previous = await row();
        } finally {
          await db.query("DELETE FROM playlist_uploads WHERE token=$1", [upload]);
        }
      }
      if (previous && url && (force || claim.guide || initial))
        await publishGuide(
          db,
          owner,
          previous.id,
          previous.revision,
          xmltv(feed(service, url)),
          box.seal,
        );
    }
    await db.query(
      `UPDATE connections SET lease=null,last_error=null,refreshed=CASE WHEN $2 THEN now() ELSE refreshed END,
 guided=CASE WHEN $3 THEN now() ELSE guided END WHERE id=$1`,
      [id, force || claim.playlist, force || claim.guide],
    );
    return { ok: true };
  } catch (error) {
    await db.query(
      "UPDATE connections SET lease=now()+interval '5 minutes',last_error='Refresh failed' WHERE id=$1",
      [id],
    );
    if (error instanceof Failure) throw error;
    throw new Failure(502, "Refresh failed. Check credentials, endpoint and network access.");
  }
}
export function registerConnections(
  app: FastifyInstance,
  db: Database,
  auth: Auth,
  scoped: Auth,
  box: Vault,
  request: ProviderJson,
) {
  app.get("/api/admin/connections", async (req) => {
    await auth(req, true);
    return db.query(list + " FROM connections c ORDER BY c.id");
  });
  app.get("/api/connections", async (req) => {
    const user = await scoped(req);
    return {
      items: await db.query(
        'SELECT c.id,c.label,c.kind,c.mode,c.all_profiles AS "allProfiles",c.revision,c.owner IS NOT NULL AS personal,c.hours,c.guide_hours AS "guideHours",c.capacity,x.enabled,c.last_error AS error FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.profile=$1 ORDER BY c.id',
        [user.id],
      ),
    };
  });
  for (const admin of [true, false]) {
    const base = admin ? "/api/admin/connections" : "/api/connections";
    registerPlex(app, base, admin ? auth : scoped, admin, box, request);
    for (const edit of [false, true])
      app.route({
        method: edit ? "PUT" : "POST",
        url: base + (edit ? "/:id" : ""),
        bodyLimit: 32768,
        handler: async (req) => {
          const user = admin ? await auth(req, true) : await scoped(req);
          const parsed = connection
            .extend({ plexSelection: z.string().min(1).max(8192).optional() })
            .safeParse(req.body);
          if (!parsed.success)
            throw new Failure(400, "Check the name, address and routing options");
          const v = parsed.data;
          if (
            !admin &&
            (!user.canImport ||
              v.lan ||
              v.expose ||
              v.allProfiles ||
              v.profiles.length ||
              v.mode !== "full")
          )
            throw new Failure(403, "Profile-only connections require full proxy");
          if (proxyOnly(v.kind) && v.mode !== "full")
            throw new Failure(400, "This provider requires Full proxy");
          if (v.mode !== "full" && !v.expose)
            throw new Failure(400, "Approve direct credential exposure first");
          const id = edit ? idOf(req.params) : null;
          if (v.plexSelection) {
            if (v.kind !== "plex" || v.endpoint)
              throw new Failure(400, "Choose one Plex sign-in method");
            v.endpoint = plexEndpoint(box, v.plexSelection, req, admin, user.id);
          }
          if ((v.kind === "jellyfin" || v.kind === "emby") && v.endpoint) {
            const input = v.endpoint;
            const issue = endpointProblem(v.kind, input, v.mode);
            if (issue) throw new Failure(400, issue);
            if (input.key)
              v.endpoint = { url: input.url, username: input.username, key: input.key };
            else {
              if (
                id &&
                !(
                  await db.query(
                    "SELECT id FROM connections WHERE id=$1 AND kind=$2 AND revision=$3 AND ($4 OR owner=$5)",
                    [id, v.kind, v.revision, admin, user.id],
                  )
                ).length
              )
                throw unavailable();
              try {
                providerAddress(input.url, { ...v, endpoint: input });
                v.endpoint = await mediaLogin(request, {
                  kind: v.kind,
                  lan: v.lan,
                  endpoint: input,
                });
              } catch {
                throw new Failure(
                  400,
                  "Could not sign in. Check the server address, username, password and network access.",
                );
              }
              const fresh = admin ? await auth(req, true) : await scoped(req);
              if (fresh.id !== user.id || (!admin && !fresh.canImport)) throw unavailable();
            }
          }
          return db.transaction(async (q) => {
            await lockAssignments(q);
            const [old] = id
              ? await q<Stored>(
                  "SELECT * FROM connections WHERE id=$1 AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE",
                  [id],
                )
              : [];
            if (id && (!old || (!admin && old.owner !== user.id))) throw unavailable();
            if (old && (v.revision !== old.revision || v.kind !== old.kind))
              throw new Failure(409, "Reload connection before editing");
            const data = v.endpoint ?? (old ? decrypt(old.secret, box.open) : undefined);
            if (!data) throw new Failure(400, "Enter a provider address");
            const problem = endpointProblem(v.kind, data, v.mode);
            if (problem) throw new Failure(400, problem);
            try {
              providerAddress(data.url, { ...v, endpoint: data });
              if (data.guide) providerAddress(data.guide, { ...v, endpoint: data });
            } catch {
              throw new Failure(400, "Use HTTPS or approve a specific local service");
            }
            const owner = old?.owner ?? (admin ? null : user.id);
            if (v.allProfiles && owner !== null)
              throw new Failure(400, "Profile-only connections cannot be shared");
            const selected = owner !== null ? [owner] : Array.from(new Set(v.profiles));
            const profiles = (
              await q<{ id: number }>(
                "SELECT id FROM profiles WHERE $1 OR id=ANY($2::int[]) ORDER BY id",
                [v.allProfiles, selected],
              )
            ).map((row) => row.id);
            if (!v.allProfiles && profiles.length !== selected.length)
              throw new Failure(400, "Unknown profile");
            const args = [
              v.label,
              v.kind,
              box.seal(JSON.stringify(data)),
              v.mode,
              v.mode !== "full" && v.expose,
              v.lan,
              v.kind === "stalker" ? 1 : isMetadata(v.kind) ? null : v.capacity,
              owner,
              isIndexed(v.kind) ? v.hours : 0,
              data.guide || v.kind === "xtream" ? v.guideHours : 0,
              v.allProfiles,
            ];
            const [saved] = await q<{ id: number; revision: number }>(
              id
                ? "UPDATE connections SET label=$1,kind=$2,secret=$3,mode=$4,expose=$5,lan=$6,capacity=$7,owner=$8,hours=$9,guide_hours=$10,all_profiles=$11,revision=revision+1,refreshed=null,guided=null,lease=null,last_error=null WHERE id=$12 RETURNING id,revision"
                : "INSERT INTO connections(label,kind,secret,mode,expose,lan,capacity,owner,hours,guide_hours,all_profiles) VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11) RETURNING id,revision",
              id ? [...args, id] : args,
            );
            if (!saved) throw unavailable();
            await q("DELETE FROM playbacks WHERE connection=$1", [saved.id]);
            await detach(q, saved.id, profiles);
            await q(
              "DELETE FROM profile_connections WHERE connection=$1 AND NOT(profile=ANY($2::int[]))",
              [saved.id, profiles],
            );
            await q(
              "INSERT INTO profile_connections(profile,connection) SELECT unnest($1::int[]), $2 ON CONFLICT DO NOTHING",
              [profiles, saved.id],
            );
            await updateVisibility(q, saved.id);
            await audit(q, user.userId ?? user.id, "connection_changed", saved.id);
            return saved;
          });
        },
      });
    app.post(base + "/:id/test", async (req) => {
      const user = admin ? await auth(req, true) : await scoped(req),
        id = idOf(req.params);
      if (
        !admin &&
        !(
          await db.query("SELECT 1 FROM profile_connections WHERE connection=$1 AND profile=$2", [
            id,
            user.id,
          ])
        ).length
      )
        throw unavailable();
      const service = await load(db.query, id, box.open);
      try {
        const signal = AbortSignal.timeout(20000);
        if (service.kind === "stalker") await portalSession(service, signal);
        else if (cloudFiles(service.kind)) await cloud(service, request, signal).test();
        else if (isMetadata(service.kind)) await testMetadata(service, request, signal);
        else await testFeed(service, signal);
        return { reachable: true };
      } catch {
        throw new Failure(
          502,
          service.kind === "stalker"
            ? "Portal verification failed. Check the endpoint, server registration and provider access."
            : "Provider check failed. Check the address, credentials and server network access.",
        );
      }
    });
  }
  app.put("/api/connections/:id/enabled", async (req) => {
    const user = await scoped(req),
      id = idOf(req.params);
    if (!user.canEdit) throw new Failure(403, "Profile settings are locked");
    const parsed = z.object({ enabled: z.boolean() }).safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Choose visibility");
    return db.transaction(async (q) => {
      if (
        !(
          await q(
            "UPDATE profile_connections SET enabled=$3 WHERE profile=$1 AND connection=$2 RETURNING 1",
            [user.id, id, parsed.data.enabled],
          )
        ).length
      )
        throw unavailable();
      await updateVisibility(q, id);
      if (!parsed.data.enabled)
        await q(
          "DELETE FROM playbacks WHERE connection=$1 AND device IN(SELECT id FROM sessions WHERE profile=$2)",
          [id, user.id],
        );
      return parsed.data;
    });
  });
  app.post(
    "/api/admin/connections/:id/reveal",
    { config: { rateLimit: { max: 5, timeWindow: "1 minute" } } },
    async (req) => {
      const actor = await auth(req, true),
        id = idOf(req.params);
      const [owner] = await db.query<{ password: string }>(
        "SELECT password FROM accounts WHERE id=$1 AND admin",
        [actor.id],
      );
      const data = z.object({ password: z.string().max(256) }).safeParse(req.body);
      if (!data.success || !owner || !(await matches(data.data.password, owner.password)))
        throw new Failure(403, "Confirm administrator password");
      const service = await load(db.query, id, box.open);
      await audit(db.query, actor.id, "connection_reveal", id);
      return service.endpoint;
    },
  );
  app.post("/api/admin/connections/:id/refresh", async (req) => {
    await auth(req, true);
    return refreshConnection(db, box, idOf(req.params), true, request);
  });
  for (const admin of [true, false]) {
    app.delete((admin ? "/api/admin/connections/" : "/api/connections/") + ":id", async (req) => {
      const actor = admin ? await auth(req, true) : await scoped(req);
      const id = idOf(req.params);
      if (!admin && !actor.canImport) throw unavailable();
      const { revision } = parseRevision(req.query);
      return db.transaction(async (q) => {
        const [row] = await q<{ owner: number | null }>(
          "SELECT owner FROM connections WHERE id=$1 AND revision=$2 AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE",
          [id, revision],
        );
        if (!row || (!admin && row.owner !== actor.id)) throw unavailable();
        await q("DELETE FROM playbacks WHERE connection=$1", [id]);
        await detach(q, id, []);
        await q("DELETE FROM connections WHERE id=$1", [id]);
        await audit(q, actor.userId ?? actor.id, "connection_removed", id);
        return { removed: true };
      });
    });
  }
  async function schedule() {
    const rows = await db.query<{
      id: number;
    }>(`SELECT id FROM connections WHERE kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','debrid','alldebrid','premiumize','torbox')
 AND EXISTS(SELECT 1 FROM profile_connections WHERE connection=connections.id)
 AND (lease IS NULL OR lease<now()) AND ((hours>0 AND (refreshed IS NULL OR refreshed+hours*interval '1 hour'<=now()))
 OR (guide_hours>0 AND (guided IS NULL OR guided+guide_hours*interval '1 hour'<=now()))
 OR (all_profiles AND (refreshed IS NOT NULL OR hours>0 OR guide_hours>0) AND EXISTS(
   SELECT 1 FROM profile_connections x WHERE x.connection=connections.id AND NOT EXISTS(
     SELECT 1 FROM playlists p WHERE p.owner=x.profile AND p.connection=x.connection
   )
 ))) ORDER BY id`);
    for (const row of rows)
      await refreshConnection(db, box, row.id, false, request).catch(() => {});
  }
  const timer = setInterval(() => schedule().catch(() => {}), 60000);
  timer.unref();
  app.addHook("onReady", async () => {
    void schedule().catch(() => {});
  });
  app.addHook("onClose", async () => clearInterval(timer));
}

function parseRevision(value: unknown) {
  const revision = z.object({ revision: z.coerce.number().int().positive() }).safeParse(value);
  if (!revision.success) throw new Failure(400, "Review the connection before deleting it");
  return revision.data;
}
// Managed media fingerprints include the connection id. Remove only orphaned rows.
async function detach(q: Query, id: number, keep: number[]) {
  const removed = await q<{ id: number }>(
    "SELECT id FROM playlists WHERE connection=$1 AND NOT(owner=ANY($2::int[])) FOR UPDATE",
    [id, keep],
  );
  if (!removed.length) return;
  const ids = removed.map((row) => row.id);
  const old = await q<{ media: number }>(
    "SELECT i.media FROM playlist_items i JOIN media m ON m.id=i.media WHERE i.playlist=ANY($1::int[]) AND (m.favorite OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL) FOR UPDATE OF m",
    [ids],
  );
  await retainActivity(
    q,
    old.map((r) => r.media),
  );
  await q(
    `DELETE FROM media m WHERE m.id IN(SELECT media FROM playlist_items WHERE playlist=ANY($1::int[]))
    AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.media=m.id AND NOT(i.playlist=ANY($1::int[])))`,
    [ids],
  );
  await q("DELETE FROM playlists WHERE id=ANY($1::int[])", [ids]);
}
async function updateVisibility(q: Query, id: number) {
  await q(
    "UPDATE playlists p SET enabled=x.enabled FROM profile_connections x WHERE p.connection=$1 AND x.connection=p.connection AND x.profile=p.owner",
    [id],
  );
  await q(
    `UPDATE media m SET visible=EXISTS(SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist WHERE i.media=m.id AND p.enabled)
 WHERE m.id IN (SELECT i.media FROM playlist_items i JOIN playlists p ON p.id=i.playlist WHERE p.connection=$1)`,
    [id],
  );
}
