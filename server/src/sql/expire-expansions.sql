WITH expired AS (
  DELETE FROM unversioned_expansions WHERE playlist=$1 RETURNING ref
)
INSERT INTO affected SELECT i.media FROM expired e
JOIN playlist_shows t ON t.playlist=$1 AND t.ref=e.ref
JOIN playlist_items i ON i.playlist=t.playlist AND i.series=t.series AND i.kind='episode'
ON CONFLICT DO NOTHING
