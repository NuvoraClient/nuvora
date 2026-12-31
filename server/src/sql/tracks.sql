-- Resolve the public id through its range before seeking the shared slot.
-- No catalog_pin here. Inspecting a card is not playback or activity.
WITH candidates AS (
 SELECT m.address,m.fingerprint,i.provider,i.playlist,i.series
 FROM media m JOIN active_items i ON i.media=m.id
 WHERE m.owner=$1 AND m.id=$2 AND m.visible AND i.kind IN ('vod','episode')
 UNION ALL
 SELECT v.address,encode(v.identity,'hex'),v.provider,v.playlist,v.series
 FROM catalog_ranges r JOIN catalog_available v ON v.playlist=r.playlist AND v.slot=$2-r.delta
 WHERE $2 BETWEEN r.lo+r.delta AND r.hi+r.delta AND v.id=$2 AND v.owner=$1
   AND v.enabled AND v.usable AND v.kind IN ('vod','episode')
)
SELECT c.id,c.kind,c.lan,c.secret,c.revision,p.revision AS version,i.*,
 (SELECT ref FROM playlist_shows WHERE playlist=i.playlist AND series=i.series LIMIT 1) AS reference
 FROM candidates i JOIN playlists p ON p.id=i.playlist
 JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
 WHERE p.owner=$1 AND p.enabled AND x.enabled
 AND c.kind IN ('jellyfin','emby','plex','xtream') AND c.mode<>'direct'
 ORDER BY p.quick DESC,p.id LIMIT 1
