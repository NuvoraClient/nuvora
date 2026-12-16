import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database } from "../packages/database/index.ts";
import { channelTitle } from "./channel-labels.ts";
import { Failure } from "./failure.ts";

// All browsing queries bind the account at $1. Evaluate the category in the
// requested source, even if a different playlist supplies global metadata.
export function shownChannels(source: "" | "m." | "i." = "", media: "" | "m." = "") {
  return `(${source}kind<>'live' OR (
    ${media}id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
    AND ${source}category NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)))`;
}

export function registerHiddenChannels(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest) => Promise<Account>,
) {
  const path = "/api/guide/hidden";
  app.get(path, { schema: { querystring: contract.schema(contract.hiddenPage) } }, async (req) => {
    const owner = (await current(req)).id;
    const { before } = contract.hiddenPage.parse(req.query);
    const rows = await db.query(
      `SELECT id,media,name FROM hidden_channels WHERE owner=$1
        ${before ? "AND id<$2" : ""} ORDER BY id DESC LIMIT 51`,
      before ? [owner, before] : [owner],
    );
    return { items: rows.slice(0, 50), more: rows.length > 50 };
  });

  app.post(
    path,
    { schema: { body: contract.schema(contract.hideChannel) } },
    async (req, reply) => {
      const owner = (await current(req)).id;
      const { media, playlist, group } = contract.hideChannel.parse(req.body);
      await db.transaction(async (q) => {
        const [active] = await q(
          "SELECT id FROM accounts WHERE id=$1 AND NOT disabled FOR UPDATE",
          [owner],
        );
        if (!active) throw new Failure(401, "Sign in to continue");
        const source = playlist ? "i." : "m.";
        const [channel] = await q<{ title: string; category: string }>(
          `SELECT ${channelTitle(source, "m.")} AS title, ${source}category
         FROM media m ${playlist ? "JOIN playlist_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist" : ""}
         WHERE m.id=$2 AND m.owner=$1 AND m.visible AND ${source}kind='live'
           ${playlist ? "AND p.owner=m.owner AND p.enabled AND p.id=$3" : ""}`,
          playlist ? [owner, media, playlist] : [owner, media],
        );
        if (!channel) throw new Failure(404, "Live channel unavailable");
        if (group !== undefined && group !== channel.category)
          throw new Failure(409, "Channel group changed");
        const [added] = await q(
          `INSERT INTO hidden_channels(owner,media,name) VALUES($1,$2,$3)
         ON CONFLICT DO NOTHING RETURNING id`,
          [owner, group === undefined ? media : null, group ?? channel.title],
        );
        if (!added) throw new Failure(409, "Already hidden");
      });
      return reply.code(204).send();
    },
  );

  // Delete only the reviewed entry. A subsequent hide has a new serial ID.
  app.delete(
    `${path}/:id`,
    { schema: { params: contract.schema(contract.id) } },
    async (req, reply) => {
      const owner = (await current(req)).id;
      const { id } = contract.id.parse(req.params);
      const [removed] = await db.query(
        "DELETE FROM hidden_channels WHERE owner=$1 AND id=$2 RETURNING id",
        [owner, id],
      );
      if (!removed) throw new Failure(404, "Hidden entry unavailable");
      return reply.code(204).send();
    },
  );
}
