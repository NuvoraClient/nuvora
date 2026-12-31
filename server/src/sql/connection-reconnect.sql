WITH matched AS (
 SELECT a.*,m.id FROM affected changed JOIN current_media m ON m.id=changed.media JOIN retained_activity a USING(owner,content_ref)
 WHERE a.owner=$1 AND m.progress_updated IS NULL AND NOT m.favorite AND m.live_watched IS NULL
 AND NOT EXISTS (SELECT 1 FROM current_media other WHERE other.owner=m.owner AND other.content_ref=m.content_ref AND other.id<>m.id)
 ), updated AS (
 UPDATE media m SET favorite=a.favorite,seconds=a.seconds,completed=a.completed,progress_updated=a.progress_updated,
 live_watched=CASE WHEN NOT EXISTS (SELECT 1 FROM current_media b WHERE b.owner=$1 AND b.live_watched=a.live_watched) THEN a.live_watched END,
 revision=m.revision+1 FROM matched a WHERE m.id=a.id RETURNING m.content_ref)
 DELETE FROM retained_activity WHERE owner=$1 AND content_ref IN (SELECT content_ref FROM updated)
