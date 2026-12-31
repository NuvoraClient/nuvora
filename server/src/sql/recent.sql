FROM (
  (SELECT id,title,kind,category,provider,channel_number,channel_name,seconds,favorite,duration,revision,completed
   FROM current_media WHERE owner=$1 AND visible AND {shown} ORDER BY id DESC LIMIT 10)
  UNION ALL
  -- Resolve permissions once per assignment, then seek backwards in the
  -- (generation,kind,slot) index. A range has a constant public ID offset.
  (SELECT e.slot+r.delta AS id,e.title,e.kind,e.category,e.provider,NULL,NULL,0,false,e.duration,0,false
   FROM playlists p
   JOIN catalog_generations g ON g.id=p.generation AND g.connection=p.connection
   JOIN connections c ON c.id=p.connection AND c.mode<>'direct'
   JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id AND x.enabled
   JOIN catalog_ranges r ON r.playlist=p.id
   CROSS JOIN LATERAL (VALUES ('vod',g.movies),('episode',g.episodes)) k(kind,entries)
   CROSS JOIN LATERAL (
     SELECT slot,title,kind,category,provider,duration FROM catalog_entries v
     WHERE v.generation=g.id AND v.kind=k.kind AND v.slot BETWEEN r.lo AND r.hi
       AND v.ref IS NULL
       AND (NOT EXISTS (SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=k.kind AND s.code='')
         OR EXISTS (SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=k.kind AND s.code=v.code))
       AND NOT EXISTS (SELECT FROM catalog_pins pin WHERE pin.playlist=p.id AND pin.slot=v.slot OFFSET 0)
     ORDER BY slot DESC LIMIT 10
   ) e
   WHERE p.owner=$1 AND p.enabled AND k.entries>0 ORDER BY id DESC LIMIT 10)
) mixed
