UPDATE /* playlist.reconcile */ media m SET visible=c.enabled,title=c.title,kind=c.kind,
  category=c.category,provider=c.provider,duration=c.duration
FROM affected a CROSS JOIN LATERAL (
  SELECT i.title,i.kind,i.category,i.provider,i.duration,(p.enabled AND i.usable) AS enabled
  FROM playlist_items i JOIN playlists p ON p.id=i.playlist
  WHERE i.media=a.media ORDER BY (p.enabled AND i.usable) DESC,p.quick DESC,p.id LIMIT 1
) c WHERE m.id=a.media AND (m.visible,m.title,m.kind,m.category,m.provider,m.duration)
  IS DISTINCT FROM (c.enabled,c.title,c.kind,c.category,c.provider,c.duration)
