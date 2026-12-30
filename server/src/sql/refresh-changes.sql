-- Take the old membership ids before deleting or replacing show metadata.
-- A show key is the same owner-scoped series hash used by episode lookup.
INSERT INTO affected
SELECT m.id FROM unnest($3::text[]) AS f(key)
  JOIN media m ON m.owner=$1 AND m.fingerprint=f.key
  JOIN playlist_items i ON i.playlist=$2 AND i.media=m.id
UNION ALL
SELECT i.media FROM unnest($4::text[]) AS f(key)
  JOIN playlist_items i ON i.playlist=$2 AND i.series=f.key AND i.kind='episode'
ON CONFLICT DO NOTHING
