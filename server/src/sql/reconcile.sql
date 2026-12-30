WITH chosen AS (
    SELECT DISTINCT ON(i.media) i.*,(p.enabled AND i.usable) AS enabled FROM affected a
    JOIN playlist_items i ON i.media=a.media JOIN playlists p ON p.id=i.playlist
    ORDER BY i.media,(p.enabled AND i.usable) DESC,p.quick DESC,p.id
  ) UPDATE /* playlist.reconcile */ media m SET visible=c.enabled,title=c.title,kind=c.kind,category=c.category,
    provider=c.provider,duration=c.duration FROM chosen c WHERE m.id=c.media
    AND (m.visible,m.title,m.kind,m.category,m.provider,m.duration)
        IS DISTINCT FROM (c.enabled,c.title,c.kind,c.category,c.provider,c.duration)
