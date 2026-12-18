import type { episodeStart } from "../packages/api/contracts.ts";
import type { Query } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";

type Anchor = {
  kind: string;
  playlist: number;
  series: string | null;
  season: number;
  episode: number;
  title: string;
};

// Called inside playback authorization with the account locked against refreshes.
export async function episodes(
  q: Query,
  owner: number,
  id: number,
  request: ReturnType<typeof episodeStart.parse>,
) {
  async function anchor(media: number, playlist?: number) {
    const [item] = await q<Anchor>(
      `SELECT i.playlist,i.series,i.season,i.episode,i.title,i.kind
       FROM playlist_items i JOIN playlists p ON p.id=i.playlist
       WHERE i.media=$1 AND p.owner=$2 AND p.enabled AND ($3::integer IS NULL OR p.id=$3)
       ORDER BY p.quick DESC,p.id LIMIT 1`,
      [media, owner, playlist ?? null],
    );
    if (item?.kind !== "episode")
      throw new Failure(412, "Episode unavailable. Refresh the library.");
    return item;
  }
  async function adjacent(item: Anchor, media: number, next: boolean) {
    if (!item.series) return null;
    const order = next ? "ASC" : "DESC";
    const [target] = await q<{ id: number; playlist: number; title: string }>(
      `SELECT i.media AS id,i.playlist,i.title,i.season,i.episode FROM playlist_items i
       JOIN playlists p ON p.id=i.playlist
       WHERE i.series=$1 AND (i.season,i.episode) ${next ? ">" : "<"} ($2,$3)
       AND i.media<>$4 AND p.owner=$5 AND p.enabled AND i.kind='episode'
       ORDER BY i.season ${order},i.episode ${order},i.media,p.quick DESC,p.id LIMIT 1`,
      [item.series, item.season, item.episode, media, owner],
    );
    return target ?? null;
  }

  const item = await anchor(id, request.playlist);
  if (item.title !== request.title) throw new Failure(412, "Episode changed. Refresh the library.");
  const from = request.from;
  if (from) {
    const source = await anchor(from.id, from.playlist);
    const target = await adjacent(source, from.id, from.direction === "next");
    if (target?.id !== id || target.playlist !== item.playlist)
      throw new Failure(412, "Episode order changed. Refresh the library.");
  }
  return {
    playlist: item.playlist,
    previous: await adjacent(item, id, false),
    next: await adjacent(item, id, true),
  };
}
