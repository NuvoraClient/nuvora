import type { Query } from "../packages/database/index.ts";
import { providerTracks } from "../packages/providers/tracks.ts";
import type { ProviderJson } from "../packages/providers/transport.ts";
import { decrypt } from "./connections.ts";
import { Failure } from "./failure.ts";
import { digest } from "./security.ts";

// Resolve exclusively from the visible membership. A client cannot supply
// an upstream address, provider item ID or credentials to this route.
export async function sourceTracks(
  q: Query,
  owner: number,
  id: number,
  open: (value: string) => string,
  request: ProviderJson,
) {
  const [row] = await q<{
    id: number;
    kind: string;
    lan: boolean;
    secret: string;
    address: string;
    provider: string;
    playlist: number;
    series: string | null;
    title: string;
  }>(
    `SELECT c.id,c.kind,c.lan,c.secret,m.address,i.provider,i.playlist,i.series,i.title
 FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
 JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
 WHERE m.owner=$1 AND p.owner=$1 AND m.id=$2 AND m.visible AND p.enabled AND x.enabled
 AND i.kind IN ('vod','episode') AND c.kind IN ('jellyfin','emby','plex','xtream') AND c.mode<>'direct'
 ORDER BY p.quick DESC,p.id LIMIT 1`,
    [owner, id],
  );
  if (!row) throw new Failure(404, "Media unavailable");
  let show: string | undefined;
  if (row.kind === "xtream" && row.series) {
    const candidates = await q<{ ref: string }>(
      `SELECT ref FROM playlist_shows WHERE playlist=$1 AND starts_with($2::text,title||' S') LIMIT 100`,
      [row.playlist, row.title],
    );
    show = candidates.find(
      (s) => digest(owner + "|xtream/" + row.id + "/" + s.ref) === row.series,
    )?.ref;
  }
  try {
    const saved = open(row.address);
    const address = saved.startsWith("{") ? JSON.parse(saved).url : saved;
    const provider = { kind: row.kind, lan: row.lan, endpoint: decrypt(row.secret, open) };
    return (await providerTracks(provider, request, address, row.provider, show)) ?? {};
  } catch (cause) {
    throw new Failure(502, "Track information unavailable", { cause });
  }
}
