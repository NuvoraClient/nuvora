-- Stage statistics immediately after a full refresh can still describe
-- hundreds of thousands of rows. Probe the unique key once per episode.
INSERT /* playlist.episodes */ INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
SELECT $1,s.fingerprint,s.address,s.metadata->>'contentRef',s.metadata->>'title','episode',
       s.metadata->>'group',s.metadata->>'providerId',(s.metadata->>'duration')::integer
FROM playlist_stage s WHERE s.upload=$2
  AND (SELECT m.id FROM media m WHERE m.owner=$1 AND m.fingerprint=s.fingerprint) IS NULL
ORDER BY s.seq ON CONFLICT(owner,fingerprint) DO NOTHING
