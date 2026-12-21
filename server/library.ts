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
  knownProvider?: string,
) {
  const provider =
    knownProvider ??
    (connection
      ? (
          await db.query<{ kind: string }>("SELECT kind FROM connections WHERE id=$1", [connection])
        )[0]?.kind
      : undefined);
  const stats = { skipped: 0, processed: 0 };
  const batch = new Map<
    string,
    Omit<Source, "url"> & { address: string; fingerprint: string; contentRef?: string }
  >();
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
             SELECT * FROM jsonb_to_recordset($2::jsonb) AS x(fingerprint text,address text,title text,kind text,"group" text,"providerId" text,duration integer,logo text,"archiveDays" integer,"archiveZone" text,series text,season integer,episode integer,connections integer)
           ), saved AS (INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,duration)
           SELECT $1,x.fingerprint,x.address,x.title,x.kind,x."group",x."providerId",x.duration
           FROM input x
           ON CONFLICT(owner,fingerprint) DO UPDATE SET visible=true,title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration
           RETURNING id,fingerprint)
           INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections)
           SELECT $3,s.id,x.title,x.kind,x."group",x."providerId",x.duration,x.logo,x."archiveDays",x."archiveZone",x.series,x.season,x.episode,x.connections FROM saved s JOIN input x USING(fingerprint)
           ON CONFLICT(playlist,media) DO UPDATE SET title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration,logo=excluded.logo,
             archive_days=excluded.archive_days,archive_zone=excluded.archive_zone,series=excluded.series,season=excluded.season,episode=excluded.episode,connections=excluded.connections`,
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
        ...(provider ? { contentRef: sourceKey(provider, url, item) } : {}),
        address: seal(address),
        ...(logo ? { logo: seal((connection ? "managed-art:" : "logo:") + logo) } : {}),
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
    SELECT COALESCE(jsonb_agg(CASE WHEN items."movieId" IS NULL THEN to_jsonb(items)-'movieId' ELSE to_jsonb(items) END),'[]'::jsonb) FROM (
      SELECT id,${channelTitle()} AS title,kind,category AS "group",seconds,favorite,duration,revision,completed AS watched,
        CASE WHEN kind='vod' AND provider ~ '^tt[0-9]{7,10}$' THEN provider END AS "movieId"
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

// Do not persist a provider URL in retained activity. Only reconnect unambiguous records.
function sourceKey(provider: string, url: string, item: Omit<Source, "url">) {
  const target = URL.parse(url);
  const title = item.title.normalize("NFC").trim().toLowerCase();
  const path = target?.pathname.replace(/^\/(live|movie|series)\/[^/]+\/[^/]+\//, "/$1/");
  const resource = target?.hostname ? [target.origin, path] : url;
  return digest(
    JSON.stringify([
      provider,
      resource,
      item.kind,
      // These servers identify the file in its path. Keep the existing
      // activity key stable across enrichment or corrections of catalog IDs.
      provider === "jellyfin" || provider === "emby" ? "" : item.providerId,
      title,
      item.season,
      item.episode,
    ]),
  );
}

export async function retainActivity(q: Query, ids: number[]) {
  if (!ids.length) return;
  await q(
    `INSERT INTO retained_activity(owner,content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched)
 SELECT m.owner,m.content_ref,m.title,m.kind,m.favorite,m.seconds,m.completed,m.progress_updated,m.live_watched
 FROM media m WHERE m.id=ANY($1::int[]) AND m.content_ref IS NOT NULL
 AND (m.favorite OR m.progress_updated IS NOT NULL OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL)
 AND NOT EXISTS(SELECT 1 FROM media other WHERE other.owner=m.owner AND other.content_ref=m.content_ref AND other.id<>m.id)
 ON CONFLICT(owner,content_ref) DO UPDATE SET favorite=excluded.favorite,seconds=excluded.seconds,completed=excluded.completed,progress_updated=excluded.progress_updated,live_watched=excluded.live_watched`,
    [ids],
  );
}

export async function reconnectActivity(q: Query, owner: number) {
  await q(
    `WITH matched AS (
 SELECT a.*,m.id FROM retained_activity a JOIN media m USING(owner,content_ref)
 WHERE a.owner=$1 AND m.progress_updated IS NULL AND NOT m.favorite AND m.live_watched IS NULL
 AND NOT EXISTS (SELECT 1 FROM media other WHERE other.owner=m.owner AND other.content_ref=m.content_ref AND other.id<>m.id)
 ), updated AS (
 UPDATE media m SET favorite=a.favorite,seconds=a.seconds,completed=a.completed,progress_updated=a.progress_updated,
 live_watched=CASE WHEN NOT EXISTS (SELECT 1 FROM media b WHERE b.owner=$1 AND b.live_watched=a.live_watched) THEN a.live_watched END,
 revision=m.revision+1 FROM matched a WHERE m.id=a.id RETURNING m.content_ref)
 DELETE FROM retained_activity WHERE owner=$1 AND content_ref IN (SELECT content_ref FROM updated)`,
    [owner],
  );
}
