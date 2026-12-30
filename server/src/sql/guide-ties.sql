,
-- At the start, use a lower bound on every eligible channel's corrected
-- time. An earlier hidden channel can only force a fallback, never hide a
-- result. A cursor already supplies this bound on subsequent pages.
shifts AS (
    SELECT p.id,0 AS delta FROM playlists p
    WHERE p.owner=$1 AND p.enabled AND ($3::int IS NULL OR p.id=$3)
    UNION
    SELECT p.id,s.minutes*60 FROM playlists p JOIN guide_settings s ON s.playlist=p.id
    WHERE p.owner=$1 AND p.enabled AND ($3::int IS NULL OR p.id=$3) AND s.minutes<>0
), earliest AS (
    SELECT min(first.starts+delta) AS start
    FROM shifts d CROSS JOIN LATERAL (
        SELECT starts FROM programmes WHERE playlist=d.id ORDER BY starts LIMIT 1
    ) first
)
SELECT /* guide.ties */ c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop
FROM (SELECT * FROM channels WHERE id>coalesce($8::int,0) ORDER BY id LIMIT 512) c
JOIN LATERAL (
    SELECT title,starts,ends FROM programmes
    WHERE playlist=c.playlist AND channel=c.provider AND starts=coalesce($7::bigint,(SELECT start FROM earliest))-c.delta LIMIT 1
) g ON true
WHERE to_tsvector('simple',g.title) @@ to_tsquery('simple',$2)
ORDER BY c.id LIMIT 51
