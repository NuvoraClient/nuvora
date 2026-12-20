import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import type { AppearanceTemplate, ThemeChange } from "../core/settings.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { accountFields } from "./appearance.ts";
import { Failure } from "./failure.ts";

const params = contract.schema(contract.id);
const itemId = (req: FastifyRequest) => contract.id.parse(req.params).id;
const stale = () =>
  new Failure(409, "This template changed or was deleted. Reload templates and review it again.");

export function registerTemplates(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest, admin?: boolean) => Promise<Account>,
) {
  app.get("/api/appearance-templates", async (req) => {
    await current(req, true);
    return db.query<AppearanceTemplate>(
      "SELECT id,name,mode,theme,revision FROM appearance_templates ORDER BY lower(name),id",
    );
  });

  async function save(req: FastifyRequest, id?: number) {
    const actor = await current(req, true);
    const { name, mode, theme, revision } = id
      ? contract.editTemplate.parse(req.body)
      : { ...contract.template.parse(req.body), revision: undefined };
    if (name !== name.trim())
      throw new Failure(400, "Remove spaces at the ends of the template name");
    try {
      return await db.transaction(async (q) => {
        const [template] = id
          ? await q<AppearanceTemplate>(
              `UPDATE appearance_templates SET name=$1,mode=$2,theme=$3,revision=revision+1
             WHERE id=$4 AND revision=$5 RETURNING *`,
              [name, mode, theme, id, revision],
            )
          : await q<AppearanceTemplate>(
              "INSERT INTO appearance_templates(name,mode,theme) VALUES($1,$2,$3) RETURNING *",
              [name, mode, theme],
            );
        if (!template) throw stale();
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$1)", [
          actor.id,
          JSON.stringify({
            template: template.id,
            revision: template.revision,
            action: id ? "updated" : "created",
            mode,
            theme,
          }),
        ]);
        return template;
      });
    } catch (e) {
      if (e instanceof Error && "code" in e && e.code === "23505")
        throw new Failure(409, "Choose a different template name");
      throw e;
    }
  }

  app.post(
    "/api/appearance-templates",
    { schema: { body: contract.schema(contract.template) } },
    async (req, reply) => {
      return reply.code(201).send(await save(req));
    },
  );
  app.put(
    "/api/appearance-templates/:id",
    { schema: { params, body: contract.schema(contract.editTemplate) } },
    async (req) => save(req, itemId(req)),
  );
  app.delete(
    "/api/appearance-templates/:id",
    { schema: { params, querystring: contract.schema(contract.templateVersion) } },
    async (req, reply) => {
      const actor = await current(req, true);
      const template = itemId(req);
      const { revision } = contract.templateVersion.parse(req.query);
      await db.transaction(async (q) => {
        const removed = await q(
          "DELETE FROM appearance_templates WHERE id=$1 AND revision=$2 RETURNING id",
          [template, revision],
        );
        if (!removed.length) throw stale();
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$1)", [
          actor.id,
          JSON.stringify({ template, revision, action: "deleted" }),
        ]);
      });
      return reply.code(204).send();
    },
  );

  app.post(
    "/api/appearance-templates/:id/apply",
    { schema: { params, body: contract.schema(contract.applyTemplate) } },
    async (req) => {
      const actor = await current(req, true);
      const template = itemId(req);
      const { members, revision } = contract.applyTemplate.parse(req.body);
      return db.transaction(async (q) => {
        const [change] = await q<AppearanceTemplate>(
          "SELECT * FROM appearance_templates WHERE id=$1 AND revision=$2 FOR SHARE",
          [template, revision],
        );
        if (!change) throw stale();
        const { mode, theme } = change;
        return applyChange(q, actor.id, members, {
          template,
          revision,
          action: "applied",
          mode,
          theme,
        });
      });
    },
  );
  app.post(
    "/api/users/:id/appearance/copy",
    { schema: { params, body: contract.schema(contract.copyAppearance) } },
    async (req) => {
      const actor = await current(req, true);
      const source = itemId(req);
      const { members, preferredTheme } = contract.copyAppearance.parse(req.body);
      if (members.includes(source))
        throw new Failure(400, "Exclude the source account from the selection");
      return db.transaction((q) =>
        applyChange(q, actor.id, members, {
          action: "copied",
          source,
          mode: "preference",
          theme: preferredTheme,
        }),
      );
    },
  );
}

async function applyChange(
  q: Query,
  actor: number,
  members: number[],
  change: ThemeChange &
    (
      | { template: number; revision: number; action: "applied" }
      | { source: number; mode: "preference"; action: "copied" }
    ),
) {
  if (new Set(members).size !== members.length)
    throw new Failure(400, "Select each member only once");
  // Acquire account locks in a consistent order, including for overlapping batches.
  const ids = change.action === "copied" ? [...members, change.source] : members;
  const selected = await q<Pick<Account, "id" | "preferredTheme">>(
    `SELECT id,preferred_theme AS "preferredTheme" FROM accounts
    WHERE id=ANY($1::int[]) AND NOT admin ORDER BY id FOR UPDATE`,
    [ids],
  );
  if (selected.length !== ids.length)
    throw new Failure(404, "Select only existing regular members");
  if (change.action === "copied") {
    const source = selected.find((user) => user.id === change.source);
    if (source?.preferredTheme !== change.theme)
      throw new Failure(
        409,
        "The source preference changed. Reload templates and review it again.",
      );
  }
  const field = change.mode === "lock" ? "locked_theme" : "preferred_theme";
  const updated = await q<Account>(
    `UPDATE accounts SET ${field}=$1 WHERE id=ANY($2::int[]) AND NOT admin RETURNING ${accountFields}`,
    [change.theme, members],
  );
  await q(
    `INSERT INTO audit(actor,action,subject)
    SELECT $1,$2,id FROM accounts WHERE id=ANY($3::int[]) ORDER BY id`,
    [actor, JSON.stringify(change), members],
  );
  await q(
    `UPDATE profiles SET ${field}=$1 WHERE created_for=ANY($2::int[]) AND EXISTS(SELECT 1 FROM profile_access x WHERE x.profile=profiles.id AND x.account=profiles.created_for)`,
    [change.theme, members],
  );
  return updated;
}
