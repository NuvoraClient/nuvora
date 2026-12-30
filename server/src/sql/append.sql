-- Only the current upload can add a new membership or an alternate group.
-- No existing playlist rows or guide assignments can disappear on append.
WITH incoming AS MATERIALIZED (
  SELECT m.id AS media,s.metadata AS data,s.seq
  FROM playlist_stage s CROSS JOIN LATERAL (
    SELECT id FROM media WHERE owner=$1 AND fingerprint=s.fingerprint LIMIT 1
  ) m
  WHERE s.upload=$2
), groups AS (
  INSERT INTO lineup(playlist,media,kind,code,category)
  SELECT $3,media,'episode',coalesce('i:'||(data->>'categoryId'),'n:'||(data->>'group')),data->>'group'
  FROM incoming ON CONFLICT DO NOTHING RETURNING media
), inserted AS (
  INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,art_key,uses_media_text)
  SELECT DISTINCT ON (media) $3::int,media,data->>'title','episode',data->>'group',data->>'providerId',
    (data->>'duration')::int,data->>'logo',(data->>'archiveDays')::int,data->>'archiveZone',data->>'series',(data->>'season')::int,
    (data->>'episode')::int,(data->>'connections')::int,data->>'artKey',(SELECT canonical_search FROM playlists WHERE id=$3)
  FROM incoming ORDER BY media,seq DESC ON CONFLICT DO NOTHING RETURNING media
)
INSERT /* playlist.append */ INTO affected
  SELECT media FROM inserted UNION SELECT media FROM groups
