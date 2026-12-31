-- Quick imports and connection-specific identities supply the canonical library text. Test the playlist grant
-- once and probe membership by ID only after finding matching media.
(
  SELECT * FROM current_media m
  WHERE m.owner=$1 AND EXISTS (
    SELECT 1 FROM playlists WHERE owner=$1 AND id=$3 AND enabled AND (quick OR canonical_search)
  )
  -- A later playlist can start millions of ids into this profile. Seek
  -- directly into its id range even when a title word is very common.
  AND m.id >= (SELECT min(media) FROM playlist_items WHERE playlist=$3)
  AND m.id <= (SELECT max(media) FROM playlist_items WHERE playlist=$3)
  AND EXISTS (
    SELECT 1 FROM playlist_items i WHERE i.playlist=$3 AND i.media=m.id AND i.usable AND i.uses_media_text OFFSET 0
  )
) scoped
