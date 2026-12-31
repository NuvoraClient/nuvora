SELECT c.kind,c.lan,c.secret,m.address,m.provider,m.duration FROM current_media m
 JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
 JOIN connections c ON c.id=p.connection AND c.owner=p.owner
 JOIN profile_connections x ON x.connection=c.id AND x.profile=p.owner
 WHERE m.id=$1 AND m.owner=$2 AND p.owner=m.owner AND c.provider_progress AND p.enabled AND x.enabled AND m.visible AND m.revision=$3
