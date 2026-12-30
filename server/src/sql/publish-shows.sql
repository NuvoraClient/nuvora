INSERT INTO playlist_shows AS t(playlist,ref,title,code,category,poster,provider,series,source_revision,modified,art_key)
SELECT $1,n.ref,n.title,n.code,n.category,n.poster,n.provider,n.series,n.source_revision,n.modified,n.art_key
FROM incoming_shows n LEFT JOIN playlist_shows o ON o.playlist=$1 AND o.ref=n.ref
WHERE o.ref IS NULL OR
  (o.title,o.code,o.category,o.provider,o.series,o.source_revision,o.modified,o.art_key,o.poster IS NULL)
  IS DISTINCT FROM (n.title,n.code,n.category,n.provider,n.series,n.source_revision,n.modified,n.art_key,n.poster IS NULL)
ON CONFLICT(playlist,ref) DO UPDATE SET title=excluded.title,code=excluded.code,category=excluded.category,
  poster=excluded.poster,provider=excluded.provider,series=excluded.series,
  source_revision=excluded.source_revision,modified=excluded.modified,art_key=excluded.art_key
