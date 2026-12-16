import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";

// A single URL may be live in one playlist and a movie in another.
export function channelTitle(source: "" | "m." | "i." = "", media: "" | "m." = "") {
  return `CASE WHEN ${source}kind='live' THEN coalesce(${media}channel_number::text || ' · ','') ||
    coalesce(${media}channel_name,${source}title) ELSE ${source}title END`;
}

async function readLabel(q: Query, owner: number, media: number, playlist?: number) {
  const [row] = await q<{
    original: string;
    name: string | null;
    number: number | null;
    revision: number;
  }>(
    `SELECT ${playlist ? "i" : "m"}.title AS original,m.channel_name AS name,
       m.channel_number AS number,m.channel_version AS revision
       FROM media m ${playlist ? "JOIN playlist_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist" : ""}
       WHERE m.owner=$1 AND m.id=$2 AND m.visible AND ${
         playlist ? "i.kind='live' AND p.owner=m.owner AND p.enabled AND p.id=$3" : "m.kind='live'"
       }`,
    playlist ? [owner, media, playlist] : [owner, media],
  );
  if (!row) throw new Failure(404, "Live channel unavailable");
  return row;
}

export function registerChannelLabels(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest) => Promise<Account>,
) {
  const path = "/api/media/:id/channel";
  const params = contract.schema(contract.id);
  app.get(
    path,
    { schema: { params, querystring: contract.schema(contract.channelScope) } },
    async (req) => {
      const { id } = contract.id.parse(req.params);
      const { playlist } = contract.channelScope.parse(req.query);
      return readLabel(db.query, (await current(req)).id, id, playlist);
    },
  );

  app.put(
    path,
    { schema: { params, body: contract.schema(contract.channelEdit) } },
    async (req, reply) => {
      const owner = (await current(req)).id;
      const { id } = contract.id.parse(req.params);
      const edit = contract.channelEdit.parse(req.body);
      const name = edit.name?.trim() ?? null;
      if (name === "") throw new Failure(400, "Enter a channel name or use null");
      await db.transaction(async (q) => {
        // Share the account lock with refreshes, without requiring playlist import permission.
        const [active] = await q(
          "SELECT id FROM accounts WHERE id=$1 AND NOT disabled FOR UPDATE",
          [owner],
        );
        if (!active) throw new Failure(401, "Sign in to continue");
        const channel = await readLabel(q, owner, id, edit.playlist);
        if (channel.revision !== edit.revision)
          throw new Failure(409, "Channel changed. Review it again.");
        if (edit.number !== null) {
          const [used] = await q(
            "SELECT id FROM media WHERE owner=$1 AND id<>$2 AND channel_number=$3",
            [owner, id, edit.number],
          );
          if (used) throw new Failure(409, "Channel number is already assigned");
        }
        await q(
          `UPDATE media SET channel_name=$3,channel_number=$4,channel_version=channel_version+1
        WHERE owner=$1 AND id=$2`,
          [owner, id, name, edit.number],
        );
      });
      return reply.code(204).send();
    },
  );
}
