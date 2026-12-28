SELECT p.revision,i.provider,s.channel,coalesce(s.minutes,0) AS minutes
    FROM playlists p JOIN active_items i ON i.playlist=p.id
    LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
    WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND i.media=$3 AND i.kind='live'
