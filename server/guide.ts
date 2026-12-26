import { z } from "zod";
import type * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { directAddress } from "../packages/providers/direct.ts";
import { channelGroupFilter } from "./channel-groups.ts";
import { channelTitle } from "./channel-labels.ts";
import { Failure } from "./failure.ts";
import { shownChannels } from "./hidden-channels.ts";
import { lockLibrary } from "./library.ts";
import { token } from "./security.ts";

const text = (size: number) =>
  z
    .string()
    .max(size)
    .refine((v) => v.isWellFormed() && !v.includes("\0"));
const instant = z.int().min(0).max(253402300799);
const programme = z
  .strictObject({
    channel: text(256).refine((v) => v.trim().length > 0),
    start: instant,
    stop: instant,
    title: text(256).refine((v) => v.trim().length > 0),
    description: text(512),
    artwork: text(2048).optional(),
  })
  .refine((v) => v.stop > v.start && v.stop - v.start <= 604800);
const end = z.strictObject({ end: z.int().positive() });
const invalid = () => new Failure(422, "Incomplete or invalid guide");

// A successful HTTP close alone does not mean the client finished parsing XML.
async function* records(stream: AsyncIterable<Buffer>) {
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let tail = "";
  let count = 0;
  let done = false;
  function decode(chunk?: Buffer) {
    try {
      return chunk ? decoder.decode(chunk, { stream: true }) : decoder.decode();
    } catch {
      throw invalid();
    }
  }
  for await (const chunk of stream) {
    for (let i = 0; i < chunk.length; i += 65536) {
      const lines = (tail + decode(chunk.subarray(i, i + 65536))).split("\n");
      tail = lines.pop() ?? "";
      if (tail.length > 8192) throw invalid();
      for (const line of lines) {
        if (done || line.length > 8192) throw invalid();
        let data: unknown;
        try {
          data = JSON.parse(line);
        } catch {
          throw invalid();
        }
        if (data && typeof data === "object" && "end" in data) {
          const marker = end.safeParse(data);
          if (!marker.success || marker.data.end !== count) throw invalid();
          done = true;
          continue;
        }
        const item = programme.safeParse(data);
        if (!item.success) throw invalid();
        count++;
        yield item.data;
      }
    }
  }
  if (!done || tail + decode()) throw invalid();
}

export async function publishGuide(
  db: Database,
  owner: number,
  id: number,
  revision: number,
  stream: AsyncIterable<Buffer>,
  seal: (value: string) => string,
  keepUnmatched = false,
  managed?: { owner: number; id: number; revision: number }[],
) {
  const params = [id, owner, revision];
  const condition = "id=$1 AND owner=$2 AND revision=$3";
  const stale = () => new Failure(409, "Review the playlist again");
  if (!(await db.query(`SELECT 1 FROM playlists WHERE ${condition}`, params)).length) throw stale();
  const upload = token();
  await db.query("DELETE FROM guide_stage WHERE expires<=now()");
  const batch: z.infer<typeof programme>[] = [];
  let total = 0;
  async function flush() {
    if (!batch.length) return;
    await db.query(
      `INSERT INTO guide_stage(upload,channel,starts,ends,title,description,artwork)
      SELECT $1,channel,"start",stop,title,description,artwork
      FROM jsonb_to_recordset($2::jsonb) AS x(channel text,"start" bigint,stop bigint,title text,description text,artwork text)
      ON CONFLICT DO NOTHING`,
      [upload, JSON.stringify(batch)],
    );
    total += batch.length;
    batch.length = 0;
  }
  try {
    for await (const row of records(stream)) {
      if (row.artwork !== undefined) {
        const url = directAddress(row.artwork);
        const valid =
          url?.protocol === "https:" &&
          url.port !== "0" &&
          !row.artwork.includes("#") &&
          url.href.length <= 2048;
        row.artwork = managed
          ? url
            ? seal("managed-art:" + url.href)
            : undefined
          : valid
            ? seal(artworkTag(owner, id, row.start, row.channel) + url.href)
            : undefined;
      }
      batch.push(row);
      if (batch.length === 500) await flush();
    }
    await flush();
    return await db.transaction(async (q) => {
      let matched = 0;
      for (const { owner: profile, id: list, revision: expected } of managed ?? [
        { owner, id, revision },
      ]) {
        await lockLibrary(q, profile);
        const [updated] = await q(
          `UPDATE playlists SET revision=revision+1 WHERE ${condition} RETURNING id`,
          [list, profile, expected],
        );
        if (!updated) throw stale();

        await q("DELETE FROM programmes WHERE playlist=$1", [list]);
        const [saved] = await q<{ processed: number }>(
          `WITH inserted AS (
        INSERT INTO programmes(playlist,channel,starts,ends,title,description,artwork)
        SELECT $1,s.channel,s.starts,s.ends,s.title,s.description,s.artwork FROM guide_stage s
        WHERE s.upload=$2 AND ($3::boolean OR EXISTS(SELECT 1 FROM playlist_items i
          WHERE i.playlist=$1 AND i.kind='live' AND i.provider=s.channel)
          OR EXISTS(SELECT 1 FROM guide_settings x WHERE x.playlist=$1 AND x.channel=s.channel))
        RETURNING 1)
        SELECT count(*)::int AS processed FROM inserted`,
          [list, upload, keepUnmatched],
        );
        if (!saved?.processed) throw new Failure(422, "No matching guide entries");
        matched += saved.processed;
      }
      return { processed: matched, skipped: total * (managed?.length ?? 1) - matched };
    });
  } finally {
    await db.query("DELETE FROM guide_stage WHERE upload=$1", [upload]);
  }
}

