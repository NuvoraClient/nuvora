UPDATE playbacks p SET expires=statement_timestamp() + interval '45 seconds' FROM sessions s
       WHERE p.id=$1 AND p.device=s.id AND s.digest=$2 AND p.expires>statement_timestamp()
       AND s.expires>statement_timestamp() AND s.access_expires>statement_timestamp()
       AND (NOT p.capture OR EXISTS (SELECT 1 FROM media m JOIN accounts a ON a.id=s.account
            WHERE m.id=p.media AND m.owner=s.profile AND m.visible AND m.kind='live' AND EXISTS (
  SELECT 1 FROM active_items i JOIN playlists l ON l.id=i.playlist
  WHERE l.owner=m.owner AND l.enabled AND i.media=m.id AND i.kind='live'))) RETURNING p.id
