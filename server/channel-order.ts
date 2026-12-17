import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { shownChannels } from "./hidden-channels.ts";

export const channelPosition = "coalesce(channel_position,id)";

export function registerChannelOrder(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest) => Promise<Account>,
) {
  app.put(
    "/api/guide/order",
    { schema: { body: contract.schema(contract.channelMove) } },
    async (req, reply) => {
      const owner = (await current(req)).id;
      const { source, target, playlist } = contract.channelMove.parse(req.body);
      if (source.id === target.id || source.position === target.position)
        throw new Failure(400, "Choose two different channels");
      await db.transaction(async (q) => {
        const [active] = await q(
          "SELECT id FROM accounts WHERE id=$1 AND NOT disabled FOR UPDATE",
          [owner],
        );
        if (!active) throw new Failure(401, "Sign in to continue");
        const labels = playlist ? "i." : "m.";
        const args = [owner, source.id, source.position, target.id, target.position];
        const rows = await q(
          `SELECT m.id FROM media m
         ${playlist ? "JOIN playlist_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist" : ""}
         WHERE m.owner=$1 AND m.visible AND ${labels}kind='live' AND ${shownChannels(labels, "m.")}
         ${playlist ? "AND p.owner=m.owner AND p.enabled AND p.id=$6" : ""}
         AND ((m.id=$2 AND coalesce(m.channel_position,m.id)=$3)
           OR (m.id=$4 AND coalesce(m.channel_position,m.id)=$5))`,
          playlist ? [...args, playlist] : args,
        );
        if (rows.length !== 2) throw new Failure(409, "Channels changed. Review the guide again.");

        // Every media ID reserves a slot, even while disabled or live only in another
        // source. Rotate the interval without touching identity or provider metadata.
        const low = Math.min(source.position, target.position);
        const high = Math.max(source.position, target.position);
        await q(
          `UPDATE media SET channel_position=CASE WHEN id=$2 THEN $3::int
           ELSE ${channelPosition}+$4::int END
         WHERE owner=$1 AND ${channelPosition} BETWEEN $5 AND $6`,
          [
            owner,
            source.id,
            target.position,
            source.position < target.position ? -1 : 1,
            low,
            high,
          ],
        );
      });
      return reply.code(204).send();
    },
  );
}
