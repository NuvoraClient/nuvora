WITH incoming AS MATERIALIZED (
  SELECT * FROM unnest($2::text[],$3::text[],$4::bigint[]) g(kind,category,position)
), removed AS (
  DELETE FROM group_order o WHERE o.playlist=$1 AND o.kind=ANY($5)
    AND NOT EXISTS (SELECT 1 FROM incoming n WHERE (n.kind,n.category)=(o.kind,o.category))
), saved AS (
INSERT INTO group_order AS g SELECT $1,kind,category,position FROM incoming
ON CONFLICT(playlist,kind,category) DO UPDATE SET position=excluded.position
WHERE g.position<>excluded.position
)
-- Inserting one title at the front of an M3U shifts every subsequent
-- position. Only a change to relative precedence can affect another title.
SELECT kind,category FROM (
  SELECT n.kind,n.category,
    dense_rank() OVER (PARTITION BY n.kind ORDER BY o.position) AS previous,
    dense_rank() OVER (PARTITION BY n.kind ORDER BY n.position) AS current
  FROM incoming n JOIN group_order o USING(kind,category) WHERE o.playlist=$1
) ranked WHERE previous<>current
