-- Only a profile waiting for physical cleanup needs the extra reads. A
-- large or interleaved library keeps the regular indexed search. Collect
-- at most 129 gaps and 1,025 physical rows, including other playlists.
gaps AS MATERIALIZED (
 SELECT span FROM (
   SELECT range_agg(d.ids) AS removed FROM catalog_retired d
   JOIN playlists p ON p.id=d.playlist WHERE p.owner=$1
 ) q CROSS JOIN LATERAL unnest(int4multirange(int4range(1,NULL))-q.removed) span
 LIMIT 129
), remaining AS MATERIALIZED (
 SELECT m.* FROM gaps g CROSS JOIN LATERAL (
   SELECT id,owner,kind,title,category,provider,duration,seconds,revision,
          visible,favorite,completed,channel_number,channel_name
   FROM media
   WHERE owner=$1 AND id>$2 AND id>=lower(g.span)
     AND id<=coalesce(upper(g.span)-1,2147483647)
   ORDER BY id LIMIT 1025
 ) m
 WHERE (SELECT count(*) FROM gaps) BETWEEN 1 AND 128
 LIMIT 1025
), coverage AS (
 SELECT (SELECT count(*) FROM gaps) BETWEEN 1 AND 128
    AND (SELECT count(*) FROM remaining)<=1024 AS covered
)
