SELECT p.media,p.reported FROM playbacks p JOIN sessions s ON s.id=p.device
         WHERE p.id=$1 AND s.digest=$2 AND s.profile=$3 AND p.expires>statement_timestamp()
         AND s.expires>statement_timestamp() AND s.access_expires>statement_timestamp()
         AND EXISTS (SELECT 1 FROM active_items i JOIN playlists l ON l.id=i.playlist
           WHERE i.media=p.media AND i.kind='live' AND l.owner=$3 AND l.enabled)
         FOR UPDATE OF p
