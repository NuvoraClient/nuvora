SELECT p.id FROM playlists p WHERE p.owner=$1 ORDER BY COALESCE(p.display_position, 0), p.id DESC LIMIT $2
