INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections)
    SELECT DISTINCT ON (m.id) $3::integer,m.id,s.metadata->>'title',s.metadata->>'kind',s.metadata->>'group',
    s.metadata->>'providerId',(s.metadata->>'duration')::integer,s.metadata->>'logo',
    (s.metadata->>'archiveDays')::integer,s.metadata->>'archiveZone',s.metadata->>'series',(s.metadata->>'season')::integer,(s.metadata->>'episode')::integer,(s.metadata->>'connections')::integer
    FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint
    WHERE s.upload=$2 ORDER BY m.id,s.seq DESC ON CONFLICT (playlist,media) DO NOTHING
