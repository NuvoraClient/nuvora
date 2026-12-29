SELECT c.id,c.kind,c.lan,c.secret,m.address,i.provider,i.playlist,i.series,i.title
 FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
 JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
 WHERE m.owner=$1 AND p.owner=$1 AND m.id=$2 AND m.visible AND p.enabled AND x.enabled
 AND i.kind IN ('vod','episode') AND c.kind IN ('jellyfin','emby','plex','xtream') AND c.mode<>'direct'
 ORDER BY p.quick DESC,p.id LIMIT 1
