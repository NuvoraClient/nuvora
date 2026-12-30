,
       bounded AS MATERIALIZED (SELECT * FROM channels LIMIT 16385),
       heads AS MATERIALIZED (
         SELECT c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop
         FROM bounded c JOIN LATERAL (
           SELECT title, starts, ends FROM programmes
           WHERE playlist=c.playlist AND channel=c.provider AND ($7::bigint IS NULL OR starts>=$7-c.delta) ORDER BY starts LIMIT (CASE WHEN $7 IS NULL THEN 1 ELSE 2 END)
         ) g ON true WHERE (SELECT count(*) FROM bounded)<=16384
       )
       SELECT /* guide.heads */ * FROM heads WHERE (CASE WHEN $7 IS NULL THEN start=(SELECT min(start) FROM heads) ELSE (start>$7 OR id>$8::int) AND start<=(SELECT min(start) FROM heads WHERE start>$7) END)
         AND to_tsvector('simple',title) @@ to_tsquery('simple',$2)
       ORDER BY start,id LIMIT 51
