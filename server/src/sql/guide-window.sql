-- Apply the title predicate once per programme, before joining visible channels.
-- A half-open interval in corrected time accounts for opposite clock corrections.
, bounds AS (
    SELECT playlist,min(delta) AS slow,max(delta) AS fast FROM channels GROUP BY playlist
), candidates AS MATERIALIZED (
    SELECT b.playlist,g.* FROM bounds b CROSS JOIN LATERAL (
        SELECT channel,title,starts,ends FROM programmes
        WHERE playlist=b.playlist AND starts >= $7::bigint-b.fast AND starts < $7+{seconds}-b.slow
        OFFSET 0
    ) g
    -- Keep common prefixes off the full guide index for this time probe.
    WHERE to_tsvector('simple',g.title) @@ to_tsquery('simple',$2)
)
SELECT /* guide.window */ c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop
FROM candidates g JOIN channels c ON c.playlist=g.playlist AND c.provider=g.channel
WHERE (g.starts+c.delta,c.id)>($7,$8::int) AND g.starts+c.delta<$7+{seconds}
ORDER BY g.starts+c.delta,c.id LIMIT 51
