import type { Database } from "../packages/database/index.ts";
import { upstream } from "../packages/providers/transport.ts";
import { decrypt } from "./connections.ts";

// A saved Nuvora position is authoritative even when the optional provider is offline.
export async function reportProgress(
  db: Database,
  open: (value: string) => string,
  owner: number,
  id: number,
  seconds: number,
  watched: boolean,
  revision: number,
) {
  const [row] = await db.query<{
    kind: string;
    lan: boolean;
    secret: string;
    address: string;
    provider: string;
    duration: number;
  }>(
    `SELECT c.kind,c.lan,c.secret,m.address,m.provider,m.duration FROM media m
 JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
 JOIN connections c ON c.id=p.connection AND c.owner=p.owner
 JOIN profile_connections x ON x.connection=c.id AND x.profile=p.owner
 WHERE m.id=$1 AND m.owner=$2 AND p.owner=m.owner AND c.provider_progress AND p.enabled AND x.enabled AND m.visible AND m.revision=$3`,
    [id, owner, revision],
  );
  if (!row) return;
  const endpoint = decrypt(row.secret, open);
  const provider = { kind: row.kind, lan: row.lan, endpoint };
  const address = new URL(open(row.address));
  if (address.origin !== new URL(endpoint.url).origin) return;
  const signal = AbortSignal.timeout(6000);
  if (row.kind === "plex" && /^\d+$/.test(row.provider)) {
    const target = new URL(watched ? "/:/scrobble" : "/:/timeline", endpoint.url);
    target.searchParams.set("identifier", "com.plexapp.plugins.library");
    target.searchParams.set("key", row.provider);
    if (!watched) {
      target.searchParams.set("ratingKey", row.provider);
      target.searchParams.set("time", String(Math.round(seconds * 1000)));
      target.searchParams.set("duration", String(row.duration * 1000));
      target.searchParams.set("state", "paused");
    }
    (await upstream(provider, target.href, undefined, signal)).resume();
    return;
  }
  if (!["emby", "jellyfin"].includes(row.kind)) return;
  const video = address.pathname.match(/\/Videos\/([a-zA-Z0-9_-]+)\/stream$/)?.[1];
  if (!video || !endpoint.username) return;
  const path =
    (row.kind === "emby" ? "/emby" : "") +
    (watched
      ? "/Users/" + encodeURIComponent(endpoint.username) + "/PlayedItems/" + video
      : "/Sessions/Playing/Progress");
  const body = watched
    ? ""
    : JSON.stringify({
        ItemId: video,
        PositionTicks: Math.round(seconds * 10000000),
        IsPaused: true,
      });
  (
    await upstream(
      provider,
      new URL(path, endpoint.url).href,
      undefined,
      signal,
      "POST",
      undefined,
      { body, headers: { "Content-Type": "application/json" } },
    )
  ).resume();
}
