WITH /* catalog.matches */ hits AS MATERIALIZED (
  -- Resolve identities before ordering by media. Otherwise a short page
  -- can walk the whole catalog when statistics are stale during an import.
  SELECT i.media,i.playlist,i.title,i.kind,i.provider,i.category,i.duration,i.series,i.season,i.episode
  FROM playlist_items i
  WHERE i.usable AND i.kind IN ('vod','episode')
    AND i.media>$2 AND i.kind=$3 AND ($8::int IS NULL OR i.playlist=$8)
    AND NOT (i.playlist=ANY($9::int[]))
    AND (catalog_key(i.title,i.provider,i.kind,i.season,i.episode)=ANY(
           $4::text[] ||
           CASE WHEN $5::integer IS NULL THEN '{}'::text[] ELSE
             ARRAY['name:' || left(catalog_words($6),256) || ':' || $5 || $7::text] END ||
           CASE WHEN $3='episode' AND $8::int IS NOT NULL THEN
             ARRAY['bare:' || left(catalog_words($6),256) || $7] ELSE '{}'::text[] END)
         OR i.media=ANY($10::int[]))
)
SELECT row_to_json(v) FROM (
  SELECT DISTINCT ON (i.media) i.media AS id,i.title,i.kind,i.provider,p.name,p.id AS playlist,
      p.connection,c.kind AS "connectionKind",c.mode,i.category,i.duration,i.series,i.season,i.episode
  FROM hits i JOIN playlists p ON p.id=i.playlist
  JOIN LATERAL (SELECT 1 FROM media m WHERE m.id=i.media AND m.owner=p.owner AND m.visible LIMIT 1) visible ON true
  LEFT JOIN connections c ON c.id=p.connection
  WHERE p.owner=$1 AND p.enabled
    AND (p.connection IS NULL OR (c.mode<>'direct' AND EXISTS (
      SELECT 1 FROM profile_connections x WHERE x.profile=p.owner AND x.connection=c.id AND x.enabled
    )))
  ORDER BY i.media,p.quick DESC,p.id LIMIT 200
) v ORDER BY v.id
