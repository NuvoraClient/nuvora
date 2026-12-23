import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import { configurable, sections } from "../core/customization.ts";
import type { Account } from "../core/media.ts";
import { maxRecipients } from "../core/settings.ts";
import { settingsTemplate } from "../core/sync.ts";
import type { Database } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";

const positive = z.int().positive();
const version = z.strictObject({ id: positive, revision: positive });
const operation = z.discriminatedUnion("action", [
  settingsTemplate.extend({ action: z.literal("save"), version: version.optional() }),
  version.extend({ action: z.literal("delete") }),
  version.extend({
    action: z.enum(["preference", "lock", "release", "reset"]),
    whole: z.boolean().optional(),
    members: z.array(positive).min(1).max(maxRecipients),
  }),
  version.extend({ action: z.enum(["default", "inherit"]), group: positive.nullable() }),
]);
export function registerSettings(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest, admin?: boolean) => Promise<Account>,
) {
  app.get("/api/settings-templates", async (req) => {
    await current(req, true);
    return db.query("SELECT * FROM settings_templates ORDER BY lower(name),id");
  });
  app.get("/api/settings-templates/member/:id", async (req) => {
    await current(req, true);
    const target = z.object({ id: z.coerce.number().int().positive() }).safeParse(req.params);
    if (!target.success) throw new Failure(400, "Invalid member");
    const rows = await db.query<{ name: string; data: unknown }>(
      `SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL AND name=ANY($2::text[]) AND name<>'theme'
       UNION ALL SELECT 'theme',to_jsonb(preferred_theme) FROM profiles WHERE id=$1 AND preferred_theme IS NOT NULL`,
      [target.data.id, configurable],
    );
    return Object.fromEntries(
      rows.filter((r) => configurable.includes(r.name)).map((r) => [r.name, r.data]),
    );
  });
  app.post("/api/settings-templates", async (req) => {
    const actor = await current(req, true);
    const parsed = operation.safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Check the selected values and members");
    const op = parsed.data;
    const stale = new Failure(409, "Reload templates and review the current revision");
    return db.transaction(async (q) => {
      async function audit(id: number, revision: number, member = actor.id) {
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
          actor.id,
          JSON.stringify({
            settingsTemplate: id,
            revision,
            action: op.action,
            group: "group" in op ? op.group : undefined,
          }),
          member,
        ]);
      }
      if (op.action === "save") {
        if (!Object.keys(op.settings).length)
          throw new Failure(400, "Include at least one setting");
        const fields = [op.name, JSON.stringify(op.settings)];
        try {
          const [item] = await q<{ id: number; revision: number }>(
            op.version
              ? "UPDATE settings_templates SET name=$1,settings=$2,revision=revision+1 WHERE id=$3 AND revision=$4 RETURNING *"
              : "INSERT INTO settings_templates(name,settings) VALUES($1,$2) RETURNING *",
            op.version ? [...fields, op.version.id, op.version.revision] : fields,
          );
          if (!item) throw stale;
          await audit(item.id, item.revision);
          return item;
        } catch (error) {
          if (error instanceof Error && "code" in error && error.code === "23505")
            throw new Failure(409, "Choose another template name");
          throw error;
        }
      }
      const { id, revision } = op;
      if (op.action === "delete") {
        if (
          !(
            await q("DELETE FROM settings_templates WHERE id=$1 AND revision=$2 RETURNING id", [
              id,
              revision,
            ])
          ).length
        )
          throw stale;
      } else {
        const [item] = await q<{ settings: Record<string, unknown> }>(
          "SELECT settings FROM settings_templates WHERE id=$1 AND revision=$2 FOR SHARE",
          [id, revision],
        );
        if (!item) throw stale;
        if ("members" in op) {
          const members = await q<{ id: number }>(
            "SELECT id FROM profiles WHERE id=ANY($1::integer[]) ORDER BY id FOR UPDATE",
            [op.members],
          );
          if (members.length !== op.members.length)
            throw new Failure(409, "Review selected members");
          const values = { ...item.settings };
          if (op.whole && (op.action === "lock" || op.action === "release")) {
            for (const keys of Object.values(sections)) {
              if (keys.some((key) => Object.hasOwn(values, key)))
                for (const key of keys) values[key] ??= null;
            }
          }
          for (const { id: owner } of members) {
            await q("INSERT INTO sync_state(owner) VALUES($1) ON CONFLICT DO NOTHING", [owner]);
            for (const [name, value] of Object.entries(values)) {
              if (name === "theme") {
                if (op.action === "lock" || op.action === "release") {
                  await q("UPDATE profiles SET locked_theme=NULL WHERE id=$1", [owner]);
                  await q(
                    "UPDATE accounts SET locked_theme=NULL WHERE id=(SELECT created_for FROM profiles WHERE id=$1)",
                    [owner],
                  );
                } else
                  await q("UPDATE profiles SET preferred_theme=$1 WHERE id=$2", [
                    op.action === "reset" ? null : value,
                    owner,
                  ]);
              }
              if (op.action === "lock")
                await q(
                  "INSERT INTO sync_policy VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data",
                  [owner, name, JSON.stringify(value)],
                );
              else if (op.action === "release")
                await q("DELETE FROM sync_policy WHERE owner=$1 AND name=$2", [owner, name]);
              else
                await q(
                  `WITH next AS (UPDATE sync_state SET cursor=cursor+1 WHERE owner=$1 RETURNING cursor)
        INSERT INTO sync_records SELECT $1,$2,cursor,$3::jsonb FROM next ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data,revision=excluded.revision`,
                  [owner, name, op.action === "reset" ? null : JSON.stringify(value)],
                );
            }
            await audit(id, revision);
          }
          return { count: members.length };
        }
        const group = op.group;
        const value =
          op.action === "default" ? "preferences || $1::jsonb" : "preferences - $1::text[]";
        const fields = [
          op.action === "default" ? JSON.stringify(item.settings) : Object.keys(item.settings),
        ];
        if (group === null) await q("UPDATE server_settings SET preferences=" + value, fields);
        else if (
          !(
            await q(
              "UPDATE appearance_groups SET preferences=" + value + " WHERE id=$2 RETURNING id",
              [...fields, group],
            )
          ).length
        )
          throw stale;
      }
      await audit(id, revision);
      return { id };
    });
  });
}
