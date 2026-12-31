SELECT i.slot+r.delta AS id,i.title,i.kind,i.provider,p.name,p.id AS playlist,p.connection,
 p.kind AS "connectionKind",p.mode,i.category,i.duration,
 CASE WHEN p.connection IS NULL THEN i.series ELSE encode(sha256(convert_to(p.owner||'|'||i.series,'UTF8')),'hex') END AS series,i.season,i.episode
FROM catalog_access p JOIN catalog_ranges r ON r.playlist=p.id
CROSS JOIN LATERAL (
 SELECT e.slot,e.title,e.kind,e.provider,e.category,e.duration,e.series,e.season,e.episode FROM catalog_entries e
 WHERE e.generation=p.generation AND e.ref IS NULL
 -- Xtream show headers also use the episode kind. Skip runs with no actual episodes.
 AND ($4 IS DISTINCT FROM 'episode' OR EXISTS(
   SELECT FROM catalog_generations g WHERE g.id=p.generation AND g.episodes>0))
 AND e.slot BETWEEN r.lo AND r.hi
 AND e.slot>$2-r.delta AND ($4::text IS NULL OR e.kind=$4)
 AND ($5::text IS NULL OR lower(e.title) LIKE lower($5) ESCAPE '!'
      OR lower(e.provider)=ANY($6::text[])
      OR (lower(e.title) LIKE ANY($7::text[]) AND e.title LIKE ANY($7::text[])))
 AND NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=p.id AND k.slot=e.slot OFFSET 0)
 AND (NOT EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code='')
    OR EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code=e.code))
 ORDER BY e.slot LIMIT (SELECT 200)
) i
WHERE p.owner=$1 AND p.enabled AND ($3::int IS NULL OR p.id=$3)
ORDER BY id LIMIT 200
