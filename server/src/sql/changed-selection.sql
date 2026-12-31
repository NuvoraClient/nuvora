-- Consider every alternate category for a touched membership, including
-- categories that were not part of the edit.
WITH choices AS (
  SELECT a.media,active.category
  FROM affected a JOIN current_items i ON i.playlist=$1 AND i.media=a.media
  LEFT JOIN LATERAL (
    SELECT l.category FROM current_lineup l
    LEFT JOIN group_order o ON o.playlist=l.playlist AND o.kind=l.kind AND o.category=l.category
    WHERE l.playlist=$1 AND l.media=a.media AND l.kind=i.kind
      AND (NOT EXISTS (SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind=l.kind AND code='')
        OR EXISTS (SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind=l.kind AND code=l.code))
    ORDER BY o.position,l.code LIMIT 1
  ) active ON true
)
UPDATE /* playlist.selection */ playlist_items i
SET usable=c.category IS NOT NULL,category=coalesce(c.category,i.category)
FROM choices c WHERE i.playlist=$1 AND i.media=c.media
  AND (i.usable,i.category) IS DISTINCT FROM (c.category IS NOT NULL,coalesce(c.category,i.category))
