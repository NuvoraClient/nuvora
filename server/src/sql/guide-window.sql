-- A complete half-open interval in corrected time. Per-playlist bounds are
-- conservative even when two channels have opposite clock corrections.
, bounds AS (
    SELECT playlist,min(delta) AS slow,max(delta) AS fast FROM channels GROUP BY playlist
)
SELECT /* guide.window */ c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop
FROM bounds b CROSS JOIN LATERAL (
    SELECT channel,title,starts,ends FROM programmes
    WHERE playlist=b.playlist AND starts >= $7::bigint-b.fast AND starts < $7+3600-b.slow
    OFFSET 0
) g JOIN channels c ON c.playlist=b.playlist AND c.provider=g.channel
WHERE (g.starts+c.delta,c.id)>($7,$8::int) AND g.starts+c.delta<$7+3600
    AND to_tsvector('simple',g.title) @@ to_tsquery('simple',$2)
ORDER BY g.starts+c.delta,c.id LIMIT 51