type GuideTarget = z.infer<typeof contract.guideTarget>;

export async function guideSettings(
  db: Database,
  owner: number,
  target: GuideTarget,
  options: z.infer<typeof contract.guideIds>,
) {
  const [settings] = await db.query(
    `
    SELECT p.revision,i.provider,s.channel,coalesce(s.minutes,0) AS minutes
    FROM playlists p JOIN active_items i ON i.playlist=p.id
    LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
    WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND i.media=$3 AND i.kind='live'`,
    [target.id, owner, target.media],
  );
  if (!settings) throw new Failure(404, "Live channel not found");
  const rows = await db.query<{ channel: string }>(
    `
    SELECT DISTINCT g.channel FROM programmes g JOIN playlists p ON p.id=g.playlist
    WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND g.channel>$3
      AND strpos(lower(g.channel),lower($4))>0
    ORDER BY g.channel LIMIT 51`,
    [target.id, owner, options.after ?? "", options.q ?? ""],
  );
  return { ...settings, ids: rows.slice(0, 50).map((r) => r.channel), more: rows.length > 50 };
}

export async function saveGuideSettings(
  db: Database,
  owner: number,
  target: GuideTarget,
  edit: z.infer<typeof contract.guideEdit>,
) {
  if (
    edit.channel !== null &&
    (!edit.channel.trim() || !edit.channel.isWellFormed() || edit.channel.includes("\0"))
  )
    throw new Failure(400, "Invalid guide channel ID");
  return db.transaction(async (q) => {
    await lockLibrary(q, owner);
    const [updated] = await q(
      `UPDATE playlists p SET revision=revision+1
      WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND p.revision=$3 AND EXISTS(
      SELECT 1 FROM active_items i WHERE i.playlist=p.id AND i.media=$4 AND i.kind='live')
      RETURNING revision`,
      [target.id, owner, edit.revision, target.media],
    );
    if (!updated) throw new Failure(409, "Review the channel again");
    const keys = [target.id, target.media];
    if (edit.channel === null && edit.minutes === 0)
      await q("DELETE FROM guide_settings WHERE playlist=$1 AND media=$2", keys);
    else
      await q(
        `INSERT INTO guide_settings(playlist,media,channel,minutes) VALUES($1,$2,$3,$4)
      ON CONFLICT(playlist,media) DO UPDATE SET channel=excluded.channel,minutes=excluded.minutes`,
        [...keys, edit.channel, edit.minutes],
      );
    return updated;
  });
}

function artworkTag(owner: number, playlist: number, start: number, channel: string) {
  return `art:${JSON.stringify([owner, playlist, start, channel])}:`;
}

