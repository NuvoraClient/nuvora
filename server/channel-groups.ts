import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";

// Both guide queries bind the signed-in owner at $1. Filter before pagination.
export function channelGroupFilter(
  column: "id" | "m.id",
  group: number | undefined,
  values: unknown[],
) {
  if (group === undefined) return "";
  return ` AND ${column} IN (
    SELECT cm.media FROM channel_group_members cm JOIN channel_groups cg ON cg.id=cm.group_id
    WHERE cg.owner=$1 AND cg.id=$${values.push(group)})`;
}

function groupName(input: string) {
  const name = contract.group.shape.name.safeParse(input.trim());
  if (!name.success) throw new Failure(400, "Invalid channel group name");
  return name.data;
}

const conflict = () => new Failure(409, "Review your channel groups again");

async function setMember(q: Query, owner: number, id: number, media: number, member: boolean) {
  // A URL can be live in one playlist even when a different source supplies
  // its default metadata. Allow removal even after that source is disabled.
  const [available] = await q(
    `SELECT 1 FROM media m WHERE m.owner=$1 AND m.id=$2
      AND (NOT $3::boolean OR (m.visible AND EXISTS(
        SELECT 1 FROM playlist_items i JOIN playlists p ON p.id=i.playlist
        WHERE i.media=m.id AND i.kind='live' AND p.owner=m.owner AND p.enabled)))`,
    [owner, media, member],
  );
  if (!available) throw conflict();
  await q(
    member
      ? "INSERT INTO channel_group_members(group_id,media) VALUES($1,$2) ON CONFLICT DO NOTHING"
      : "DELETE FROM channel_group_members WHERE group_id=$1 AND media=$2",
    [id, media],
  );
}

export function registerChannelGroups(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest) => Promise<Account>,
) {
  const path = "/api/channel-groups";
  const params = contract.schema(contract.id);

  // Serialize with playlist changes on the same account row, without requiring import rights.
  async function write<T>(req: FastifyRequest, edit: (q: Query, owner: number) => Promise<T>) {
    const { id } = await current(req);
    return db.transaction(async (q) => {
      const [active] = await q("SELECT id FROM accounts WHERE id=$1 AND NOT disabled FOR UPDATE", [
        id,
      ]);
      if (!active) throw new Failure(401, "Sign in to continue");
      return edit(q, id);
    });
  }

  app.get(
    path,
    { schema: { querystring: contract.schema(contract.channelGroups) } },
    async (req) => {
      const { id } = await current(req);
      const { media } = contract.channelGroups.parse(req.query);
      const groups = await db.query(
        `SELECT g.id,g.name,g.revision,cm.media IS NOT NULL AS member
       FROM channel_groups g LEFT JOIN channel_group_members cm ON cm.group_id=g.id AND cm.media=$2
       WHERE g.owner=$1 ORDER BY g.id`,
        [id, media ?? null],
      );
      return { groups };
    },
  );

  app.post(path, { schema: { body: contract.schema(contract.createChannelGroup) } }, async (req) =>
    write(req, async (q, owner) => {
      const { name, media } = contract.createChannelGroup.parse(req.body);
      const [created] = await q<{ id: number }>(
        `INSERT INTO channel_groups(owner,name)
         SELECT $1,$2 WHERE (SELECT count(*) FROM channel_groups WHERE owner=$1)<100
         ON CONFLICT DO NOTHING RETURNING id`,
        [owner, groupName(name)],
      );
      if (!created) throw conflict();
      if (media !== undefined) await setMember(q, owner, created.id, media, true);
      return created;
    }),
  );

  app.put(
    `${path}/:id`,
    { schema: { params, body: contract.schema(contract.renameChannelGroup) } },
    async (req, reply) => {
      const { id } = contract.id.parse(req.params);
      const { revision, name } = contract.renameChannelGroup.parse(req.body);
      await write(req, async (q, owner) => {
        const [updated] = await q(
          `UPDATE channel_groups SET name=$4,revision=revision+1
           WHERE owner=$1 AND id=$2 AND revision=$3 AND NOT EXISTS(
             SELECT 1 FROM channel_groups WHERE owner=$1 AND id<>$2 AND name=$4)
           RETURNING id`,
          [owner, id, revision, groupName(name)],
        );
        if (!updated) throw conflict();
      });
      return reply.code(204).send();
    },
  );

  app.delete(
    `${path}/:id`,
    { schema: { params, body: contract.schema(contract.channelGroupRevision) } },
    async (req, reply) => {
      const { id } = contract.id.parse(req.params);
      const { revision } = contract.channelGroupRevision.parse(req.body);
      await write(req, async (q, owner) => {
        const [removed] = await q(
          "DELETE FROM channel_groups WHERE owner=$1 AND id=$2 AND revision=$3 RETURNING id",
          [owner, id, revision],
        );
        if (!removed) throw conflict();
      });
      return reply.code(204).send();
    },
  );

  app.put(
    `${path}/:id/members/:media`,
    {
      schema: {
        params: contract.schema(contract.channelGroupMember),
        body: contract.schema(contract.setChannelGroupMember),
      },
    },
    async (req, reply) => {
      const { id, media } = contract.channelGroupMember.parse(req.params);
      const { revision, member } = contract.setChannelGroupMember.parse(req.body);
      await write(req, async (q, owner) => {
        const [updated] = await q(
          "UPDATE channel_groups SET revision=revision+1 WHERE owner=$1 AND id=$2 AND revision=$3 RETURNING id",
          [owner, id, revision],
        );
        if (!updated) throw conflict();
        await setMember(q, owner, id, media, member);
      });
      return reply.code(204).send();
    },
  );
}
