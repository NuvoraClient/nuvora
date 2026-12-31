 SELECT e.slot,e.title,e.kind,e.category,e.provider,e.duration
 FROM catalog_entries e
 WHERE e.generation=p.generation AND e.ref IS NULL {predicate}
   AND e.slot BETWEEN r.lo AND r.hi AND e.slot>$2-r.delta
   {allowed}
   {search}
 ORDER BY e.slot LIMIT (SELECT 51)
