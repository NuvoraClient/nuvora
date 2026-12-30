-- Check the visible anchor and count in the same snapshot. Never attach
-- totals from a moved or hidden channel to the old grid position.
WITH eligible AS NOT MATERIALIZED (
  SELECT id,coalesce(channel_position,id) AS pos
  FROM {source} WHERE owner=$1 AND visible AND kind='live' AND {shown}
    AND (NOT $4::boolean OR favorite)
    AND ($5::text IS NULL OR category=$5)
    AND ($6::int IS NULL OR id IN (
      SELECT cm.media FROM channel_group_members cm JOIN channel_groups cg ON cg.id=cm.group_id
      WHERE cg.owner=$1 AND cg.id=$6))
), fast AS (
  SELECT CASE WHEN $3::int IS NULL THEN
    (SELECT entries FROM media_stats WHERE owner=$1 AND kind='live' AND visible)
    ELSE (SELECT live FROM playlist_stats WHERE playlist=$3) END AS total
  WHERE NOT $4 AND $5 IS NULL AND $6 IS NULL AND NOT EXISTS(SELECT FROM hidden_channels WHERE owner=$1)
)
SELECT /* guide.counts */ total::int,(SELECT count(*) FROM eligible WHERE pos<$2)::int
FROM fast WHERE total IS NOT NULL AND EXISTS(SELECT FROM eligible WHERE id=$7 AND pos=$2)
UNION ALL
SELECT count(*)::int,(count(*) FILTER (WHERE pos<$2))::int FROM eligible
WHERE NOT EXISTS(SELECT FROM fast WHERE total IS NOT NULL)
HAVING bool_or(id=$7 AND pos=$2)
