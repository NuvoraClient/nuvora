SELECT m.id,m.title,p.name,p.id AS playlist FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
    WHERE m.owner=$1 AND m.visible AND p.enabled AND i.kind='live' AND ($2::int IS NULL OR p.id=$2) AND strpos(lower(m.title),lower($3))>0 ORDER BY m.id,p.id LIMIT 50
