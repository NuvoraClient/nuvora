import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import type { AppearanceGroup } from "../core/settings.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { session } from "./sessions.ts";

const defaultThemeSql = "(SELECT default_theme FROM server_settings)";
const groupThemeSql = "(SELECT theme FROM appearance_groups WHERE id=appearance_group)";
const preferences = `coalesce(locked_theme,preferred_theme,${groupThemeSql},${defaultThemeSql},'dark') AS theme,
  appearance_group AS "groupId", ${groupThemeSql} AS "groupTheme",
  locked_theme AS "lockedTheme", preferred_theme AS "preferredTheme",
  coalesce(${defaultThemeSql},'dark') AS "defaultTheme"`;
export const accountFields = `id,username,admin,can_import AS "canImport",(admin OR can_record) AS "canRecord",disabled,device_limit AS "deviceLimit",playback_limit AS "playbackLimit",${preferences}`;
const body = (type: Parameters<typeof contract.schema>[0]) => ({ body: contract.schema(type) });
const params = contract.schema(contract.id);
const itemId = (req: FastifyRequest) => contract.id.parse(req.params).id;

export function registerAppearance(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest, admin?: boolean) => Promise<Account>,
) {
  app.put(
    "/api/settings/defaults/appearance",
    { schema: body(contract.defaultAppearance) },
    async (req) => {
      const actor = await current(req, true);
      const { defaultTheme } = contract.defaultAppearance.parse(req.body);
      await db.transaction(async (q) => {
        await q("UPDATE server_settings SET default_theme=$1", [defaultTheme]);
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$1)", [
          actor.id,
          JSON.stringify({ defaultTheme }),
        ]);
      });
      return current(req);
    },
  );
  app.put("/api/settings/appearance", { schema: body(contract.appearance) }, async (req) => {
    const actor = await current(req);
    const { theme } = contract.appearance.parse(req.body);
    const [account] = await db.query<Account>(
      `UPDATE accounts SET preferred_theme=$1
      WHERE id=$2 AND locked_theme IS NULL AND NOT disabled RETURNING ${accountFields}`,
      [theme, actor.id],
    );
    if (!account) throw new Failure(403, "Appearance is managed by your administrator");
    return current(req);
  });
  app.put(
    "/api/users/:id/appearance",
    { schema: { params, ...body(contract.appearancePolicy) } },
    async (req) => {
      const actor = await current(req, true);
      const { lockedTheme } = contract.appearancePolicy.parse(req.body);
      return db.transaction(async (q) => {
        const [account] = await q<Account>(
          `UPDATE accounts SET locked_theme=$1
        WHERE id=$2 AND NOT admin RETURNING ${accountFields}`,
          [lockedTheme, itemId(req)],
        );
        if (!account) throw new Failure(404, "User not found");
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
          actor.id,
          JSON.stringify({ lockedTheme }),
          account.id,
        ]);
        return account;
      });
    },
  );
  app.delete("/api/users/:id/appearance", { schema: { params } }, async (req) => {
    const actor = await current(req, true);
    return db.transaction(async (q) => {
      const [account] = await q<Account>(
        `UPDATE accounts SET locked_theme=NULL, preferred_theme=NULL
         WHERE id=$1 AND NOT admin RETURNING ${accountFields}`,
        [itemId(req)],
      );
      if (!account) throw new Failure(404, "User not found");
      await q("DELETE FROM device_preferences WHERE account=$1", [account.id]);
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,'appearance_reset',$2)", [
        actor.id,
        account.id,
      ]);
      return account;
    });
  });
  app.put("/api/settings/device/appearance", { schema: body(contract.appearance) }, async (req) => {
    const actor = await current(req);
    const { theme } = contract.appearance.parse(req.body);
    await db.transaction(async (q) => {
      // Serialize against policy changes and administrative resets.
      const [device] = await q<{ key: string; temporary: number | null }>(
        `SELECT coalesce(s.preference_key,s.id::text) AS key,
         CASE WHEN s.preference_key IS NULL THEN s.id END AS temporary
         FROM accounts a JOIN sessions s ON a.id=s.account
         WHERE a.id=$1 AND s.digest=$2 AND a.locked_theme IS NULL AND NOT a.disabled
           AND s.expires>now() AND s.access_expires>now() FOR UPDATE OF a,s`,
        [actor.id, session(req)],
      );
      if (!device) throw new Failure(403, "Device unavailable or appearance locked");
      if (theme === null) {
        await q("DELETE FROM device_preferences WHERE account=$1 AND preference_key=$2", [
          actor.id,
          device.key,
        ]);
      } else {
        await q(
          `INSERT INTO device_preferences(account,preference_key,temporary_session,theme)
          VALUES($1,$2,$3,$4) ON CONFLICT(account,preference_key) DO UPDATE SET theme=excluded.theme`,
          [actor.id, device.key, device.temporary, theme],
        );
      }
    });
    return current(req);
  });

  app.get("/api/groups", async (req) => {
    await current(req, true);
    return db.query<AppearanceGroup>(
      "SELECT id,name,theme FROM appearance_groups ORDER BY lower(name),id",
    );
  });
  const saveGroup = async (req: FastifyRequest, id?: number) => {
    const actor = await current(req, true);
    const { name, theme } = contract.group.parse(req.body);
    try {
      return await db.transaction(async (q) => {
        const [group] = id
          ? await q<AppearanceGroup>(
              "UPDATE appearance_groups SET name=$1,theme=$2 WHERE id=$3 RETURNING *",
              [name, theme, id],
            )
          : await q<AppearanceGroup>(
              "INSERT INTO appearance_groups(name,theme) VALUES($1,$2) RETURNING *",
              [name, theme],
            );
        if (!group) throw new Failure(404, "Group not found");
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$1)", [
          actor.id,
          JSON.stringify({ group: group.id, action: id ? "updated" : "created", theme }),
        ]);
        return group;
      });
    } catch (e) {
      if (e instanceof Error && "code" in e && e.code === "23505")
        throw new Failure(409, "Choose a different group name");
      throw e;
    }
  };
  app.post("/api/groups", { schema: body(contract.group) }, async (req, reply) => {
    const group = await saveGroup(req);
    return reply.code(201).send(group);
  });
  app.put("/api/groups/:id", { schema: { params, ...body(contract.group) } }, async (req) =>
    saveGroup(req, itemId(req)),
  );
  app.delete("/api/groups/:id", { schema: { params } }, async (req, reply) => {
    const actor = await current(req, true);
    const group = itemId(req);
    await db.transaction(async (q) => {
      const removed = await q("DELETE FROM appearance_groups WHERE id=$1 RETURNING id", [group]);
      if (!removed.length) throw new Failure(404, "Group not found");
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$1)", [
        actor.id,
        JSON.stringify({ group, action: "deleted" }),
      ]);
    });
    return reply.code(204).send();
  });
  app.put(
    "/api/users/:id/group",
    { schema: { params, ...body(contract.membership) } },
    async (req) => {
      const actor = await current(req, true);
      const { groupId } = contract.membership.parse(req.body);
      return db.transaction(async (q) => {
        if (
          groupId !== null &&
          !(await q("SELECT id FROM appearance_groups WHERE id=$1 FOR KEY SHARE", [groupId])).length
        )
          throw new Failure(404, "Group not found");
        const [user] = await q<Account>(
          `UPDATE accounts SET appearance_group=$1 WHERE id=$2 AND NOT admin RETURNING ${accountFields}`,
          [groupId, itemId(req)],
        );
        if (!user) throw new Failure(404, "User not found");
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
          actor.id,
          JSON.stringify({ groupId }),
          user.id,
        ]);
        return user;
      });
    },
  );
}
