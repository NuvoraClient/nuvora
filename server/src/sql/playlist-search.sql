-- Named playlists and restored memberships can supply their own titles.
(
  SELECT i.media AS id,m.owner,m.visible,m.seconds,m.revision,m.favorite,m.completed,
    i.title,i.kind,i.category,i.provider,i.duration,m.channel_name,m.channel_number,m.channel_position,m.live_watched
  FROM playlists p CROSS JOIN (
    SELECT media,title,kind,category,provider,duration FROM playlist_items
    WHERE playlist=$3 AND usable AND NOT uses_media_text {candidates}
  ) i
  JOIN LATERAL (SELECT * FROM media WHERE id=i.media AND owner=p.owner LIMIT 1) m ON true
  WHERE p.owner=$1 AND p.id=$3 AND p.enabled
) scoped
