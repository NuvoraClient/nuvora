import type { Source } from "../core/media.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { PlaylistError, parsePlaylist } from "../packages/iptv/m3u.ts";
import { channelTitle } from "./channel-labels.ts";
import { Failure } from "./failure.ts";
import type { GuideItem } from "./guide.ts";
import { shownChannels } from "./hidden-channels.ts";
import { digest } from "./security.ts";

export async function lockLibrary(q: Query, owner: number) {
  const [allowed] = await q("SELECT id FROM profiles WHERE id=$1 FOR UPDATE", [owner]);
  if (!allowed) throw new Failure(403, "Playlist imports are restricted");
}

export async function ingest(
  db: Database,
  owner: number,
  stream: AsyncIterable<Uint8Array> | { files: Source[] },
  seal: (url: string) => string,
  upload?: string,
  portal = false,
  parts = 15,
  connection?: number,
) {
  const stats = { skipped: 0, processed: 0 };
  const batch = new Map<string, Omit<Source, "url"> & { address: string; fingerprint: string }>();
  async function flush() {
    if (!batch.size) return;
    const data = JSON.stringify([...batch.values()]);
    if (upload) {
      await db.query(
        `INSERT INTO playlist_stage(upload,fingerprint,address,metadata,bucket)
         SELECT $1,x->>'fingerprint',x->>'address',x - 'address' - 'fingerprint',(x->>'kind')||':'||coalesce('i:'||(x->>'categoryId'),'n:'||(x->>'group'))
         FROM jsonb_array_elements($2::jsonb) x
         ON CONFLICT(upload,fingerprint,bucket) DO UPDATE SET metadata=excluded.metadata`,
        [upload, data],
      );
    } else {
      await db.transaction(async (q) => {
        await lockLibrary(q, owner);
        const [quick] = await q<{ id: number }>(
          `INSERT INTO playlists(owner,name,quick) VALUES($1,'Imported files',true)
           ON CONFLICT(owner) WHERE quick DO UPDATE SET revision=playlists.revision+1 RETURNING id`,
          [owner],
        );
        await q(
          `WITH input AS (
             SELECT * FROM jsonb_to_recordset($2::jsonb) AS x(fingerprint text,address text,title text,kind text,"group" text,"providerId" text,duration integer,logo text,"archiveDays" integer,"archiveZone" text,series text,season integer,episode integer,connections integer,recordable boolean)
           ), saved AS (INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,duration)
           SELECT $1,x.fingerprint,x.address,x.title,x.kind,x."group",x."providerId",x.duration
           FROM input x
           ON CONFLICT(owner,fingerprint) DO UPDATE SET visible=true,title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration
           RETURNING id,fingerprint)
           INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,recordable)
           SELECT $3,s.id,x.title,x.kind,x."group",x."providerId",x.duration,x.logo,x."archiveDays",x."archiveZone",x.series,x.season,x.episode,x.connections,coalesce(x.recordable,false) FROM saved s JOIN input x USING(fingerprint)
           ON CONFLICT(playlist,media) DO UPDATE SET title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration,logo=excluded.logo,
             archive_days=excluded.archive_days,archive_zone=excluded.archive_zone,series=excluded.series,season=excluded.season,episode=excluded.episode,connections=excluded.connections,recordable=excluded.recordable`,
          [owner, data, quick?.id],
        );
      });
    }
    stats.processed += batch.size;

    batch.clear();
  }
  const input = "files" in stream ? stream.files : parsePlaylist(stream, stats, portal);
  for await (const { url, logo, formats, ...item } of input) {
    if (item.showRef && !upload) throw new PlaylistError("Use a named playlist");
    if (!(parts & { live: 1, vod: 2, episode: 4, radio: 8 }[item.kind])) continue;
    // Keep alternative URLs inside the encrypted address, including during staged imports.
    const address = formats ? JSON.stringify({ url, formats }) : url;
    const fingerprint = digest(`${owner}|${connection ? connection + "|" : ""}${address}`);
    batch.set(
      upload
        ? JSON.stringify([fingerprint, item.kind, item.categoryId ?? item.group])
        : fingerprint,
      {
        ...item,
        ...(item.series ? { series: digest(`${String(owner)}|${item.series}`) } : {}),
        fingerprint,
        address: seal(address),
        ...(logo && !connection ? { logo: seal(`logo:${logo}`) } : {}),
      },
    );
    if (batch.size === 250) await flush();
  }
  await flush();
  if (!stats.processed && !("files" in stream))
    throw new PlaylistError("No supported HTTP or HTTPS entries found");
  // Refresh planner statistics before the first searches on a newly populated library.
  if (!upload && stats.processed >= 5000) await db.query("ANALYZE media");
  return stats;
}

// Keep all shelves on the same database snapshot. Only static SQL fragments
// belong here. The owner is always bound separately from the query text.
export async function home(db: Database, owner: number) {
  const shelf = (condition: string, order: string) => `(
    SELECT COALESCE(jsonb_agg(items),'[]'::jsonb) FROM (
      SELECT id,${channelTitle()} AS title,kind,category AS "group",seconds,favorite,duration,revision,completed AS watched
      FROM media WHERE owner=$1 AND visible AND ${shownChannels()} ${condition} ORDER BY ${order} LIMIT 10
    ) items
  )`;
  const [result] = await db.query<Record<string, GuideItem[]>>(
    `SELECT ${shelf("AND seconds>0 AND kind IN ('vod','episode')", "progress_updated DESC NULLS LAST,id DESC")} AS "continueWatching",
            ${shelf("AND kind='live' AND live_watched IS NOT NULL", "live_watched DESC")} AS "liveHistory",
            ${shelf("AND favorite", "id DESC")} AS favorites,
            ${shelf("", "id DESC")} AS recent`,
    [owner],
  );
  return result;
}
