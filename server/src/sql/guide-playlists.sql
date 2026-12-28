SELECT p.id,p.name FROM playlists p WHERE p.owner=$1 AND p.enabled AND EXISTS
    (SELECT 1 FROM active_items i WHERE i.playlist=p.id AND i.kind='live') ORDER BY COALESCE(p.display_position, 0), p.id DESC LIMIT 10000
