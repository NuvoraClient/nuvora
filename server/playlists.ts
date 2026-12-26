import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import type { Account } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { guideSettings, publishGuide, saveGuideSettings } from "./guide.ts";
import { ingest, lockLibrary, reconnectActivity, retainActivity } from "./library.ts";
import { token } from "./security.ts";

export function literalPattern(word: string) {
  return "%" + word.replace(/[!%_]/g, "!$&") + "%";
}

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
    SELECT DISTINCT ON(i.media) i.*,(p.enabled AND i.usable) AS enabled FROM affected a
    JOIN playlist_items i ON i.media=a.media JOIN playlists p ON p.id=i.playlist
    ORDER BY i.media,(p.enabled AND i.usable) DESC,p.quick DESC,p.id
  ) UPDATE media m SET visible=c.enabled,title=c.title,kind=c.kind,category=c.category,
    provider=c.provider,duration=c.duration FROM chosen c WHERE m.id=c.media
    AND (m.visible,m.title,m.kind,m.category,m.provider,m.duration)
        IS DISTINCT FROM (c.enabled,c.title,c.kind,c.category,c.provider,c.duration)`);
}

async function applySelection(q: Query, id: number) {
  await q(
    `WITH visible AS (
    SELECT DISTINCT ON (l.media) l.media,l.category FROM lineup l
    JOIN playlist_items i USING(playlist,media,kind)
    LEFT JOIN group_order o ON o.playlist=l.playlist AND o.kind=l.kind AND o.category=l.category
    WHERE l.playlist=$1 AND (NOT EXISTS (SELECT 1 FROM lineup_selection s
      WHERE s.playlist=l.playlist AND s.kind=l.kind AND s.code='')
      OR EXISTS(SELECT 1 FROM lineup_selection s WHERE s.playlist=l.playlist AND s.kind=l.kind AND s.code=l.code))
    ORDER BY l.media,o.position,l.code
  ), choices AS (
    SELECT i.media,v.media IS NOT NULL AS usable,coalesce(v.category,i.category) AS category
    FROM playlist_items i LEFT JOIN visible v USING(media) WHERE i.playlist=$1
  ) UPDATE playlist_items i SET usable=c.usable,category=c.category FROM choices c
    WHERE i.playlist=$1 AND i.media=c.media AND (i.usable,i.category) IS DISTINCT FROM (c.usable,c.category)`,
    [id],
  );
}

async function publish(q: Query, owner: number, id: number, upload: string, append = false) {
  const [valid] = await q(
    "SELECT 1 FROM playlist_uploads WHERE owner=$1 AND token=$2 AND expires>now() FOR UPDATE",
    [owner, upload],
  );
  if (!valid) throw new Failure(409, "Choose the playlist again");
  await q(
    `INSERT INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
    SELECT $1,fingerprint,address,metadata->>'contentRef',metadata->>'title',metadata->>'kind',metadata->>'group',
    metadata->>'providerId',(metadata->>'duration')::integer FROM playlist_stage
    WHERE upload=$2 AND NOT (metadata ? 'showRef') ORDER BY seq ON CONFLICT(owner,fingerprint) DO NOTHING`,
    [owner, upload],
  );
  if (!append) {
    await q("DELETE FROM playlist_items WHERE playlist=$1", [id]);
    await q("DELETE FROM lineup WHERE playlist=$1", [id]);
    await q("DELETE FROM group_order WHERE playlist=$1", [id]);
    await q(
      `INSERT INTO group_order SELECT $1::integer,metadata->>'kind',metadata->>'group',
        min(coalesce((metadata->>'groupOrder')::bigint,10001+seq))
        FROM playlist_stage WHERE upload=$2 GROUP BY metadata->>'kind',metadata->>'group'`,
      [id, upload],
    );
    await q("DELETE FROM playlist_shows WHERE playlist=$1", [id]);
    await q(
      `INSERT INTO playlist_shows SELECT DISTINCT ON(metadata->>'showRef') $1::integer,metadata->>'showRef',metadata->>'title',
        coalesce('i:'||(metadata->>'categoryId'),'n:'||(metadata->>'group')),metadata->>'group',metadata->>'logo',metadata->>'providerId'
        FROM playlist_stage WHERE upload=$2 AND metadata ? 'showRef' ORDER BY metadata->>'showRef',seq`,
      [id, upload],
    );
  } else {
    const bad = await q(
      "SELECT 1 FROM playlist_stage WHERE upload=$1 AND (metadata->>'kind'<>'episode' OR metadata ? 'showRef') LIMIT 1",
      [upload],
    );
    if (bad.length) throw new Failure(400, "Expected episodes");
  }
  await q(
    `INSERT INTO lineup SELECT $3,m.id,s.metadata->>'kind',coalesce('i:'||(s.metadata->>'categoryId'),'n:'||(s.metadata->>'group')),s.metadata->>'group'
    FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint WHERE s.upload=$2 ON CONFLICT DO NOTHING`,
    [owner, upload, id],
  );
  await q(
    `INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections)
    SELECT DISTINCT ON (m.id) $3::integer,m.id,s.metadata->>'title',s.metadata->>'kind',s.metadata->>'group',
    s.metadata->>'providerId',(s.metadata->>'duration')::integer,s.metadata->>'logo',
    (s.metadata->>'archiveDays')::integer,s.metadata->>'archiveZone',s.metadata->>'series',(s.metadata->>'season')::integer,(s.metadata->>'episode')::integer,(s.metadata->>'connections')::integer
    FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint
    WHERE s.upload=$2 ORDER BY m.id,s.seq DESC ON CONFLICT (playlist,media) DO NOTHING`,
    [owner, upload, id],
  );
  // Autovacuum cannot see the new rows until commit. A new playlist can
  // otherwise be estimated at one row, causing quadratic nested-loop joins.
  if (
    !append &&
    (await q("SELECT 1 FROM playlist_items WHERE playlist=$1 LIMIT 1 OFFSET 4999", [id])).length
  )
    await q("ANALYZE playlist_items, lineup, group_order");
  await applySelection(q, id);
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
  | { name: string; upload: string; parts?: number }
  | { revision: number; upload: string; parts?: number; append?: boolean }
  | { revision: number; name: string; enabled: boolean }
  | { revision: number };

export function change(
  db: Database,
  owner: number,
  id: number | undefined,
  edit: Change,
  connection?: number,
) {
  return db.transaction(async (q) => {
    await lockLibrary(q, owner);
    if (
      connection &&
      !(
        await q("SELECT 1 FROM profile_connections WHERE profile=$1 AND connection=$2 FOR SHARE", [
          owner,
          connection,
        ])
      ).length
    )
      throw new Failure(409, "Connection removed");
    await q("CREATE TEMP TABLE affected(media integer PRIMARY KEY) ON COMMIT DROP");
    if ("revision" in edit) {
      const [row] = await q(
        "SELECT id FROM playlists WHERE id=$1 AND owner=$2 AND revision=$3 AND connection IS NOT DISTINCT FROM $4",
        [id, owner, edit.revision, connection ?? null],
      );
      if (!row) throw new Failure(409, "Playlists changed. Review them again.");
      await q("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1", [id]);
      if ("upload" in edit && edit.append) {
        /* Additive episode cache retains refresh credentials. */
      } else if ("upload" in edit) {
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
        "INSERT INTO playlists(owner,name,connection) VALUES($1,$2,$3) RETURNING id",
        [owner, edit.name, connection ?? null],
      );
      if (!created) throw Error("Missing playlist");
      id = created.id;
    }
    if (id === undefined) throw Error("Missing id");
    if ("upload" in edit) {
      if (edit.parts) await q("UPDATE playlists SET parts=$2 WHERE id=$1", [id, edit.parts]);
      await publish(q, owner, id, edit.upload, "append" in edit && edit.append);
    }
    if (connection)
      await q(
        "UPDATE playlists SET enabled=(SELECT enabled FROM profile_connections WHERE profile=$1 AND connection=$2) WHERE id=$3",
        [owner, connection, id],
      );
    if (connection) {
      const lost = await q<{ id: number }>(
        `SELECT m.id FROM affected a JOIN media m ON m.id=a.media WHERE m.owner=$1 AND m.content_ref IS NOT NULL AND (m.favorite OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL)
      AND NOT EXISTS (SELECT 1 FROM playlist_items i WHERE i.media=m.id)`,
        [owner],
      );
      await retainActivity(
        q,
        lost.map((r) => r.id),
      );
    }
    await reconcile(q);
    if (connection) await reconnectActivity(q, owner);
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
  open: (value: string) => string,
  art: import("./provider-art.ts").Artwork,
) {
  const params = contract.schema(contract.id);
  async function owner(req: FastifyRequest) {
    const user = await current(req);
    if (!user.canImport) throw new Failure(403, "Playlist imports are restricted");
    return user.id;
  }
  app.get("/api/guide/playlists", async (req) => ({
    items: await db.query(
      `SELECT p.id,p.name FROM playlists p WHERE p.owner=$1 AND p.enabled AND EXISTS
    (SELECT 1 FROM active_items i WHERE i.playlist=p.id AND i.kind='live') ORDER BY ${displayOrder} LIMIT 10000`,
      [(await current(req)).id],
    ),
  }));
  const querystring = contract.schema(contract.sectionQuery);
  app.get("/api/playlists/:id/shows", { schema: { params, querystring } }, async (req) => {
    const account = (await current(req)).id;
    const { id } = contract.id.parse(req.params);
    const { q = "", offset = 0, provider } = contract.sectionQuery.parse(req.query);
    const rows = await db.query<{
      ref: string;
      title: string;
      code: string;
      category: string;
      poster: string | null;
    }>(
      `SELECT /* playlist.shows */ t.ref,t.title,t.code,t.category,t.poster,t.provider FROM playlist_shows t JOIN playlists p ON t.playlist=p.id
      WHERE p.owner=$1 AND p.enabled AND p.id=$2 AND (lower(t.title) LIKE lower($3) ESCAPE '!' OR t.provider=$5) AND
      (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
       OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=t.code))
       ORDER BY t.title,t.ref LIMIT 50 OFFSET $4`,
      [account, id, literalPattern(q), offset, provider ?? null],
    );
    return {
      items: rows.map(({ poster, ...show }) => {
        const value = poster ? open(poster) : null;
        const link = value ? art(req, id, value) : null;
        return { ...show, ...(link ? { poster: link } : {}) };
      }),
    };
  });
  app.get("/api/playlists/:id/groups", { schema: { params, querystring } }, async (req) => {
    const account = (await current(req)).id;
    const { id } = contract.id.parse(req.params);
    const { kind, q = "", offset = 0 } = contract.sectionQuery.parse(req.query);
    const [row] = await db.query<{ all: boolean; revision: number }>(
      `SELECT revision,NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind=$3 AND code='') AS "all"
        FROM playlists WHERE id=$1 AND owner=$2`,
      [id, account, kind],
    );
    if (!row) throw new Failure(404, "Unknown playlist");
    const items = await db.query(
      `WITH groups AS (
      SELECT code,category,media FROM lineup WHERE playlist=$1 AND kind=$2
      UNION ALL SELECT code,category,NULL FROM playlist_shows WHERE playlist=$1 AND $2='episode')
      SELECT g.code,min(g.category) AS name,count(*)::int AS entries,
      ($5 OR EXISTS(SELECT 1 FROM lineup_selection s WHERE s.playlist=$1 AND s.kind=$2 AND s.code=g.code)) AS enabled
      FROM groups g LEFT JOIN group_order o ON o.playlist=$1 AND o.kind=$2 AND o.category=g.category
      LEFT JOIN preferred_groups pref ON pref.playlist=$1 AND pref.kind=$2 AND pref.category=g.category
      WHERE strpos(lower(g.category),lower($3))>0 GROUP BY g.code
      ORDER BY min(pref.position) NULLS LAST,min(coalesce(o.position,g.media)),g.code LIMIT 50 OFFSET $4`,
      [id, kind, q, offset, row.all],
    );
    return { ...row, items };
  });
  app.put(
    "/api/playlists/:id/groups",
    { schema: { params, body: contract.schema(contract.sectionChange) } },
    async (req) => {
      const user = await current(req);
      const account = user.id;
      const { id } = contract.id.parse(req.params);
      if (
        !user.canEdit &&
        (
          await db.query(
            "SELECT 1 FROM playlists WHERE id=$1 AND owner=$2 AND connection IS NOT NULL",
            [id, account],
          )
        ).length
      )
        throw new Failure(403, "Profile settings are locked");
      const { kind, revision, code, enabled } = contract.sectionChange.parse(req.body);
      return db.transaction(async (q) => {
        await lockLibrary(q, account);
        const [row] = await q(
          "UPDATE playlists SET revision=revision+1 WHERE id=$1 AND owner=$2 AND revision=$3 AND NOT quick AND (CASE WHEN connection IS NULL THEN $4::boolean ELSE $5::boolean END) RETURNING revision",
          [id, account, revision, user.canImport, user.canEdit],
        );
        if (!row) throw new Failure(409, "Reload the playlist");
        if (code === undefined) {
          await q("DELETE FROM lineup_selection WHERE playlist=$1 AND kind=$2", [id, kind]);
          if (!enabled) await q("INSERT INTO lineup_selection VALUES($1,$2,'')", [id, kind]);
        } else {
          const [custom] = await q(
            "SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind=$2 AND code=''",
            [id, kind],
          );
          if (!custom) {
            await q(
              `INSERT INTO lineup_selection SELECT $1::int,$2::text,code FROM lineup WHERE playlist=$1 AND kind=$2
            UNION SELECT $1,$2,code FROM playlist_shows WHERE playlist=$1 AND $2='episode'
            UNION SELECT $1,$2,''`,
              [id, kind],
            );
          }
          await q(
            enabled
              ? "INSERT INTO lineup_selection VALUES($1,$2,$3) ON CONFLICT DO NOTHING"
              : "DELETE FROM lineup_selection WHERE playlist=$1 AND kind=$2 AND code=$3",
            [id, kind, code],
          );
        }
        await q("CREATE TEMP TABLE affected(media integer PRIMARY KEY) ON COMMIT DROP");
        await q(
          "INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1 AND kind=$2",
          [id, kind],
        );
        await applySelection(q, id);
        await reconcile(q);
        return row;
      });
    },
  );
  app.put("/api/playlists/:id/group-order", { schema: { params } }, async (req) => {
    const user = await current(req);
    if (!user.canEdit) throw new Failure(403, "Profile settings are locked");
    const { id } = contract.id.parse(req.params);
    const parsed = contract.sectionChange
      .pick({ revision: true, kind: true })
      .extend({ direction: z.enum(["earlier", "later", "reset"]), category: z.string().max(256) })
      .safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Choose a playlist group");
    const { direction, revision, kind, category } = parsed.data;
    return db.transaction(async (q) => {
      await lockLibrary(q, user.id);
      const [row] = await q(
        "UPDATE playlists SET revision=revision+1 WHERE id=$1 AND owner=$2 AND revision=$3 AND connection IS NOT NULL RETURNING revision",
        [id, user.id, revision],
      );
      if (!row) throw new Failure(409, "Reload the playlist");
      const groups = await q<{ category: string }>(
        "SELECT g.category FROM group_order g LEFT JOIN preferred_groups p USING(playlist,kind,category) WHERE g.playlist=$1 AND g.kind=$2 ORDER BY p.position NULLS LAST,g.position,g.category",
        [id, kind],
      );
      await q("DELETE FROM preferred_groups WHERE playlist=$1 AND kind=$2", [id, kind]);
      if (direction !== "reset") {
        const names = groups.map((g) => g.category),
          i = names.indexOf(category);
        if (i < 0) throw new Failure(409, "Group unavailable");
        names.splice(i, 1);
        names.splice(Math.max(0, i + (direction === "earlier" ? -1 : 1)), 0, category);
        await q(
          "INSERT INTO preferred_groups SELECT $1,$2,name,pos::int FROM unnest($3::text[]) WITH ORDINALITY AS x(name,pos)",
          [id, kind, names],
        );
      }
      return row;
    });
  });
  for (const assigned of [false, true])
    app.get(assigned ? "/api/profile-playlists" : "/api/playlists", async (req) => {
      const account = assigned ? (await current(req)).id : await owner(req);
      // The picker needs membership and order, never counts across the full library.
      if ((req.query as { picker?: string }).picker === "1")
        return db.query(
          `SELECT p.id,p.name,p.enabled,p.revision,p.handle,p.parts,p.quick,p.connection,
             c.identity AS "connectionRef",c.kind AS "connectionKind"
           FROM playlists p LEFT JOIN connections c ON c.id=p.connection
           WHERE p.owner=$1 ${assigned ? "AND p.connection IS NOT NULL" : ""}
           ORDER BY ${displayOrder}`,
          [account],
        );
      return db.query(
        `SELECT p.id,p.name,p.enabled,p.revision,p.handle,p.parts,p.quick,(SELECT identity FROM connections WHERE id=p.connection) AS "connectionRef",(SELECT kind FROM connections WHERE id=p.connection) AS "connectionKind",p.connection,(count(i.media)+(SELECT count(*) FROM playlist_shows s WHERE s.playlist=p.id))::int AS entries,
        coalesce(bool_and(i.kind='radio'),false) AS "radioOnly"
     FROM playlists p LEFT JOIN playlist_items i ON i.playlist=p.id WHERE p.owner=$1 ${assigned ? "AND p.connection IS NOT NULL" : ""}
     GROUP BY p.id ORDER BY ${displayOrder}`,
        [account],
      );
    });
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
      const result = await ingest(
        db,
        account,
        limitedPlaylist(req),
        seal,
        upload,
        portal,
        contract.playlistParts.parse((req.query as { parts?: number }).parts ?? 15),
      );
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
  const options = {
    schema: {
      querystring: contract.schema(
        contract.playlistRevision.pick({}).extend({ parts: contract.playlistParts.optional() }),
      ),
      consumes: ["text/plain"],
    },
  };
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
