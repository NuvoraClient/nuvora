import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import type { Account } from "../core/media.ts";
import { portable, validRecord } from "../core/sync.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { digest, hash, matches } from "./security.ts";
import { session } from "./sessions.ts";

export type Auth = (req: FastifyRequest, admin?: boolean) => Promise<Account>;
const number = z.int().positive();
const pin = z.string().regex(/^\d{4,6}$/);
const profile = z.strictObject({
  name: z.string().trim().min(1).max(48),
  avatar: z.enum(["violet", "sky", "rose", "amber", "mint", "blue"]).default("violet"),
  pin: pin.nullable().optional(),
  group: number.nullable().optional(),
});
const path = z.object({ id: z.coerce.number().int().positive() });
function parse<T>(schema: z.ZodType<T>, raw: unknown) {
  const result = schema.safeParse(raw);
  if (!result.success) throw new Failure(400, "Review profile details and permissions");
  return result.data;
}
// Serialize profile creation with changes to the set of connections assigned to everyone.
export async function lockAssignments(q: Query) {
  await q("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE");
}
export async function inheritConnections(q: Query, profile: number) {
  await q(
    `INSERT INTO profile_connections(profile,connection)
    SELECT $1,id FROM connections WHERE all_profiles ON CONFLICT DO NOTHING`,
    [profile],
  );
}
export async function provision(
  q: Query,
  user: Account,
  options: { name?: string; settings?: boolean; sources?: boolean; record?: boolean } = {},
  pinHash: string | null = null,
) {
  await lockAssignments(q);
  const [created] = await q(
    "INSERT INTO profiles(id,name,created_for,pin) VALUES($1::integer,CASE WHEN $3::boolean AND EXISTS(SELECT 1 FROM profiles WHERE lower(name)=lower($2)) THEN left($2,36)||' · '||($1::integer)::text ELSE $2 END,$1,$4) ON CONFLICT DO NOTHING RETURNING id",
    [user.id, options.name ?? user.username, !options.name, pinHash],
  );
  if (!created) throw new Failure(409, "Choose a different profile name");
  await q(
    "INSERT INTO profile_access(account,profile,settings,sources,can_record) VALUES($1,$1,$2,$3,$4)",
    [user.id, options.settings ?? true, options.sources ?? true, options.record ?? user.canRecord],
  );
  await inheritConnections(q, user.id);
}
export async function profileInfo(db: Database, user: Account, access: string) {
  const [active] = await db.query<{
    profileId: number | null;
    profileName?: string;
    canEdit: boolean;
    canImport: boolean;
    canRecord: boolean;
    profileCount: number;
    groupId: number | null;
    preferredTheme: Account["theme"] | null;
    lockedTheme: Account["theme"] | null;
    groupTheme: Account["theme"] | null;
  }>(
    `SELECT p.id AS "profileId",p.name AS "profileName",coalesce(x.settings,false) AS "canEdit",
 coalesce(x.can_record,false) AS "canRecord",coalesce(x.sources,false) AS "canImport",p.appearance_group AS "groupId",p.preferred_theme AS "preferredTheme",
 coalesce(v.enforced->>'theme',l.data#>>'{}',p.locked_theme,g.enforced->>'theme') AS "lockedTheme",coalesce(g.preferences->>'theme',g.theme,v.preferences->>'theme') AS "groupTheme" ,
 (SELECT count(*)::int FROM profile_access WHERE account=s.account) AS "profileCount"
 FROM sessions s CROSS JOIN server_settings v LEFT JOIN profile_access x ON x.account=s.account AND x.profile=s.profile
 LEFT JOIN profiles p ON p.id=x.profile LEFT JOIN appearance_groups g ON g.id=p.appearance_group
 LEFT JOIN sync_policy l ON l.owner=p.id AND l.name='theme' WHERE s.digest=$1 AND s.account=$2`,
    [access, user.id],
  );
  if (!active) throw new Failure(401, "Sign in to continue");
  return {
    ...user,
    ...active,
    theme: active.lockedTheme ?? active.preferredTheme ?? active.groupTheme ?? user.defaultTheme,
  };
}

