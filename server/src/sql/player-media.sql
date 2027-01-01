SELECT m.address,m.seconds,m.revision,m.completed,(live.id IS NOT NULL) AS allowed,
       live.handle, CASE WHEN $4::int IS NOT NULL THEN live.connections ELSE
         (SELECT min(i.connections) FROM playlist_items i JOIN playlists l ON l.id=i.playlist
          WHERE i.media=m.id AND l.enabled AND l.owner=m.owner) END AS connections,
       live.id
FROM current_media m JOIN accounts a ON a.id=$3
LEFT JOIN LATERAL (
  SELECT l.id,l.handle,i.connections FROM active_items i JOIN playlists l ON l.id=i.playlist
  WHERE i.media=m.id AND l.owner=m.owner AND l.enabled AND i.kind='live'
    AND m.kind='live' AND ($4::int IS NULL OR l.id=$4)
  ORDER BY l.quick DESC,l.id LIMIT 1
) live ON true
WHERE m.id=$1 AND m.owner=$2 AND m.visible AND ($4::int IS NULL OR live.id IS NOT NULL)
