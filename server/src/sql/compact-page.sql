-- Query each permitted run in slot order. Bound each branch before merging.
SELECT e.slot+r.delta AS id,e.title,e.kind,e.category AS "group",e.provider AS "providerId",
       0::float8 AS seconds,0 AS revision,false AS favorite,e.duration,false AS watched
FROM catalog_access p JOIN catalog_ranges r ON r.playlist=p.id
CROSS JOIN LATERAL (
 {candidates}
) e
WHERE p.owner=$1 AND p.enabled AND p.generation IS NOT NULL {playlist}
ORDER BY id LIMIT 51