function programmeSource(playlist?: number) {
  return `WITH source AS (
      SELECT p.id AS playlist,i.archive_days,i.archive_zone,coalesce(x.channel,i.provider) AS channel,coalesce(x.minutes,0)*60 AS delta
      FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
      LEFT JOIN guide_settings x ON x.media=i.media AND x.playlist=i.playlist
      WHERE m.owner=$1 AND p.owner=m.owner AND m.visible AND p.enabled AND m.id=$2 AND i.kind='live'
        AND ${playlist ? "p.id=$4" : "m.kind='live'"} AND ${shownChannels(playlist ? "i." : "m.", "m.")}
      ORDER BY p.quick DESC,p.id LIMIT 1
    )`;
}

export async function replayZone(
  q: Query,
  owner: number,
  media: number,
  { start, stop, title, playlist }: z.infer<typeof contract.replay>,
) {
  const [row] = await q<{
    archive_days: number | null;
    archive_zone: string | null;
    stop: string;
    title: string;
  }>(
    `${programmeSource(playlist)}
     SELECT s.archive_days,s.archive_zone,g.ends+s.delta AS stop,g.title
     FROM source s JOIN programmes g ON g.playlist=s.playlist AND g.channel=s.channel
     WHERE g.starts=$3::bigint-s.delta`,
    playlist ? [owner, media, start, playlist] : [owner, media, start],
  );
  const now = Math.floor(Date.now() / 1000);
  if (
    !row?.archive_days ||
    !row.archive_zone ||
    stop !== Number(row.stop) ||
    title !== row.title ||
    stop > now ||
    start < now - row.archive_days * 86400
  )
    throw new Failure(404, "Replay unavailable");
  return row.archive_zone;
}

// Only the selected programme can trigger a lookup. Keep titles inside the
// profile and decline ambiguous remakes or a movie and show with the same name.
async function libraryPoster(db: Database, owner: number, title: string) {
  const rows = await db.query<{ playlist: number; image: string }>(
    `
    WITH matches AS (
      SELECT i.playlist,i.title,i.logo AS image,'movie' AS kind FROM active_items i
        JOIN playlists p ON p.id=i.playlist JOIN media m ON m.id=i.media
        WHERE p.owner=$1 AND p.enabled AND m.owner=$1 AND m.visible AND i.kind='vod'
          AND i.logo IS NOT NULL AND guide_art_title(i.title)=guide_art_title($2)
      UNION ALL
      SELECT s.playlist,s.title,s.poster,'show' FROM playlist_shows s JOIN playlists p ON p.id=s.playlist
        WHERE p.owner=$1 AND p.enabled AND s.poster IS NOT NULL AND guide_art_title(s.title)=guide_art_title($2)
          AND (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
          OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=s.code))
    )
    SELECT DISTINCT ON(kind,lower(btrim(title))) playlist,image FROM matches
      WHERE lower(btrim($2))=guide_art_title($2) OR lower(btrim(title))=lower(btrim($2))
      ORDER BY kind,lower(btrim(title)),playlist LIMIT 2`,
    [owner, title],
  );
  return rows.length === 1 ? rows[0] : undefined;
}

// Resolve the preferred source before joining the listing. Never borrow art from a lower priority feed.
export async function programmeArtwork(
  db: Database,
  owner: number,
  { media, playlist, start, library }: z.infer<typeof contract.guideArtwork>,
  open: (value: string) => string,
  art?: (playlist: number, value: string) => string | null,
) {
  const [row] = await db.query<{
    playlist: number;
    channel: string;
    starts: number;
    stop: number;
    title: string;
    artwork: string | null;
  }>(
    `
    ${programmeSource(playlist)}
    SELECT g.playlist,g.channel,g.starts,g.ends+s.delta AS stop,g.title,g.artwork
    FROM source s JOIN programmes g ON g.playlist=s.playlist AND g.channel=s.channel
    WHERE g.starts=$3::bigint-s.delta`,
    playlist ? [owner, media, start, playlist] : [owner, media, start],
  );
  if (!row) throw new Failure(404, "Programme artwork unavailable");
  if (library) {
    const match = await libraryPoster(db, owner, row.title);
    const url = match ? art?.(match.playlist, open(match.image)) : null;
    return { title: row.title, stop: Number(row.stop), url: url ?? null };
  }
  if (!row.artwork) throw new Failure(404, "Programme artwork unavailable");
  const tag = artworkTag(owner, row.playlist, Number(row.starts), row.channel);
  const link = open(row.artwork);
  const managed = link.startsWith("managed-art:") ? art?.(row.playlist, link) : null;
  if (managed) return { title: row.title, stop: Number(row.stop), url: managed };
  if (!link.startsWith(tag)) throw new Failure(404, "Programme artwork unavailable");
  return { title: row.title, stop: Number(row.stop), url: link.slice(tag.length) };
}

