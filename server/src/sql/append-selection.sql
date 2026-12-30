WITH choices AS (
  SELECT a.media,active.category
  FROM affected a LEFT JOIN LATERAL (
    SELECT l.category FROM lineup l
    LEFT JOIN group_order o ON o.playlist=l.playlist AND o.kind=l.kind AND o.category=l.category
    WHERE l.playlist=$1 AND l.media=a.media AND l.kind='episode'
      AND (NOT EXISTS (SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind='episode' AND code='')
        OR EXISTS (SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind='episode' AND code=l.code))
    ORDER BY o.position,l.code LIMIT 1
  ) active ON true
)
UPDATE /* playlist.selection */ playlist_items i
SET usable=c.category IS NOT NULL,category=coalesce(c.category,i.category)
FROM choices c WHERE i.playlist=$1 AND i.kind='episode' AND i.media=c.media
  AND (i.usable,i.category) IS DISTINCT FROM (c.category IS NOT NULL,coalesce(c.category,i.category))
