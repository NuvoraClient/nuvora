-- A bounded proof for a full page, or the actual end of a short range.
-- Incomplete runs must never look like empty results. During the GIN build
-- return a sentinel at the first unexamined ID instead of scanning the run.
WITH windowed AS MATERIALIZED (
 SELECT e.slot,e.title,e.kind,e.category,e.provider,e.duration,e.code,e.ref
 FROM catalog_entries e
 WHERE e.generation=p.generation AND e.slot BETWEEN r.lo AND r.hi AND e.slot>$2-r.delta
 ORDER BY e.slot LIMIT 1025
), probe AS MATERIALIZED (
 SELECT e.slot,e.title,e.kind,e.category,e.provider,e.duration
 FROM windowed e WHERE e.ref IS NULL {predicate}
 AND to_tsvector('simple',e.title || ' ' || e.category) @@ plainto_tsquery('simple',{term})
   {allowed}
 ORDER BY e.slot LIMIT 51
), enough AS MATERIALIZED (
 SELECT (SELECT count(*) FROM probe)=51 OR (SELECT count(*) FROM windowed)<1025 AS complete,
 EXISTS(SELECT FROM catalog_index_jobs WHERE generation=p.generation AND NOT text_ready) AS pending
)
SELECT * FROM probe WHERE (SELECT complete OR pending FROM enough)
UNION ALL
SELECT max(slot),NULL,NULL,NULL,NULL,NULL FROM windowed
 HAVING (SELECT pending AND NOT complete FROM enough)
UNION ALL
({run})
