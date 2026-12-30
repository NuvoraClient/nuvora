WITH incoming AS (
  SELECT DISTINCT ON (m.id) m.id AS media,s.metadata->>'title' AS title,s.metadata->>'kind' AS kind,
    s.metadata->>'group' AS category,s.metadata->>'providerId' AS provider,(s.metadata->>'duration')::int AS duration,
    s.metadata->>'logo' AS logo,(s.metadata->>'archiveDays')::int AS archive_days,s.metadata->>'archiveZone' AS archive_zone,
    s.metadata->>'series' AS series,(s.metadata->>'season')::int AS season,(s.metadata->>'episode')::int AS episode,
    (s.metadata->>'connections')::int AS connections,s.metadata->>'artKey' AS art_key
  FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint
  WHERE s.upload=$2 AND NOT (s.metadata ? 'showRef') ORDER BY m.id,s.seq DESC
)
INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,art_key,uses_media_text)
SELECT $3::int,n.*,(SELECT canonical_search FROM playlists WHERE id=$3) FROM incoming n LEFT JOIN playlist_items i ON i.playlist=$3 AND i.media=n.media
WHERE i.media IS NULL OR
    (i.title,i.kind,i.category,i.provider,i.duration,i.archive_days,i.archive_zone,i.series,i.season,i.episode,i.connections,i.art_key,i.logo IS NULL)
    IS DISTINCT FROM
    (n.title,n.kind,n.category,n.provider,n.duration,n.archive_days,n.archive_zone,n.series,n.season,n.episode,n.connections,n.art_key,n.logo IS NULL)
ON CONFLICT(playlist,media) DO UPDATE SET title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,
  duration=excluded.duration,logo=excluded.logo,archive_days=excluded.archive_days,archive_zone=excluded.archive_zone,
  series=excluded.series,season=excluded.season,episode=excluded.episode,connections=excluded.connections,art_key=excluded.art_key
