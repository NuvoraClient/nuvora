(
 SELECT k.media AS id,m.owner,m.visible,m.seconds,m.revision,m.favorite,m.completed,
        i.title,i.kind,i.category,i.provider,i.duration,m.channel_name,m.channel_number,
        m.channel_position,m.live_watched
 FROM catalog_pins k
 JOIN LATERAL (SELECT * FROM playlist_items WHERE playlist=$3 AND media=k.media AND usable LIMIT 1) i ON true
 JOIN LATERAL (SELECT * FROM media WHERE id=k.media AND owner=$1 LIMIT 1) m ON true
 WHERE k.playlist=$3 AND k.media>$2
) pinned
