import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { guideSettings, publishGuide, saveGuideSettings } from "./guide.ts";
import { ingest, lockLibrary } from "./library.ts";
import { token } from "./security.ts";

export async function* limitedPlaylist(req: FastifyRequest) {
  if (req.headers["content-type"]?.split(";")[0] !== "text/plain")
    throw new Failure(415, "Use text/plain");
  let size = 0;
  for await (const chunk of req.body as AsyncIterable<Buffer>) {
    size += chunk.length;
    if (size > 512 * 1024 * 1024) throw new Failure(413, "Playlist exceeds 512 MiB");
    yield chunk;
  }
}

// Recompute only affected URLs. Shared media keep the same ID, favorite and progress.
async function reconcile(q: Query) {
  await q(`DELETE FROM media m USING affected a WHERE m.id=a.media
    AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.media=m.id)`);
  await q(`WITH chosen AS (
    SELECT DISTINCT ON(i.media) i.*,p.enabled FROM affected a
    JOIN playlist_items i ON i.media=a.media JOIN playlists p ON p.id=i.playlist
    ORDER BY i.media,p.enabled DESC,p.quick DESC,p.id
  ) UPDATE media m SET visible=c.enabled,title=c.title,kind=c.kind,category=c.category,
    provider=c.provider,duration=c.duration FROM chosen c WHERE m.id=c.media
    AND (m.visible,m.title,m.kind,m.category,m.provider,m.duration)
        IS DISTINCT FROM (c.enabled,c.title,c.kind,c.category,c.provider,c.duration)`);
}

async function publish(q: Query, owner: number, id: number, upload: string) {
  const [valid] = await q(
    "SELECT 1 FROM playlist_uploads WHERE owner=$1 AND token=$2 AND expires>now() FOR UPDATE",
    [owner, upload],
  );
  if (!valid) throw new Failure(409, "Choose the playlist again");
  await q(
    `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,duration)
    SELECT $1,fingerprint,address,metadata->>'title',metadata->>'kind',metadata->>'group',
    metadata->>'providerId',(metadata->>'duration')::integer FROM playlist_stage
    WHERE upload=$2 ORDER BY seq ON CONFLICT(owner,fingerprint) DO NOTHING`,
    [owner, upload],
  );
  await q("DELETE FROM playlist_items WHERE playlist=$1", [id]);
  await q(
    `INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,recordable)
    SELECT $3,m.id,s.metadata->>'title',s.metadata->>'kind',s.metadata->>'group',
    s.metadata->>'providerId',(s.metadata->>'duration')::integer,s.metadata->>'logo',
    (s.metadata->>'archiveDays')::integer,s.metadata->>'archiveZone',s.metadata->>'series',(s.metadata->>'season')::integer,(s.metadata->>'episode')::integer,(s.metadata->>'connections')::integer,coalesce((s.metadata->>'recordable')::boolean,false)
    FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint
    WHERE s.upload=$2`,
    [owner, upload, id],
  );
  await q(
    "INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 ON CONFLICT DO NOTHING",
    [id],
  );
  await q(
    `DELETE FROM guide_settings s WHERE s.playlist=$1 AND NOT EXISTS(
    SELECT 1 FROM playlist_items i WHERE i.playlist=s.playlist AND i.media=s.media AND i.kind='live')`,
    [id],
  );
  await q("DELETE FROM playlist_uploads WHERE token=$1 AND owner=$2", [upload, owner]);
}

type Change =
  | { name: string; upload: string }
  | { revision: number; upload: string }
  | { revision: number; name: string; enabled: boolean }
  | { revision: number };

function change(db: Database, owner: number, id: number | undefined, edit: Change) {
  return db.transaction(async (q) => {
    await lockLibrary(q, owner);
    await q("CREATE TEMP TABLE affected(media integer PRIMARY KEY) ON COMMIT DROP");
    if ("revision" in edit) {
      const [row] = await q("SELECT id FROM playlists WHERE id=$1 AND owner=$2 AND revision=$3", [
        id,
        owner,
        edit.revision,
      ]);
      if (!row) throw new Failure(409, "Playlists changed. Review them again.");
      await q("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1", [id]);
      if ("upload" in edit) {
        await q(
          "UPDATE playlists SET revision=revision+1,quick=false,handle=gen_random_uuid() WHERE id=$1",
          [id],
        );
      } else if ("name" in edit) {
        await q(
          "UPDATE playlists SET name=$2,enabled=$3,quick=false,revision=revision+1 WHERE id=$1",
          [id, edit.name, edit.enabled],
        );
      } else {
        await q("DELETE FROM playlists WHERE id=$1", [id]);
      }
    } else {
      const [created] = await q<{ id: number }>(
        "INSERT INTO playlists(owner,name) VALUES($1,$2) RETURNING id",
        [owner, edit.name],
      );
      if (!created) throw Error("Missing playlist");
      id = created.id;
    }
    if (id === undefined) throw Error("Missing id");
    if ("upload" in edit) await publish(q, owner, id, edit.upload);
    await reconcile(q);
    // Match bulk quick imports. Without fresh statistics a title search can
    // scan every live channel instead of just the ones with personal labels.
    if ("upload" in edit && (await q("SELECT 1 FROM affected LIMIT 1 OFFSET 4999")).length)
      await q("ANALYZE media");
    const [result] = await q("SELECT id,handle FROM playlists WHERE id=$1", [id]);
    return result ?? {};
  });
}

// Unranked playlists, including new imports, keep their newest-first order.
const displayOrder = "COALESCE(p.display_position, 0), p.id DESC";

