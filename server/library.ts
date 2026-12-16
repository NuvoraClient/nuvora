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
      `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
 SELECT $1,x.fingerprint,x.address,x.title,x.kind,x."group",x."providerId"
 FROM jsonb_to_recordset($2::jsonb) AS x(fingerprint text,address text,title text,kind text,"group" text,"providerId" text)
 WHERE EXISTS(SELECT 1 FROM accounts WHERE id=$1 AND can_import AND NOT disabled)
 ON CONFLICT(owner,fingerprint) DO UPDATE SET title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider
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
