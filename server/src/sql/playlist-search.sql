-- Named playlists and restored memberships can supply their own titles.
(
  SELECT i.media AS id,m.owner,m.visible,m.seconds,m.revision,m.favorite,m.completed,
    i.title,i.kind,i.category,i.provider,i.duration,m.channel_name,m.channel_number,m.channel_position,m.live_watched
  FROM playlist_items i JOIN playlists p ON p.id=i.playlist
  JOIN LATERAL (SELECT * FROM media WHERE id=i.media AND owner=p.owner LIMIT 1) m ON true
  WHERE NOT EXISTS (SELECT FROM playlists WHERE id=$3 AND canonical_search)
    AND p.owner=$1 AND p.id=$3 AND p.enabled AND i.usable AND NOT i.uses_media_text
) scoped