function reorder(db: Database, account: number, expected: number[], order: number[]) {
  const remaining = new Set(expected);
  if (
    remaining.size !== expected.length ||
    order.length !== expected.length ||
    !order.every((id) => remaining.delete(id))
  )
    throw new Failure(400, "Provide every playlist once");

  return db.transaction(async (q) => {
    await lockLibrary(q, account);
    const current = await q<{ id: number }>(
      `SELECT p.id FROM playlists p WHERE p.owner=$1 ORDER BY ${displayOrder} LIMIT $2`,
      [account, expected.length + 1],
    );
    if (current.length !== expected.length || current.some((row, i) => row.id !== expected[i]))
      throw new Failure(409, "Playlists changed. Review them again.");

    // Display order is independent of the content revision used by scheduled refresh.
    await q(
      `UPDATE playlists p SET display_position=desired.rank::integer
       FROM unnest($2::integer[]) WITH ORDINALITY AS desired(id,rank)
       WHERE p.owner=$1 AND p.id=desired.id AND p.display_position IS DISTINCT FROM desired.rank`,
      [account, order],
    );
    return { order };
  });
}

export function registerPlaylists(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest) => Promise<Account>,
  seal: (value: string) => string,
) {
  const params = contract.schema(contract.id);
  async function owner(req: FastifyRequest) {
    const user = await current(req);
    if (!user.canImport) throw new Failure(403, "Playlist imports are restricted");
    return user.id;
  }
  app.get("/api/playlists", async (req) =>
    db.query(
      `SELECT p.id,p.name,p.enabled,p.revision,p.handle,count(i.media)::int AS entries,
        coalesce(bool_and(i.kind='radio'),false) AS "radioOnly"
     FROM playlists p LEFT JOIN playlist_items i ON i.playlist=p.id WHERE p.owner=$1
     GROUP BY p.id ORDER BY ${displayOrder}`,
      [await owner(req)],
    ),
  );
  app.put(
    "/api/playlists/order",
    { bodyLimit: 256 * 1024, schema: { body: contract.schema(contract.playlistOrder) } },
    async (req) => {
      const account = await owner(req);
      const { expected, order } = contract.playlistOrder.parse(req.body);
      return reorder(db, account, expected, order);
    },
  );
  app.put(
    "/api/playlists/:id/guide",
    {
      schema: {
        params,
        querystring: contract.schema(contract.guideImport),
        consumes: ["text/plain"],
      },
    },
    async (req) => {
      const account = await owner(req);
      const options = contract.guideImport.parse(req.query);
      return publishGuide(
        db,
        account,
        contract.id.parse(req.params).id,
        options.revision,
        limitedPlaylist(req),
        seal,
        options.keepUnmatched,
      );
    },
  );
  const target = contract.schema(contract.guideTarget);
  app.get(
    "/api/playlists/:id/guide/:media",
    {
      schema: { params: target, querystring: contract.schema(contract.guideIds) },
    },
    async (req) =>
      guideSettings(
        db,
        await owner(req),
        contract.guideTarget.parse(req.params),
        contract.guideIds.parse(req.query),
      ),
  );
  app.put(
    "/api/playlists/:id/guide/:media",
    {
      schema: { params: target, body: contract.schema(contract.guideEdit) },
    },
    async (req) =>
      saveGuideSettings(
        db,
        await owner(req),
        contract.guideTarget.parse(req.params),
        contract.guideEdit.parse(req.body),
      ),
  );

  // A truncated client download must never replace a good playlist. Publishing
  // requires a second, authenticated request after Android reaches EOF.
  async function stage(req: FastifyRequest, portal: boolean) {
    const account = await owner(req);
    const upload = token();
    await db.query("DELETE FROM playlist_uploads WHERE expires<=now()");
    await db.query("INSERT INTO playlist_uploads(token,owner) VALUES($1,$2)", [upload, account]);
    try {
      const result = await ingest(db, account, limitedPlaylist(req), seal, upload, portal);
      // Closing a chunked stream on cancellation can send a valid final chunk.
      // Discard the stage if the client disconnected while batches were saving.
      if (req.raw.socket.destroyed) throw new Failure(400, "Upload interrupted");
      return { ...result, upload };
    } catch (e) {
      await db.query("DELETE FROM playlist_uploads WHERE token=$1", [upload]);
      // A cancelled streaming upload closes the socket before the last chunk.
      if (req.raw.aborted && (e as NodeJS.ErrnoException)?.code === "ECONNRESET")
        throw new Failure(400, "Upload interrupted");
      throw e;
    }
  }
  const options = { schema: { consumes: ["text/plain"] } };
  app.post("/api/playlist-uploads", options, (req) => stage(req, false));
  app.post("/api/portal-uploads", options, (req) => stage(req, true));
  app.post(
    "/api/playlists",
    { schema: { body: contract.schema(contract.createPlaylist) } },
    async (req) => change(db, await owner(req), undefined, contract.createPlaylist.parse(req.body)),
  );
  app.put(
    "/api/playlists/:id",
    { schema: { params, body: contract.schema(contract.changePlaylist) } },
    async (req) =>
      change(
        db,
        await owner(req),
        contract.id.parse(req.params).id,
        contract.changePlaylist.parse(req.body),
      ),
  );
  app.delete(
    "/api/playlists/:id",
    { schema: { params, body: contract.schema(contract.playlistRevision) } },
    async (req) =>
      change(
        db,
        await owner(req),
        contract.id.parse(req.params).id,
        contract.playlistRevision.parse(req.body),
      ),
  );
}
