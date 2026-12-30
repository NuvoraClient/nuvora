-- Hidden channels, hidden categories and custom filters need the filtered count.
-- The first page never needs a second range scan for preceding channels.
SELECT /* guide.summary */
  coalesce(CASE WHEN $3::int IS NULL THEN (SELECT entries FROM media_stats WHERE owner=$1 AND kind='live' AND visible)
    ELSE (SELECT s.live FROM playlists p JOIN playlist_stats s ON p.id=s.playlist
          WHERE p.owner=$1 AND p.enabled AND p.id=$3) END,0)::int AS total,
  CASE WHEN $2::int=0 THEN 0
    WHEN $3 IS NULL THEN (SELECT count(*) FROM media WHERE owner=$1 AND visible AND kind='live' AND coalesce(channel_position,id)<=$2)
    ELSE (SELECT count(*) FROM playlist_items i JOIN playlists p ON p.id=i.playlist
          WHERE i.playlist=$3 AND p.enabled AND p.owner=$1 AND i.usable AND i.kind='live' AND i.media<=$2)
    END::int AS preceding
WHERE NOT EXISTS(SELECT 1 FROM hidden_channels WHERE owner=$1)
