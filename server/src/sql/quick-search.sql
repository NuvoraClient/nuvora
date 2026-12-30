-- Quick imports supply the canonical library text. Test the playlist grant
-- once and probe membership by ID only after finding matching media.
(
  SELECT * FROM media m
  WHERE m.owner=$1 AND EXISTS (
    SELECT 1 FROM playlists WHERE owner=$1 AND id=$3 AND enabled AND quick
  ) AND EXISTS (
    SELECT 1 FROM playlist_items i WHERE i.playlist=$3 AND i.media=m.id AND i.usable AND i.uses_media_text OFFSET 0
  )
) scoped
