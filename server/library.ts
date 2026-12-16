import type { Source } from "../core/media.ts";
import type { Database } from "../packages/database/index.ts";
import { PlaylistError, parsePlaylist } from "../packages/iptv/m3u.ts";
import { digest } from "./security.ts";

export async function ingest(
  db: Database,
  owner: number,
  stream: AsyncIterable<Uint8Array>,
  seal: (url: string) => string,
) {
  const stats = { skipped: 0, processed: 0 };
  const batch = new Map<string, Omit<Source, "url"> & { address: string; fingerprint: string }>();
  async function flush() {
    if (!batch.size) return;
    const rows = await db.query(
      `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,duration)
 SELECT $1,x.fingerprint,x.address,x.title,x.kind,x."group",x."providerId",x.duration
 FROM jsonb_to_recordset($2::jsonb) AS x(fingerprint text,address text,title text,kind text,"group" text,"providerId" text,duration integer)
 WHERE EXISTS(SELECT 1 FROM accounts WHERE id=$1 AND can_import AND NOT disabled)
 ON CONFLICT(owner,fingerprint) DO UPDATE SET title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration
 RETURNING id`,
      [owner, JSON.stringify([...batch.values()])],
    );
    if (!rows.length) throw new PlaylistError("Import permission changed");
    stats.processed += rows.length;
    batch.clear();
  }
  for await (const { url, ...item } of parsePlaylist(stream, stats)) {
    const fingerprint = digest(`${owner}|${url}`);
    batch.set(fingerprint, { ...item, fingerprint, address: seal(url) });
    if (batch.size === 250) await flush();
  }
  await flush();
  if (!stats.processed) throw new PlaylistError("No supported HTTP or HTTPS entries found");
  // Refresh planner statistics before the first searches on a newly populated library.
  if (stats.processed >= 5000) await db.query("ANALYZE media");
  return stats;
}

// Keep all three shelves on the same database snapshot. Only static SQL fragments
// belong here. The owner is always bound separately from the query text.
export async function home(db: Database, owner: number) {
  const shelf = (condition: string, order: string) => `(
    SELECT COALESCE(jsonb_agg(items),'[]'::jsonb) FROM (
      SELECT id,title,kind,category AS "group",seconds,favorite,duration,revision
      FROM media WHERE owner=$1 ${condition} ORDER BY ${order} LIMIT 10
    ) items
  )`;
  const [result] = await db.query(
    `SELECT ${shelf("AND seconds>0 AND kind IN ('vod','episode')", "progress_updated DESC NULLS LAST,id DESC")} AS "continueWatching",
            ${shelf("AND favorite", "id DESC")} AS favorites,
            ${shelf("", "id DESC")} AS recent`,
    [owner],
  );
  return result;
}
