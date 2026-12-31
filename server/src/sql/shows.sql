-- Resolve one generation before paging. Joining library_shows by playlist
-- alone can visit every partition and compute digests for every candidate.
WITH selected AS MATERIALIZED (
  SELECT p.id,p.generation,g.connection IS NOT NULL AS shared
  FROM playlists p LEFT JOIN catalog_generations g ON g.id=p.generation AND g.connection=p.connection
  WHERE p.owner=$1 AND p.enabled AND p.id=$2
), page AS MATERIALIZED (
  -- At most one catalog row per existing ref can be shadowed. Include
  -- enough extra rows to filter those refs after the bounded sort.
  SELECT e.ref,e.title,e.code,e.category,e.logo AS poster,e.provider FROM catalog_entries e
  WHERE e.generation=(SELECT generation FROM selected WHERE shared) AND e.ref IS NOT NULL
    AND ($3='%%' OR lower(e.title) LIKE lower($3) ESCAPE '!' OR e.provider=$5)
    AND (NOT EXISTS(SELECT FROM lineup_selection WHERE playlist=$2 AND kind='episode' AND code='')
      OR EXISTS(SELECT FROM lineup_selection WHERE playlist=$2 AND kind='episode' AND code=e.code))
  ORDER BY e.title,e.ref LIMIT 50+$4::bigint+(SELECT count(*) FROM playlist_shows WHERE playlist=$2)
)
SELECT /* playlist.shows */ ref,title,code,category,poster,provider FROM page e
WHERE NOT EXISTS(SELECT FROM playlist_shows s WHERE s.playlist=$2 AND s.ref=e.ref)
UNION ALL
SELECT ref,title,code,category,poster,provider FROM playlist_shows t
WHERE t.playlist=(SELECT id FROM selected)
  AND ($3='%%' OR lower(t.title) LIKE lower($3) ESCAPE '!' OR t.provider=$5)
  AND (NOT EXISTS(SELECT FROM lineup_selection WHERE playlist=$2 AND kind='episode' AND code='')
    OR EXISTS(SELECT FROM lineup_selection WHERE playlist=$2 AND kind='episode' AND code=t.code))
ORDER BY title,ref LIMIT 50 OFFSET $4
