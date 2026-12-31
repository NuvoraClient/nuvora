WITH visible AS (
    SELECT DISTINCT ON (l.media) l.media,l.category FROM current_lineup l
    JOIN current_items i USING(playlist,media,kind)
    LEFT JOIN group_order o ON o.playlist=l.playlist AND o.kind=l.kind AND o.category=l.category
    WHERE l.playlist=$1 AND l.kind=ANY($2::text[]) AND (NOT EXISTS (SELECT 1 FROM lineup_selection s
      WHERE s.playlist=l.playlist AND s.kind=l.kind AND s.code='')
      OR EXISTS(SELECT 1 FROM lineup_selection s WHERE s.playlist=l.playlist AND s.kind=l.kind AND s.code=l.code))
    ORDER BY l.media,o.position,l.code
  ), choices AS (
    SELECT i.media,v.media IS NOT NULL AS usable,coalesce(v.category,i.category) AS category
    FROM current_items i LEFT JOIN visible v USING(media) WHERE i.playlist=$1 AND i.kind=ANY($2::text[])
  ) UPDATE /* playlist.selection */ playlist_items i SET usable=c.usable,category=c.category FROM choices c
    WHERE i.playlist=$1 AND i.media=c.media AND (i.usable,i.category) IS DISTINCT FROM (c.usable,c.category)
