-- The slot index can answer a common search from a small ordered prefix.
-- Keep the complete indexed search for sparse hits and disabled groups.
WITH probe AS MATERIALIZED (
 SELECT e.slot,e.title,e.kind,e.category,e.provider,e.duration
 FROM (
   SELECT e.slot,e.title,e.kind,e.category,e.provider,e.duration,e.code
   FROM catalog_entries e
   WHERE e.generation=p.generation AND e.ref IS NULL {predicate}
     AND e.slot BETWEEN r.lo AND r.hi AND e.slot>$2-r.delta
   ORDER BY e.slot LIMIT 1024
 ) e
 WHERE to_tsvector('simple',e.title || ' ' || e.category) @@ plainto_tsquery('simple',{term})
   {allowed}
 ORDER BY e.slot LIMIT 51
), enough AS (SELECT count(*)=51 AS complete FROM probe)
SELECT * FROM probe WHERE (SELECT complete FROM enough)
UNION ALL
({run})
