import type { FastifyInstance, FastifyRequest } from "fastify";
import { type WebSocket, WebSocketServer } from "ws";
import { z } from "zod";
import type { Account } from "../core/media.ts";
import { portable, push, syncVersion, validRecord } from "../core/sync.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { incompatible } from "./client-versions.ts";
import { Failure } from "./failure.ts";
import { policy as effectivePolicy } from "./profiles.ts";
import { digest } from "./security.ts";
import { session } from "./sessions.ts";
import { registerSettings } from "./settings.ts";

type Auth = (req: FastifyRequest, admin?: boolean) => Promise<Account>;
type Head = { epoch: string; cursor: number };
async function head(q: Query, owner: number) {
  await q("INSERT INTO sync_state(owner) VALUES($1) ON CONFLICT DO NOTHING", [owner]);
  const [row] = await q<Head>("SELECT epoch,cursor FROM sync_state WHERE owner=$1 FOR UPDATE", [
    owner,
  ]);
  if (!row) throw new Failure(401, "Account unavailable");
  return row;
}
async function policy(q: Query, owner: number) {
  return Object.fromEntries(
    (
      await q<{ name: string; data: unknown }>("SELECT name,data FROM sync_policy WHERE owner=$1", [
        owner,
      ])
    ).map((r) => [r.name, r.data]),
  );
}
async function authorize(q: Query, owner: number, req: FastifyRequest) {
  const [account] = await q<{
    locked_theme: string | null;
    can_import: boolean;
    settings: boolean;
    id: number;
  }>(
    `SELECT p.locked_theme,x.sources AS can_import,x.settings,s.id FROM accounts a JOIN sessions s ON a.id=s.account JOIN profiles p ON p.id=s.profile JOIN profile_access x ON x.account=a.id AND x.profile=p.id WHERE p.id=$1 AND s.digest=$2 AND NOT disabled AND access_expires>now() AND expires>now() FOR UPDATE OF p,s,x`,
    [owner, session(req)],
  );
  if (!account) throw new Failure(401, "Sign in to continue");
  return account;
}
export function registerSync(
  app: FastifyInstance,
  db: Database,
  current: Auth,
  browserOrigin: (host: string) => string | undefined,
) {
  registerSettings(app, db, current);
  const sockets = new Map<WebSocket, { owner: number; access: string }>();
  const ws = new WebSocketServer({ noServer: true, maxPayload: 256 });
  app.server.on("upgrade", async (req, socket, buffer) => {
    socket.on("error", () => socket.destroy());
    const expected = browserOrigin(req.headers.host ?? "");
    if (
      incompatible(req.headers) ||
      req.url !== "/api/sync/events" ||
      !expected ||
      (req.headers.origin && req.headers.origin !== expected)
    )
      return socket.destroy();
    try {
      const access = digest(app.parseCookie(req.headers.cookie ?? "").nuvora ?? "");
      const [row] = await db.query<{ owner: number }>(
        "SELECT profile AS owner FROM sessions JOIN accounts ON accounts.id=account WHERE digest=$1 AND profile IS NOT NULL AND NOT disabled AND expires>now() AND access_expires>now()",
        [access],
      );
      if (!row) return socket.destroy();
      ws.handleUpgrade(req, socket, buffer, (client) => {
        sockets.set(client, { ...row, access });
        client.once("close", () => sockets.delete(client));
        client.on("error", () => client.terminate());
        client.send("sync");
      });
    } catch {
      socket.destroy();
    }
  });
  app.addHook("preClose", async () => {
    for (const socket of sockets.keys()) socket.terminate();
    ws.close();
  });
  async function signal(owner?: number) {
    const targets = Array.from(sockets).filter(
      ([, info]) => owner === undefined || info.owner === owner,
    );
    if (!targets.length) return;
    const valid = await db.query<{ digest: string; profile: number }>(
      "SELECT digest,profile FROM sessions WHERE digest=ANY($1::text[]) AND expires>now() AND access_expires>now()",
      [Array.from(new Set(targets.map(([, info]) => info.access)))],
    );
    const profiles = new Map(valid.map((row) => [row.digest, row.profile]));
    for (const [client, info] of targets) {
      if (profiles.get(info.access) !== info.owner) client.terminate();
      else if (client.readyState === 1) client.send("sync");
    }
  }
  // Only send invalidations. All content is pulled with fresh account and policy checks.
  app.addHook("onResponse", async (req, res) => {
    if (
      !sockets.size ||
      req.method === "GET" ||
      res.statusCode >= 300 ||
      /\/(playback|refresh|login|pairing|sync\/lease)(\/|$)/.test(req.url)
    )
      return;
    const [actor] = await db.query<{ account: number }>(
      "SELECT profile AS account FROM sessions WHERE digest=$1",
      [session(req)],
    );
    const global =
      /^\/api\/(admin|profiles|users|groups|settings\/defaults|appearance-templates|settings-templates|backups)/.test(
        req.url,
      );
    await signal(global ? undefined : actor?.account);
  });
  for (const route of ["snapshot", "changes"])
    app.get("/api/sync/" + route, async (req) => {
      const { id } = await current(req);
      const options = z
        .object({
          after: z.coerce.number().int().nonnegative().default(0),
          epoch: z.uuid().optional(),
        })
        .safeParse(req.query);
      if (!options.success) throw new Failure(400, "Invalid synchronization cursor");
      const { after, epoch } = options.data;
      return db.transaction(async (q) => {
        const account = await authorize(q, id, req);
        const state = await head(q, id);
        if ((route === "changes" && epoch !== state.epoch) || after > state.cursor)
          throw new Failure(409, "Reload snapshot");
        const records = await q<{ name: string; value: unknown; revision: number }>(
          "SELECT name,data AS value,revision FROM sync_records WHERE owner=$1 AND revision>$2 ORDER BY revision LIMIT 51",
          [id, after],
        );
        const more = records.length > 50;
        if (more) records.pop();
        await q("UPDATE sessions SET synced=now() WHERE id=$1", [account.id]);
        return {
          ...state,
          syncVersion,
          cursor: more ? records.at(-1)?.revision : state.cursor,
          records,
          more,
          ...(await effectivePolicy(q, id)),
        };
      });
    });
  app.post("/api/sync/push", { bodyLimit: 524288 }, async (req) => {
    const { id } = await current(req);
    const parsed = push.safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Invalid sync edit");
    const { epoch, edits, writer, sequence } = parsed.data;
    const fingerprint = writer ? digest(JSON.stringify(edits)) : undefined;
    return db.transaction(async (q) => {
      const account = await authorize(q, id, req);
      const state = await head(q, id);
      if (epoch !== state.epoch) throw new Failure(409, "Reload snapshot");
      // The profile and epoch locks serialize writers, including the first batch.
      if (writer) {
        const [last] = await q<{ sequence: number; fingerprint: string; results: unknown[] }>(
          "SELECT sequence,fingerprint,results FROM sync_writers WHERE owner=$1 AND epoch=$2 AND writer=$3",
          [id, epoch, writer],
        );
        if (last && last.sequence === sequence && last.fingerprint === fingerprint)
          return { results: last.results };
        if (sequence !== (last?.sequence ?? 0) + 1)
          throw new Failure(409, "Unexpected sync batch sequence");
      }
      if (edits.some((e) => !validRecord(e.name, e.value)))
        throw new Failure(writer ? 422 : 400, "Invalid sync edit");
      const { locks } = await effectivePolicy(q, id);
      const results = [];
      for (const edit of edits) {
        const { name, value, base } = edit;
        const [seen] = writer
          ? []
          : await q<{ result: unknown }>(
              "SELECT result FROM sync_receipts WHERE owner=$1 AND operation=$2",
              [id, edit.id],
            );
        if (seen) {
          results.push(seen.result);
          continue;
        }
        const [old] = await q<{ revision: number; deleted: boolean }>(
          "SELECT revision,data IS NULL AS deleted FROM sync_records WHERE owner=$1 AND name=$2",
          [id, name],
        );
        let status = "ok",
          revision = old?.revision ?? 0;
        if (
          (["providers", "vault"].includes(name) && !account.can_import) ||
          (!account.settings &&
            !/^(watch:|episode:|dismissed:|pick:|collection:|favorite:|progress:|providers$|vault$|refresh:)/.test(
              name,
            )) ||
          Object.hasOwn(locks, name) ||
          (name === "theme" && account.locked_theme)
        )
          status = "locked";
        else if (
          name.startsWith("refresh:") &&
          (!account.can_import ||
            !(
              await q("SELECT 1 FROM playlists WHERE id=$1 AND owner=$2", [
                Number(name.slice(8)),
                id,
              ])
            ).length)
        )
          status = "locked";
        else if (
          (old && edit.seed) ||
          (old?.deleted && base !== revision) ||
          ((name === "vault" ||
            name.startsWith("watch:") ||
            name.startsWith("episode:") ||
            name.startsWith("dismissed:") ||
            (value === null && name.startsWith("collection:"))) &&
            base !== revision)
        )
          status = "stale";
        else if (
          name.startsWith("pick:") &&
          !name.startsWith("pick:watchlist:") &&
          value !== null &&
          !(
            await q("SELECT 1 FROM sync_records WHERE owner=$1 AND name=$2 AND data IS NOT NULL", [
              id,
              "collection:" + name.split(":")[1],
            ])
          ).length
        )
          status = "stale";
        else if (name.startsWith("favorite:") || name.startsWith("progress:")) {
          const media = Number(name.split(":")[1]);
          if (name.startsWith("favorite:") && typeof value === "boolean") {
            if (
              !(
                await q(
                  "UPDATE media SET favorite=$1 WHERE id=$2 AND owner=$3 AND visible RETURNING id",
                  [value, media, id],
                )
              ).length
            )
              status = "stale";
          } else if (
            value &&
            typeof value === "object" &&
            !Array.isArray(value) &&
            (!value.watched || value.seconds === 0)
          ) {
            const [saved] = await q<{ revision: number }>(
              `UPDATE media SET seconds=$1,completed=$5,revision=revision+1,progress_updated=statement_timestamp()
 WHERE id=$2 AND owner=$3 AND revision=$4 AND visible AND EXISTS(
 SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist
 WHERE i.media=$2 AND p.owner=$3 AND p.enabled AND i.kind IN ('vod','episode')) RETURNING revision`,
              [value.seconds, media, id, value.revision, value.watched],
            );
            if (!saved) status = "stale";
            else revision = saved.revision;
          } else status = "stale";
        } else {
          if (name === "theme")
            await q("UPDATE profiles SET preferred_theme=$1 WHERE id=$2", [value, id]);
          if (value === null && name.startsWith("collection:")) {
            // The collection tombstone also tells existing clients to drop its members.
            await q("DELETE FROM sync_records WHERE owner=$1 AND name LIKE $2", [
              id,
              "pick:" + name.slice(11) + ":%",
            ]);
          }
          revision = ++state.cursor;
          await q(
            `INSERT INTO sync_records(owner,name,revision,data) VALUES($1,$2,$3,$4)
 ON CONFLICT(owner,name) DO UPDATE SET revision=excluded.revision,data=excluded.data`,
            [id, name, revision, value === null ? null : JSON.stringify(value)],
          );
        }
        const result = { id: edit.id, status, revision };
        if (!writer)
          await q("INSERT INTO sync_receipts(owner,operation,result) VALUES($1,$2,$3)", [
            id,
            edit.id,
            JSON.stringify(result),
          ]);
        results.push(result);
      }
      if (writer)
        await q(
          `INSERT INTO sync_writers(owner,epoch,writer,sequence,fingerprint,results) VALUES($1,$2,$3,$4,$5,$6)
         ON CONFLICT(owner,epoch,writer) DO UPDATE SET sequence=excluded.sequence,
         fingerprint=excluded.fingerprint,results=excluded.results`,
          [id, epoch, writer, sequence, fingerprint, JSON.stringify(results)],
        );
      await q("UPDATE sync_state SET cursor=$1 WHERE owner=$2", [state.cursor, id]);
      return { results };
    });
  });
  app.post("/api/sync/lease", async (req) => {
    const { id } = await current(req);
    const parsed = z
      .strictObject({
        playlist: z.int().positive(),
        kind: z.enum(["guide", "playlist"]),
        action: z.enum(["claim", "done", "release"]),
        hours: z.int().min(0).max(24),
        scheduled: z.int().nonnegative().max(253402300799).optional(),
      })
      .safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Invalid refresh request");
    const { playlist, kind, action, hours } = parsed.data;
    return db.transaction(async (q) => {
      const account = await authorize(q, id, req);
      if (
        !account.can_import ||
        !(await q("SELECT 1 FROM playlists WHERE id=$1 AND owner=$2 AND enabled", [playlist, id]))
          .length
      )
        throw new Failure(403, "Playlist unavailable");
      const args = [playlist, kind, account.id];
      if (action !== "claim") {
        await q(
          "UPDATE refresh_leases SET expires=NULL, holder=NULL, updated=CASE WHEN $4 THEN now() ELSE updated END WHERE playlist=$1 AND kind=$2 AND holder=$3",
          [...args, action === "done"],
        );
        return { granted: false };
      }
      const [granted] = await q(
        `INSERT INTO refresh_leases(playlist,kind,holder,expires) VALUES($1,$2,$3,now()+interval '20 minutes')
 ON CONFLICT(playlist,kind) DO UPDATE SET holder=$3,expires=excluded.expires
 WHERE (refresh_leases.expires IS NULL OR refresh_leases.expires<=now()) AND
 (refresh_leases.updated IS NULL OR (refresh_leases.updated<=now()-$4::integer*interval '1 hour'
   AND ($5::bigint IS NULL OR refresh_leases.updated<to_timestamp($5::bigint)))) RETURNING holder`,
        [...args, hours, parsed.data.scheduled ?? null],
      );
      const [last] = await q<{ updated: number | null }>(
        "SELECT floor(extract(epoch from updated))::integer AS updated FROM refresh_leases WHERE playlist=$1 AND kind=$2",
        [playlist, kind],
      );
      return { granted: !!granted, updated: last?.updated };
    });
  });

  app.get("/api/sync/devices", async (req) => {
    await current(req, true);
    return db.query(
      `SELECT s.id,a.username,s.device,s.name,s.synced,s.client,s.reported,s.reminder FROM sessions s JOIN accounts a ON a.id=s.account WHERE expires>now() ORDER BY synced DESC NULLS LAST LIMIT 200`,
    );
  });
  app.get("/api/users/:id/sync", async (req) => {
    await current(req, true);
    return { locks: await policy(db.query, Number((req.params as { id: string }).id)) };
  });
  app.put("/api/users/:id/sync", async (req) => {
    const actor = await current(req, true);
    const id = Number((req.params as { id: string }).id);
    const data = z.strictObject({ name: z.string(), value: z.json() }).safeParse(req.body);
    if (
      !data.success ||
      !Number.isSafeInteger(id) ||
      !Object.hasOwn(portable, data.data.name) ||
      data.data.name === "theme" ||
      !validRecord(data.data.name, data.data.value)
    )
      throw new Failure(400, "Invalid policy");
    const { name, value } = data.data;
    return db.transaction(async (q) => {
      if (!(await q("SELECT 1 FROM accounts WHERE id=$1 AND NOT admin FOR UPDATE", [id])).length)
        throw new Failure(404, "User not found");
      if (value === null) await q("DELETE FROM sync_policy WHERE owner=$1 AND name=$2", [id, name]);
      else
        await q(
          "INSERT INTO sync_policy VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data",
          [id, name, JSON.stringify(value)],
        );
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,'sync_policy',$2)", [
        actor.id,
        id,
      ]);
      return { locks: await policy(q, id) };
    });
  });
}
