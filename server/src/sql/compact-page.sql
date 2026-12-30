-- Query each permitted run in slot order. Bound each branch before merging.
SELECT e.slot+r.delta AS id,e.title,e.kind,e.category AS "group",e.provider AS "providerId",
       0::float8 AS seconds,0 AS revision,false AS favorite,e.duration,false AS watched
FROM playlists p JOIN profile_connections x ON x.profile=p.owner AND x.connection=p.connection
JOIN connections c ON c.id=p.connection JOIN catalog_ranges r ON r.playlist=p.id
CROSS JOIN LATERAL (
 SELECT e.slot,e.title,e.kind,e.category,e.provider,e.duration
 FROM catalog_entries e
 WHERE e.generation=p.generation AND e.ref IS NULL
   AND e.slot BETWEEN r.lo AND r.hi AND e.slot>$2-r.delta
   AND NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=p.id AND k.slot=e.slot OFFSET 0)
   AND (NOT EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code='')
       OR EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code=e.code))
   {predicate}
 ORDER BY e.slot LIMIT (SELECT 51)
) e
WHERE p.owner=$1 AND p.enabled AND x.enabled AND c.mode<>'direct' AND p.generation IS NOT NULL {playlist}
ORDER BY id LIMIT 51
