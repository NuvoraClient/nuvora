INSERT INTO retained_activity(owner,content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched)
 SELECT m.owner,m.content_ref,m.title,m.kind,m.favorite,m.seconds,m.completed,m.progress_updated,m.live_watched
 FROM current_media m WHERE m.id=ANY($1::int[]) AND m.content_ref IS NOT NULL
 AND (m.favorite OR m.progress_updated IS NOT NULL OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL)
 AND NOT EXISTS(SELECT 1 FROM current_media other WHERE other.owner=m.owner AND other.content_ref=m.content_ref AND other.id<>m.id)
 ON CONFLICT(owner,content_ref) DO UPDATE SET favorite=excluded.favorite,seconds=excluded.seconds,completed=excluded.completed,progress_updated=excluded.progress_updated,live_watched=excluded.live_watched
