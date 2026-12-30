-- Retain expanded episodes only if Xtream supplied the same nonempty
-- modification time and the assignment and show metadata still agree.
CREATE TEMP TABLE incoming_groups ON COMMIT DROP AS
  SELECT m.id AS media,s.metadata->>'kind' AS kind,
      coalesce('i:'||(s.metadata->>'categoryId'),'n:'||(s.metadata->>'group')) AS code,
      s.metadata->>'group' AS category
  FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint
  WHERE $4::boolean AND s.upload=$2 AND NOT (s.metadata ? 'showRef')
  UNION ALL
  SELECT l.media,l.kind,l.code,l.category
  FROM incoming_shows n JOIN playlist_shows t ON t.playlist=$3 AND t.ref=n.ref
    AND t.series=n.series AND t.source_revision=n.source_revision AND t.modified=n.modified
    AND (t.title,t.code,t.category,t.provider) IS NOT DISTINCT FROM (n.title,n.code,n.category,n.provider)
  JOIN playlist_items i ON i.playlist=t.playlist AND i.series=t.series AND i.kind='episode'
  JOIN lineup l ON l.playlist=i.playlist AND l.media=i.media AND l.kind=i.kind
  WHERE n.modified IS NOT NULL
