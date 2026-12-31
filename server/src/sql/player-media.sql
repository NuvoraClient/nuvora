SELECT m.address,m.seconds,m.revision,m.completed,(m.visible AND m.kind='live' AND EXISTS (
  SELECT 1 FROM active_items i JOIN playlists l ON l.id=i.playlist
  WHERE l.owner=m.owner AND l.enabled AND i.media=m.id AND i.kind='live')) AS allowed,
         (SELECT l.handle FROM active_items i JOIN playlists l ON l.id=i.playlist
          WHERE i.media=m.id AND l.owner=m.owner AND l.enabled AND i.kind='live'
          ORDER BY l.quick DESC,l.id LIMIT 1) AS handle,
         (SELECT min(i.connections) FROM playlist_items i JOIN playlists l ON l.id=i.playlist
          WHERE i.media=m.id AND l.enabled) AS connections
         FROM current_media m JOIN accounts a ON a.id=$3 WHERE m.id=$1 AND m.owner=$2 AND m.visible
