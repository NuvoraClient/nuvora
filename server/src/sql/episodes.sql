SELECT DISTINCT ON(i.season,i.episode) i.media AS id,i.playlist,i.title,i.season,i.episode,
        coalesce(m.seconds,0) AS seconds,i.duration,coalesce(m.completed,false) AS watched
 FROM active_items a JOIN playlists s ON s.id=a.playlist
 JOIN video_memberships i ON i.series=a.series JOIN playlists p ON p.id=i.playlist
 LEFT JOIN media m ON m.id=i.media AND m.owner=$3
 WHERE a.media=$1 AND a.playlist=$2 AND a.kind='episode' AND s.enabled AND s.owner=$3
 AND i.kind='episode' AND p.enabled AND p.owner=$3 AND i.season>0
 AND (i.season,i.episode)>($4,$5)
 ORDER BY i.season,i.episode,i.media,p.quick DESC,p.id LIMIT 200
