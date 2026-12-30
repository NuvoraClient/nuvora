-- Only a changed assignment can affect a media row. Another enabled
-- membership can still keep that same item available to its owner.
WITH changed AS (
  SELECT DISTINCT media FROM playlist_items WHERE playlist=ANY($1::int[])
), state AS (
  SELECT i.media,bool_or(p.enabled AND i.usable) AS visible
  FROM changed c JOIN playlist_items i ON i.media=c.media JOIN playlists p ON p.id=i.playlist
  GROUP BY i.media
)
UPDATE media m SET visible=s.visible FROM state s WHERE m.id=s.media AND m.visible<>s.visible
