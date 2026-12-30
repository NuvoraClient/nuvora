-- The planner can underestimate an upload before its first ANALYZE.
-- Seek to the next occupied sequence, then bound the input to the sort,
-- even for a plan using a bitmap scan. Concurrent uploads can leave gaps.
WITH next_batch AS (
  SELECT seq FROM playlist_stage
  WHERE upload=$2 AND seq>$3 ORDER BY seq LIMIT 1
), batch AS MATERIALIZED (
  SELECT x.* FROM next_batch b CROSS JOIN LATERAL (
    SELECT seq,fingerprint,address,metadata FROM playlist_stage
    WHERE upload=$2 AND seq>=b.seq AND seq<b.seq+4096
    ORDER BY seq LIMIT 4096
  ) x
), written AS (
  INSERT /* playlist.publish */ INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
    SELECT $1,fingerprint,address,metadata->>'contentRef',metadata->>'title',metadata->>'kind',metadata->>'group',
    metadata->>'providerId',(metadata->>'duration')::integer FROM batch s
    WHERE NOT (metadata ? 'showRef')
    AND ($4 OR (SELECT m.id FROM media m WHERE m.owner=$1 AND m.fingerprint=s.fingerprint) IS NULL)
    ORDER BY s.seq ON CONFLICT(owner,fingerprint) DO NOTHING
)
SELECT max(seq) FROM batch
