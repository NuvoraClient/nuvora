SELECT p.handle FROM playlists p JOIN active_items i ON i.playlist=p.id
          WHERE p.owner=$1 AND p.enabled AND i.media=$2 AND i.kind='live' ORDER BY p.id LIMIT 1
