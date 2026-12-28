/* guide.ties */ SELECT c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop
       FROM (SELECT * FROM channels WHERE id>$8::int ORDER BY id LIMIT 512) c
       JOIN LATERAL (
         SELECT title, starts, ends FROM programmes
         WHERE playlist=c.playlist AND channel=c.provider AND starts=$7::bigint-c.delta LIMIT 1
       ) g ON true
       WHERE to_tsvector('simple',g.title) @@ to_tsquery('simple',$2)
       ORDER BY c.id LIMIT 51
