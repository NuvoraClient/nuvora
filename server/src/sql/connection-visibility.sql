UPDATE media m SET visible=EXISTS(SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist WHERE i.media=m.id AND p.enabled)
 WHERE m.id IN (SELECT i.media FROM playlist_items i JOIN playlists p ON p.id=i.playlist WHERE p.connection=$1)