type Listing = Omit<z.infer<typeof programme>, "channel" | "artwork"> & {
  hasArtwork?: boolean;
  archiveDays?: number;
};

export type GuideItem = {
  id: number;
  kind: string;
  playlistName?: string;
  logoVersion?: number;
  guide?: Listing[];
};
// Match one enabled source per live channel. A shared stream can have different
// identifiers in each playlist. Read the entire visible page in one query.
export async function attachGuide(
  db: Database,
  owner: number,
  items: GuideItem[],
  playlist?: number,
  start?: number,
  nowNext = start === undefined,
) {
  const ids = items.filter((item) => item.kind === "live").map((item) => item.id);
  if (!ids.length) return;
  // Imported programmes last at most seven days. Bound the lookback so a
  // broadcast crossing the left edge is visible without scanning all history.
  const schedule = nowNext
    ? `
      (SELECT starts+c.delta AS start,ends+c.delta AS stop,title,description,nullif(artwork IS NOT NULL,false) AS "hasArtwork",c.archive_days AS "archiveDays" FROM programmes
        WHERE playlist=c.playlist AND channel=c.provider AND starts BETWEEN c.instant-604800 AND c.instant AND ends>c.instant
        ORDER BY starts DESC LIMIT 1)
      UNION ALL
      (SELECT starts+c.delta,ends+c.delta,title,description,nullif(artwork IS NOT NULL,false),c.archive_days FROM programmes
        WHERE playlist=c.playlist AND channel=c.provider AND starts>c.instant
        ORDER BY starts LIMIT 1)
`
    : `
      SELECT starts+c.delta AS start,ends+c.delta AS stop,title,description,nullif(artwork IS NOT NULL,false) AS "hasArtwork",c.archive_days AS "archiveDays" FROM programmes
      WHERE playlist=c.playlist AND channel=c.provider
        AND starts>c.instant-604800 AND starts<c.instant+10800 AND ends>c.instant
      ORDER BY starts LIMIT 48`;
  const rows = await db.query<{
    media: number;
    name: string;
    guide: Listing[] | null;
    revision: number | null;
  }>(
    `
    WITH /* guide.schedule */ channels AS (
      SELECT DISTINCT ON(i.media) i.media,i.playlist,p.name,i.archive_days,coalesce(s.channel,i.provider) AS provider,
        coalesce(s.minutes,0)*60 AS delta,$4::bigint-coalesce(s.minutes,0)*60 AS instant
      FROM active_items i JOIN playlists p ON p.id=i.playlist
      LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
      WHERE p.owner=$1 AND p.enabled AND i.media=ANY($2::int[]) AND i.kind='live'
        AND ($3::int IS NULL OR p.id=$3)
      ORDER BY i.media,p.quick DESC,p.id
    )
    SELECT c.media,c.name,l.revision,(SELECT jsonb_strip_nulls(jsonb_agg(g ORDER BY g.start)) FROM (${schedule}) g) AS guide
    FROM channels c LEFT JOIN channel_logos l ON l.media=c.media AND l.pixels IS NOT NULL`,
    [owner, ids, playlist ?? null, start ?? Math.floor(Date.now() / 1000)],
  );
  const channels = new Map(rows.map((row) => [row.media, row]));
  for (const item of items) {
    if (item.kind !== "live") continue;
    const channel = channels.get(item.id);
    if (channel) item.playlistName = channel.name;
    if (channel?.revision) item.logoVersion = channel.revision;
    if (start !== undefined || channel?.guide) item.guide = channel?.guide ?? [];
  }
}

