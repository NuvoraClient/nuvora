SELECT DISTINCT g.channel FROM programmes g JOIN playlists p ON p.id=g.playlist
    WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND g.channel>$3
      AND strpos(lower(g.channel),lower($4))>0
    ORDER BY g.channel LIMIT 51
