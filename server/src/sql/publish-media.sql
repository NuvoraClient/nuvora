-- Bound transition tables and avoid sorting wide encrypted rows. Preserve
-- first-seen order and avoid consuming media ids on repeated publications.
WITH batch AS MATERIALIZED (
  SELECT seq,fingerprint,address,metadata FROM playlist_stage
  WHERE upload=$2 AND seq>$3 ORDER BY seq LIMIT 4096
), written AS (
  INSERT /* playlist.publish */ INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
    SELECT $1,fingerprint,address,metadata->>'contentRef',metadata->>'title',metadata->>'kind',metadata->>'group',
    metadata->>'providerId',(metadata->>'duration')::integer FROM batch s
    WHERE NOT (metadata ? 'showRef')
    AND ($4 OR (SELECT m.id FROM media m WHERE m.owner=$1 AND m.fingerprint=s.fingerprint) IS NULL)
    ORDER BY s.seq ON CONFLICT(owner,fingerprint) DO NOTHING
)
SELECT max(seq) FROM batch