export async function guideGroups(
  db: Database,
  owner: number,
  scope: z.infer<typeof contract.guideGroups>,
) {
  // Seek to the first visible channel in each category using source_groups.
  // Favourites are sparse, so start those requests from the favourite media instead.
  const allowed = `m.owner=$1 AND m.visible AND i.kind='live'
    AND ($2::integer IS NOT NULL OR (m.kind='live' AND m.category=i.category))
    AND ${shownChannels("i.", "m.")}`;
  function next(previous: boolean) {
    return `SELECT i.category AS name,i.media AS first_id FROM active_items i
      JOIN LATERAL (SELECT 1 FROM media m WHERE m.id=i.media AND ${allowed} LIMIT 1) matched ON true
      WHERE i.kind='live' AND i.playlist=${previous ? "g.id AND i.category>g.name" : "p.id"}
      ORDER BY i.category,i.media LIMIT 1`;
  }
  const channels = scope.favorites
    ? `
    SELECT p.id,i.category,min(i.media) FROM playlists p JOIN active_items i ON i.playlist=p.id
    JOIN media m ON m.id=i.media
    WHERE p.owner=$1 AND p.enabled AND ($2::int IS NULL OR p.id=$2) AND m.favorite AND ${allowed}
    GROUP BY p.id,i.category`
    : `
    SELECT p.id,c.name,c.first_id FROM playlists p CROSS JOIN LATERAL (${next(false)}) c
      WHERE p.owner=$1 AND p.enabled AND ($2::int IS NULL OR p.id=$2)
    UNION ALL
    SELECT g.id,c.name,c.first_id FROM channels g CROSS JOIN LATERAL (${next(true)}) c`;
  const rows = await db.query<{ name: string }>(
    `WITH RECURSIVE /* guide.groups */ channels(id,name,first_id) AS (${channels}), visible AS (
       SELECT g.name,coalesce(p.display_position,0) AS priority,g.id,
          coalesce(pref.position::bigint-10000000000,o.position,g.first_id) AS position,g.first_id
       FROM channels g JOIN playlists p ON p.id=g.id
       LEFT JOIN preferred_groups pref ON pref.playlist=g.id AND pref.kind='live' AND pref.category=g.name
       LEFT JOIN group_order o ON o.playlist=g.id AND o.kind='live' AND o.category=g.name
     ), firsts AS (
       SELECT DISTINCT ON(name) * FROM visible ORDER BY name,priority,id DESC,position,first_id
     ), ordered AS (
       SELECT name,row_number() OVER(ORDER BY priority,id DESC,position,first_id) AS ordinal FROM firsts
     )
     SELECT name FROM ordered WHERE ($3::text IS NULL OR ordinal>(SELECT ordinal FROM ordered WHERE name=$3))
       AND strpos(lower(name),lower($4))>0
     ORDER BY ordinal LIMIT 51`,
    [owner, scope.playlist ?? null, scope.afterGroup ?? null, scope.q ?? ""],
  );
  return { groups: rows.slice(0, 50).map((row) => row.name), more: rows.length > 50 };
}

// Channel names are searchable even when a station has no programme data.
export async function searchChannels(
  db: Database,
  owner: number,
  scope: z.infer<typeof contract.guideChannels>,
) {
  const values: unknown[] = [owner, scope.after ?? 0, scope.q];
  const labels = scope.playlist === undefined ? "m." : "i.";
  const title = channelTitle(labels, "m.");
  const membership =
    scope.playlist === undefined
      ? ""
      : `JOIN active_items i ON i.media=m.id AND i.playlist=$${values.push(scope.playlist)}
     JOIN playlists p ON p.id=i.playlist AND p.owner=m.owner AND p.enabled`;
  const group =
    scope.group === undefined ? "" : `AND ${labels}category=$${values.push(scope.group)}`;
  const rows = await db.query(
    `SELECT m.id,${title} AS channel FROM media m ${membership}
      WHERE m.owner=$1 AND m.id>$2 AND m.visible AND ${labels}kind='live'
        AND ${shownChannels(labels, "m.")} ${scope.favorites ? "AND m.favorite" : ""}
        ${group} ${channelGroupFilter("m.id", scope.customGroup, values)}
        AND (strpos(lower(${labels}title),lower($3))>0 OR strpos(lower(${title}),lower($3))>0)
      ORDER BY m.id LIMIT 51`,
    values,
  );
  return { items: rows.slice(0, 50), more: rows.length > 50 };
}

