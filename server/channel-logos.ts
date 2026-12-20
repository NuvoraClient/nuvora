import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";

// A single stream may have a different provider logo in each playlist.
async function readLogo(q: Query, owner: number, id: number, playlist?: number) {
  const [row] = await q<{
    revision: number;
    pixels: string | null;
    playlist: number;
    logo: string | null;
  }>(
    `SELECT coalesce(l.revision,0) AS revision,l.pixels,i.playlist,i.logo
     FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
     LEFT JOIN channel_logos l ON l.media=m.id
     WHERE m.owner=$1 AND p.owner=m.owner AND m.visible AND p.enabled AND m.id=$2
       AND i.kind='live' AND ${playlist ? "p.id=$3" : "m.kind='live'"}
     ORDER BY p.quick DESC,p.id LIMIT 1`,
    playlist ? [owner, id, playlist] : [owner, id],
  );
  if (!row) throw new Failure(404, "Live channel unavailable");
  return row;
}

export function registerChannelLogos(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest) => Promise<Account>,
  open: (value: string) => string,
  art: import("./provider-art.ts").Artwork,
) {
  app.post(
    "/api/media-artwork",
    { schema: { body: contract.schema(contract.logoPage) } },
    async (req) => {
      const account = await current(req);
      const { ids, playlist } = contract.logoPage.parse(req.body);
      const rows = await db.query<{ id: number; list: number; logo: string }>(
        `SELECT DISTINCT ON (m.id) m.id,p.id AS list,i.logo
      FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
      WHERE m.owner=$1 AND p.owner=m.owner AND m.visible AND p.enabled AND m.id=ANY($2::int[])
        AND i.logo IS NOT NULL AND ${playlist ? "p.id=$3" : "m.kind=i.kind"}
      ORDER BY m.id,p.quick DESC,p.id`,
        playlist ? [account.id, ids, playlist] : [account.id, ids],
      );
      return {
        items: rows.flatMap(({ id, list, logo }) => {
          const value = open(logo);
          const url = art(req, list, value);
          return url ? [{ id, url }] : [];
        }),
      };
    },
  );
  const path = "/api/media/:id/logo";
  const params = contract.schema(contract.id);
  app.get(
    path,
    { schema: { params, querystring: contract.schema(contract.channelScope) } },
    async (req) => {
      const { id } = contract.id.parse(req.params);
      const { playlist } = contract.channelScope.parse(req.query);
      const {
        revision,
        pixels,
        logo,
        playlist: list,
      } = await readLogo(db.query, (await current(req)).id, id, playlist);
      const link = logo ? open(logo) : null;
      return { revision, pixels, provider: link ? art(req, list, link) : null };
    },
  );
  app.put(
    path,
    // JSON writers may escape every slash in a valid all-white thumbnail.
    { bodyLimit: 65 * 1024, schema: { params, body: contract.schema(contract.logoEdit) } },
    async (req, reply) => {
      const owner = (await current(req)).id;
      const { id } = contract.id.parse(req.params);
      const { revision, pixels, playlist } = contract.logoEdit.parse(req.body);
      await db.transaction(async (q) => {
        const [active] = await q("SELECT id FROM profiles WHERE id=$1 FOR UPDATE", [owner]);
        if (!active) throw new Failure(401, "Sign in to continue");
        const previous = await readLogo(q, owner, id, playlist);
        if (previous.revision !== revision)
          throw new Failure(409, "Channel logo changed. Review it again.");
        if (pixels && !previous.pixels) {
          const [full] = await q(
            `SELECT 1 FROM channel_logos l JOIN media m ON m.id=l.media
          WHERE m.owner=$1 AND l.pixels IS NOT NULL OFFSET 1023 LIMIT 1`,
            [owner],
          );
          if (full) throw new Failure(422, "Remove another logo first");
        }
        await q(
          `INSERT INTO channel_logos(media,revision,pixels) VALUES($1,$2,$3)
      ON CONFLICT(media) DO UPDATE SET revision=excluded.revision,pixels=excluded.pixels`,
          [id, revision + 1, pixels],
        );
      });
      return reply.code(204).send();
    },
  );
  // Only fetch missing thumbnails for one page. Provider addresses stay out of list responses.
  app.post(
    "/api/channel-logos",
    { schema: { body: contract.schema(contract.logoPage) } },
    async (req) => {
      const owner = (await current(req)).id;
      const { ids, playlist } = contract.logoPage.parse(req.body);
      const items = await db.query(
        `SELECT m.id,l.revision,l.pixels FROM media m JOIN channel_logos l ON l.media=m.id
     WHERE m.owner=$1 AND m.visible AND m.id=ANY($2::int[]) AND l.pixels IS NOT NULL AND ${
       playlist
         ? `EXISTS(SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist WHERE p.owner=m.owner
        AND p.enabled AND p.id=$3 AND i.media=m.id AND i.kind='live')`
         : "m.kind='live'"
     }`,
        playlist ? [owner, ids, playlist] : [owner, ids],
      );
      return { items };
    },
  );
}
