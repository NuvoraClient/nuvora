SELECT /* library.versions */ m.id,m.title,m.kind,m.provider,pick.name,pick.playlist,pick.connection,pick."connectionKind",pick.mode,
        pick.category,pick.duration,pick.series,pick.season,pick.episode
 FROM (
   SELECT id,owner,kind,title,provider FROM current_media m
   WHERE m.owner=$1 AND m.id>$2 AND m.visible AND m.kind IN ('vod','episode') AND ($4::text IS NULL OR m.kind=$4)
     AND ($5::text IS NULL OR lower(m.title) LIKE lower($5) ESCAPE '!'
       OR lower(m.provider)=ANY($6::text[])
       OR (lower(m.title) LIKE ANY($7::text[]) AND m.title LIKE ANY($7::text[])))
   ORDER BY m.id OFFSET 0
 ) m JOIN LATERAL (
   SELECT p.id AS playlist,p.name,p.connection,c.kind AS "connectionKind",c.mode,i.category,i.duration,i.series,i.season,i.episode
   FROM active_items i JOIN playlists p ON p.id=i.playlist LEFT JOIN connections c ON c.id=p.connection
   WHERE i.media=m.id AND p.enabled AND p.owner=m.owner AND ($3::int IS NULL OR p.id=$3) ORDER BY p.quick DESC,p.id LIMIT 1
 ) pick ON true
 ORDER BY m.id LIMIT 200
