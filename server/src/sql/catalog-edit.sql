-- A stable slot connects the same media to all profile id ranges. Only new
-- identities consume slots. Remove stale keys and update group totals by delta.
WITH previous AS MATERIALIZED (
 SELECT c.* FROM unnest($2::bytea[]) k(identity) JOIN catalog_entries c
 ON c.generation=$1 AND c.identity=k.identity
), ranked AS (
 SELECT n.*,p.slot AS prior,
   count(*) FILTER(WHERE p.slot IS NULL) OVER(ORDER BY n.slot) AS added
 FROM incoming_video n LEFT JOIN previous p USING(identity)
), saved AS (
 INSERT INTO catalog_entries AS e
 SELECT $1,coalesce(prior,(added+(SELECT high_slot FROM catalog_generations WHERE id=$1))::int),
     identity,address,content_ref,title,kind,category,code,provider,logo,art_key,ref,modified,series,season,episode,duration,connections,match_key
 FROM ranked
 ON CONFLICT(generation,identity) DO UPDATE SET address=excluded.address,content_ref=excluded.content_ref,
   title=excluded.title,kind=excluded.kind,category=excluded.category,code=excluded.code,provider=excluded.provider,
   logo=excluded.logo,art_key=excluded.art_key,ref=excluded.ref,modified=excluded.modified,
   series=excluded.series,season=excluded.season,episode=excluded.episode,duration=excluded.duration,connections=excluded.connections,match_key=excluded.match_key
 RETURNING slot,kind,code,category,ref
), removed AS (
 DELETE FROM catalog_entries e USING previous p WHERE e.generation=$1 AND e.slot=p.slot
   AND NOT EXISTS(SELECT FROM incoming_video n WHERE n.identity=p.identity)
), delta AS MATERIALIZED (
 SELECT slot,kind,code,category,ref,1 AS n FROM saved
 UNION ALL SELECT slot,kind,code,category,ref,-1 FROM previous
), groups AS (
 INSERT INTO catalog_groups AS g
 SELECT $1,kind,code,category,sum(n)::int FROM delta GROUP BY kind,code,category HAVING sum(n)<>0
 ON CONFLICT(generation,kind,code,category) DO UPDATE SET entries=g.entries+excluded.entries
)
UPDATE catalog_generations SET
 high_slot=greatest(high_slot,(SELECT max(slot) FROM saved)),
 movies=movies+coalesce((SELECT sum(n) FROM delta WHERE kind='vod'),0),
 episodes=episodes+coalesce((SELECT sum(n) FROM delta WHERE kind='episode' AND ref IS NULL),0),
 shows=shows+coalesce((SELECT sum(n) FROM delta WHERE ref IS NOT NULL),0)
WHERE id=$1
