SELECT p.id,p.name FROM playlists p JOIN playlist_stats s ON s.playlist=p.id
WHERE p.owner=$1 AND p.enabled AND s.live>0 ORDER BY COALESCE(p.display_position,0),p.id DESC LIMIT 10000
