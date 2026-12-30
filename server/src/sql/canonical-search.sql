-- The first ordered slice can satisfy a common query without constructing a
-- bitmap of every matching row. The outer query uses this page only when
-- all 51 rows are present. Otherwise the text indexes handle the full query.
(
 SELECT i.media AS id,m.owner,m.visible,m.seconds,m.revision,m.favorite,m.completed,
        i.title,i.kind,i.category,i.provider,i.duration,
        m.channel_name,m.channel_number,m.channel_position,m.live_watched
 FROM (
   SELECT media,title,kind,category,provider,duration,usable
   FROM playlist_items WHERE playlist=$3 AND media>$2 ORDER BY media LIMIT 1024
 ) i
 JOIN LATERAL (SELECT * FROM media WHERE id=i.media AND owner=$1 LIMIT 1) m ON true
 WHERE i.usable AND EXISTS(SELECT FROM playlists WHERE id=$3 AND owner=$1 AND enabled)
) sample