export async function searchGuide(
  db: Database,
  owner: number,
  scope: z.infer<typeof contract.guideSearch>,
) {
  const words = scope.q.match(/[\p{L}\p{N}]+/gu);
  if (!words || (scope.afterStart === undefined) !== (scope.afterChannel === undefined))
    throw new Failure(400, "Enter a programme title and a valid cursor");
  const values: unknown[] = [owner, words.map((word) => `${word}:*`).join(" & ")];
  const scoped = scope.playlist !== undefined;
  const labels = scoped ? "i" : "m";
  // A shared URL may refer to different guide IDs in different playlists.
  // Search only the source the grid would use for that channel.
  const source = scoped ? `i.playlist=$${values.push(scope.playlist)}` : "m.kind='live'";
  const group =
    scope.group === undefined ? "" : `AND ${labels}.category=$${values.push(scope.group)}`;
  const personal = channelGroupFilter("m.id", scope.customGroup, values);
  const channels = `WITH channels AS (
      SELECT DISTINCT ON (m.id) m.id,${channelTitle(scoped ? "i." : "m.", "m.")} AS channel,i.playlist,
        coalesce(s.channel,i.provider) AS provider,coalesce(s.minutes,0)*60 AS delta
      FROM active_items i JOIN playlists p ON p.id=i.playlist
      JOIN media m ON m.id=i.media AND m.owner=p.owner
      LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
      WHERE p.owner=$1 AND p.enabled AND m.visible AND i.kind='live'
        AND ${source} AND ${shownChannels(scoped ? "i." : "m.", "m.")} ${scope.favorites ? "AND m.favorite" : ""} ${group} ${personal}
      ORDER BY m.id,p.quick DESC,p.id
    )`;
  const select = `SELECT c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop`;
  let after = "";
  let from = "";
  let through = "start=(SELECT min(start) FROM heads)";
  if (scope.afterStart !== undefined) {
    const time = "$" + values.push(scope.afterStart) + "::bigint";
    const channel = "$" + values.push(scope.afterChannel) + "::int";
    // A broad prefix can match millions of programmes. When enough channels
    // share the cursor time, the next page is already determined by ID.
    // Probe a bounded prefix in channel order using the existing primary key.
    const tied = await db.query(
      `${channels}
       /* guide.ties */ ${select}
       FROM (SELECT * FROM channels WHERE id>${channel} ORDER BY id LIMIT 512) c
       JOIN LATERAL (
         SELECT title, starts, ends FROM programmes
         WHERE playlist=c.playlist AND channel=c.provider AND starts=${time}-c.delta LIMIT 1
       ) g ON true
       WHERE to_tsvector('simple',g.title) @@ to_tsquery('simple',$2)
       ORDER BY c.id LIMIT 51`,
      values,
    );
    if (tied.length === 51) return { items: tied.slice(0, 50), more: true };
    after = `AND (g.starts+c.delta,c.id)>(${time},${channel})`;
    // Include any remaining ties and the earliest later start. The primary
    // key permits only one programme per channel at the cursor instant.
    from = `AND starts>=${time}-c.delta`;
    through = `(start>${time} OR id>${channel}) AND start<=(SELECT min(start) FROM heads WHERE start>${time})`;
  }
  if (words.length === 1) {
    // A broad prefix may match the entire guide. A page is final only when
    // every visible channel was checked through the same corrected time.
    const first = await db.query(
      `${channels},
       bounded AS MATERIALIZED (SELECT * FROM channels LIMIT 4097),
       heads AS MATERIALIZED (
         ${select}
         FROM bounded c JOIN LATERAL (
           SELECT title, starts, ends FROM programmes
           WHERE playlist=c.playlist AND channel=c.provider ${from} ORDER BY starts LIMIT ${from ? 2 : 1}
         ) g ON true WHERE (SELECT count(*) FROM bounded)<=4096
       )
       SELECT /* guide.heads */ * FROM heads WHERE ${through}
         AND to_tsvector('simple',title) @@ to_tsquery('simple',$2)
       ORDER BY start,id LIMIT 51`,
      values,
    );
    if (first.length === 51) return { items: first.slice(0, 50), more: true };
  }
  // With stale statistics avoid repeating the full title scan per channel.
  const rows = await db.transaction(async (query) => {
    await query("SET LOCAL enable_nestloop = off");
    return query(
      `${channels}
    /* guide.search */ ${select}
    FROM programmes g JOIN channels c ON c.playlist=g.playlist AND c.provider=g.channel
    WHERE to_tsvector('simple',g.title) @@ to_tsquery('simple',$2) ${after}
    ORDER BY g.starts+c.delta,c.id LIMIT 51`,
      values,
    );
  });
  return { items: rows.slice(0, 50), more: rows.length > 50 };
}