export async function release(q: Query, profile: number, account: number | null = null) {
  const args = [profile, account];
  await q(
    "DELETE FROM playbacks WHERE device IN (SELECT id FROM sessions WHERE profile=$1 AND ($2::integer IS NULL OR account=$2) FOR UPDATE)",
    args,
  );
  await q(
    "UPDATE sessions SET profile=null WHERE profile=$1 AND ($2::integer IS NULL OR account=$2)",
    args,
  );
}
export async function audit(
  q: Query,
  actor: number,
  action: string,
  resource: number | null,
  subject = actor,
) {
  await q("INSERT INTO audit(actor,action,resource,subject) VALUES($1,$2,$3,$4)", [
    actor,
    action,
    resource,
    subject,
  ]);
}
export async function policy(q: Query, id: number) {
  const [row] = await q<{ locks: Record<string, unknown>; defaults: Record<string, unknown> }>(
    `SELECT v.preferences || coalesce(g.preferences,'{}') AS defaults,
 coalesce(g.enforced,'{}') || coalesce((SELECT jsonb_object_agg(name,data) FROM sync_policy WHERE owner=p.id),'{}') || v.enforced AS locks
 FROM profiles p CROSS JOIN server_settings v LEFT JOIN appearance_groups g ON g.id=p.appearance_group WHERE p.id=$1`,
    [id],
  );
  if (!row) throw new Failure(404, "Unknown profile");
  return row;
}
export function registerProfiles(app: FastifyInstance, db: Database, auth: Auth) {
  app.get("/api/profiles", async (req) => {
    const user = await auth(req);
    return db.query(
      `SELECT p.id,p.name,p.avatar,p.pin IS NOT NULL AS protected,x.settings,x.sources FROM profile_access x JOIN profiles p ON x.profile=p.id WHERE x.account=$1 ORDER BY p.id`,
      [user.id],
    );
  });
  app.post(
    "/api/profiles/:id/unlock",
    { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (req) => {
      const user = await auth(req),
        { id } = parse(path, req.params);
      const data = parse(z.strictObject({ pin: pin.optional() }), req.body ?? {});
      const [entry] = await db.query<{ pin: string | null }>(
        "SELECT p.pin FROM profiles p JOIN profile_access x ON x.profile=p.id WHERE p.id=$1 AND x.account=$2",
        [id, user.id],
      );
      if (!entry || (entry.pin !== null && !(await matches(data.pin ?? "", entry.pin))))
        throw new Failure(403, "Profile unavailable or incorrect PIN");
      await db.transaction(async (q) => {
        const [device] = await q<{ id: number }>(
          `SELECT s.id FROM sessions s JOIN profile_access x ON x.account=s.account JOIN profiles p ON p.id=x.profile
 WHERE s.digest=$1 AND s.account=$2 AND p.id=$3 AND p.pin IS NOT DISTINCT FROM $4 AND s.access_expires>now() FOR UPDATE OF p,x,s`,
          [session(req), user.id, id, entry.pin],
        );
        if (!device) throw new Failure(403, "Profile changed");
        await q("DELETE FROM playbacks WHERE device=$1", [device.id]);
        await q("UPDATE sessions SET profile=$1 WHERE id=$2", [id, device.id]);
      });
      return auth(req);
    },
  );
  app.post("/api/profiles/lock", async (req) => {
    await auth(req);
    await db.transaction(async (q) => {
      const [row] = await q<{ id: number }>(
        "UPDATE sessions SET profile=NULL WHERE digest=$1 RETURNING id",
        [session(req)],
      );
      if (row) await q("DELETE FROM playbacks WHERE device=$1", [row.id]);
    });
    return { locked: true };
  });
  app.get("/api/admin/profiles", async (req) => {
    await auth(req, true);
    return db.query(`SELECT p.id,p.name,p.avatar,p.revision,p.appearance_group AS "group",p.pin IS NOT NULL AS protected,
 coalesce((SELECT json_agg(json_build_object('account',x.account,'settings',x.settings,'sources',x.sources,'record',x.can_record) ORDER BY account) FROM profile_access x WHERE profile=p.id),'[]') AS access FROM profiles p ORDER BY id`);
  });
  app.post("/api/admin/profiles", async (req) => {
    const actor = await auth(req, true),
      v = parse(profile, req.body);
    const secret = v.pin ? await hash(v.pin) : null;
    return db.transaction(async (q) => {
      await lockAssignments(q);
      const [row] = await q<{ id: number }>(
        "INSERT INTO profiles(name,avatar,pin,appearance_group) VALUES($1,$2,$3,$4) ON CONFLICT DO NOTHING RETURNING id,name,avatar,revision",
        [v.name, v.avatar, secret, v.group ?? null],
      );
      if (!row) throw new Failure(409, "Choose a different profile name");
      await inheritConnections(q, row.id);
      await audit(q, actor.id, "profile_created", row.id);
      return row;
    });
  });
  app.delete("/api/admin/profiles/:id", async (req) => {
    const actor = await auth(req, true);
    const { id } = parse(path, req.params);
    const { revision } = parse(
      z.strictObject({ revision: z.coerce.number().int().positive() }),
      req.query,
    );
    return db.transaction(async (q) => {
      await lockAssignments(q);
      const [row] = await q<{ revision: number }>(
        "SELECT revision FROM profiles WHERE id=$1 FOR UPDATE",
        [id],
      );
      if (!row) throw new Failure(404, "Profile unavailable");
      if (row.revision !== revision)
        throw new Failure(409, "The profile changed. Review it before deleting.");
      await release(q, id);
      // The playlist foreign key restricts deleting its connection, including profile-owned sources.
      await q("DELETE FROM playlists WHERE owner=$1 AND connection IS NOT NULL", [id]);
      await q("DELETE FROM profiles WHERE id=$1", [id]);
      await audit(q, actor.id, "profile_removed", id);
      return { removed: true };
    });
  });
  app.put("/api/admin/profiles/:id", async (req) => {
    const actor = await auth(req, true),
      { id } = parse(path, req.params);
    const v = parse(profile.extend({ revision: number }), req.body);
    const secret = v.pin ? await hash(v.pin) : null;
    return db.transaction(async (q) => {
      const [row] = await q(
        `UPDATE profiles SET name=$2,avatar=$3,pin=CASE WHEN $4 THEN $5 ELSE pin END,
 appearance_group=CASE WHEN $6 THEN $7 ELSE appearance_group END,revision=revision+1 WHERE id=$1 AND revision=$8 RETURNING revision`,
        [
          id,
          v.name,
          v.avatar,
          v.pin !== undefined,
          secret,
          v.group !== undefined,
          v.group ?? null,
          v.revision,
        ],
      );
      if (!row) throw new Failure(409, "Reload profile");
      if (v.pin !== undefined) await release(q, id);
      await audit(q, actor.id, "profile_changed", id);
      return row;
    });
  });
  app.put("/api/admin/profiles/:id/access", async (req) => {
    const actor = await auth(req, true),
      { id } = parse(path, req.params);
    const v = parse(
      z.strictObject({
        account: number,
        watch: z.boolean(),
        settings: z.boolean(),
        sources: z.boolean(),
        record: z.boolean().optional(),
        revision: number,
      }),
      req.body,
    );
    return db.transaction(async (q) => {
      const [row] = await q(
        "UPDATE profiles SET revision=revision+1 WHERE id=$1 AND revision=$2 AND EXISTS(SELECT 1 FROM accounts WHERE id=$3) RETURNING revision",
        [id, v.revision, v.account],
      );
      if (!row) throw new Failure(409, "Reload profiles and users");
      await q(
        "UPDATE accounts SET can_import=$1,can_record=coalesce($3,can_record) WHERE id=$2 AND EXISTS(SELECT 1 FROM profiles WHERE id=$4 AND created_for=$2)",
        [v.watch && v.sources, v.account, v.watch ? (v.record ?? null) : false, id],
      );
      if (v.watch)
        await q(
          "INSERT INTO profile_access(account,profile,settings,sources,can_record) VALUES($1,$2,$3,$4,coalesce($5,false)) ON CONFLICT(account,profile) DO UPDATE SET settings=$3,sources=$4,can_record=coalesce($5,profile_access.can_record)",
          [v.account, id, v.settings, v.sources, v.record ?? null],
        );
      else await q("DELETE FROM profile_access WHERE account=$1 AND profile=$2", [v.account, id]);
      await release(q, id, v.account);
      await audit(q, actor.id, "profile_access", id, v.account);
      return row;
    });
  });
  app.get("/api/admin/profiles/:id/options", async (req) => {
    await auth(req, true);
    const { id } = parse(path, req.params);
    const { q, playlist } = parse(
      z.object({
        q: z.string().max(128).default(""),
        playlist: z.coerce.number().int().positive().optional(),
      }),
      req.query,
    );
    const playlists = await db.query<{
      id: number;
      name: string;
      handle: string;
      kind: string | null;
    }>(
      "SELECT p.id,p.name,coalesce(c.identity,p.handle)::text AS handle,c.kind FROM playlists p LEFT JOIN connections c ON c.id=p.connection WHERE p.owner=$1 AND p.enabled ORDER BY p.id",
      [id],
    );
    const channels = await db.query<{ id: number; title: string; name: string; playlist: number }>(
      `SELECT m.id,m.title,p.name,p.id AS playlist FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
    WHERE m.owner=$1 AND m.visible AND p.enabled AND i.kind='live' AND ($2::int IS NULL OR p.id=$2) AND strpos(lower(m.title),lower($3))>0 ORDER BY m.id,p.id LIMIT 50`,
      [id, playlist ?? null, q],
    );
    const direct = await db.query<{ name: string; kind: string; identity: string }>(
      `SELECT c.label AS name,c.kind,c.identity FROM connections c JOIN profile_connections x ON x.connection=c.id
        WHERE x.profile=$1 AND x.enabled AND c.mode='direct' AND c.expose AND c.kind IN ('addon','plex','jellyfin','emby') ORDER BY c.id`,
      [id],
    );
    return {
      direct: direct.map(({ identity, ...p }) => ({ ...p, ref: digest(identity) })),
      playlists: playlists.map(({ handle, ...p }) => ({ ...p, ref: digest(handle) })),
      channels: channels.map((c) => ({ ...c, identity: digest(c.title) })),
    };
  });
  app.get("/api/admin/profiles/:id/settings", async (req) => {
    await auth(req, true);
    const { id } = parse(path, req.params);
    const rows = await db.query<{ name: string; data: unknown }>(
      `SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL AND name=ANY($2::text[]) AND name<>'theme'
       UNION ALL SELECT 'theme',to_jsonb(preferred_theme) FROM profiles WHERE id=$1 AND preferred_theme IS NOT NULL`,
      [id, Object.keys(portable)],
    );
    const effective = await policy(db.query, id);
    // Include existing appearance overrides when reviewing a profile provisioned by an older Dashboard.
    const [theme] = await db.query<{ base: string; enforced: string | null }>(
      `
      SELECT coalesce(g.preferences->>'theme',g.theme,v.preferences->>'theme',v.default_theme,'dark') AS base,
             coalesce(v.enforced->>'theme',l.data#>>'{}',p.locked_theme,g.enforced->>'theme') AS enforced
      FROM profiles p CROSS JOIN server_settings v LEFT JOIN appearance_groups g ON g.id=p.appearance_group
      LEFT JOIN sync_policy l ON l.owner=p.id AND l.name='theme' WHERE p.id=$1`,
      [id],
    );
    if (theme) {
      effective.defaults.theme = theme.base;
      if (theme.enforced) effective.locks.theme = theme.enforced;
    }
    return {
      ...effective,
      values: Object.fromEntries(rows.map((r) => [r.name, r.data])),
    };
  });
  app.put("/api/admin/settings", { bodyLimit: 262144 }, async (req) => {
    const actor = await auth(req, true);
    const v = parse(
      z.strictObject({
        profile: number.optional(),
        group: number.optional(),
        mode: z.enum(["lock", "default", "value"]),
        name: z.string(),
        value: z.json(),
      }),
      req.body,
    );
    if (
      (v.profile && v.group) ||
      !Object.hasOwn(portable, v.name) ||
      !validRecord(v.name, v.value) ||
      (v.mode === "value" && !v.profile) ||
      (v.profile && v.mode === "default")
    )
      throw new Failure(400, "Invalid setting");
    return db.transaction(async (q) => {
      const { name, value, profile: id } = v;
      if (id) {
        if (!(await q("SELECT id FROM profiles WHERE id=$1 FOR UPDATE", [id])).length)
          throw new Failure(404, "Unknown profile");
        if (v.mode === "lock") {
          if (name === "theme") {
            await q("UPDATE profiles SET locked_theme=NULL WHERE id=$1", [id]);
            await q(
              "UPDATE accounts SET locked_theme=NULL WHERE id=(SELECT created_for FROM profiles WHERE id=$1)",
              [id],
            );
          }
          if (value === null)
            await q("DELETE FROM sync_policy WHERE owner=$1 AND name=$2", [id, name]);
          else
            await q(
              "INSERT INTO sync_policy VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data",
              [id, name, JSON.stringify(value)],
            );
        } else {
          if (name === "theme")
            await q("UPDATE profiles SET preferred_theme=$1 WHERE id=$2", [value, id]);
          await q(
            `WITH next AS (INSERT INTO sync_state(owner,cursor) VALUES($1,1) ON CONFLICT(owner) DO UPDATE SET cursor=sync_state.cursor+1 RETURNING cursor)
 INSERT INTO sync_records SELECT $1,$2,cursor,$3::jsonb FROM next ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data,revision=excluded.revision`,
            [id, name, value === null ? null : JSON.stringify(value)],
          );
        }
      } else {
        const col = v.mode === "lock" ? "enforced" : "preferences",
          table = v.group ? "appearance_groups" : "server_settings";
        if (
          !(
            await q(
              `UPDATE ${table} SET ${col}=CASE WHEN $2::jsonb IS NULL THEN ${col} - $1::text ELSE jsonb_set(${col},ARRAY[$1::text],$2::jsonb) END WHERE ${v.group ? "id=$3" : "singleton"} RETURNING 1`,
              [name, value === null ? null : JSON.stringify(value), ...(v.group ? [v.group] : [])],
            )
          ).length
        )
          throw new Failure(404, "Unknown group");
      }
      await audit(q, actor.id, "profile_settings", id ?? null);
      return { saved: true };
    });
  });
}
