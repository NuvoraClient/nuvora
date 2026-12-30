-- Resolve a grant and the indexed catalog keys before translating slots.
-- Keep the sparse manual corrections out of the expression index predicate.
WITH grants AS MATERIALIZED (
 SELECT p.id,p.name,p.generation,p.connection,c.kind,c.mode
 FROM playlists p JOIN connections c ON c.id=p.connection
 JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
 WHERE p.owner=$1 AND p.enabled AND x.enabled AND c.mode<>'direct' AND p.generation IS NOT NULL
   AND ($8::int IS NULL OR p.id=$8) AND NOT (p.id=ANY($9::int[]))
), candidates AS MATERIALIZED (
 SELECT p.id AS playlist,i.slot,i.title,i.kind,i.category,i.code,i.provider,i.duration,i.series,i.season,i.episode
 FROM grants p JOIN catalog_entries i ON i.generation=p.generation
 WHERE i.ref IS NULL AND i.kind=$3
   AND catalog_key(i.title,i.provider,i.kind,i.season,i.episode)=ANY(
           $4::text[] ||
           CASE WHEN $5::integer IS NULL THEN '{}'::text[] ELSE
             ARRAY['name:' || left(catalog_words($6),256) || ':' || $5 || $7::text] END ||
           CASE WHEN $3='episode' AND $8::int IS NOT NULL THEN
             ARRAY['bare:' || left(catalog_words($6),256) || $7] ELSE '{}'::text[] END)
 UNION ALL
 SELECT p.id,i.slot,i.title,i.kind,i.category,i.code,i.provider,i.duration,i.series,i.season,i.episode
 FROM unnest($10::int[]) k(id)
 JOIN catalog_ranges r ON k.id BETWEEN r.lo+r.delta AND r.hi+r.delta
 JOIN grants p ON p.id=r.playlist
 JOIN catalog_entries i ON i.generation=p.generation AND i.slot=k.id-r.delta
 WHERE i.kind=$3 AND i.ref IS NULL
)
SELECT row_to_json(v) FROM (
 SELECT DISTINCT ON(i.slot+r.delta) i.slot+r.delta AS id,i.title,i.kind,i.provider,p.name,i.playlist,p.connection,
        p.kind AS "connectionKind",p.mode,i.category,i.duration,
        encode(sha256(convert_to($1::int||'|'||i.series,'UTF8')),'hex') AS series,i.season,i.episode
 FROM candidates i JOIN grants p ON p.id=i.playlist
 JOIN catalog_ranges r ON r.playlist=p.id AND i.slot BETWEEN r.lo AND r.hi
 WHERE i.slot+r.delta>$2 AND NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=p.id AND k.slot=i.slot)
 AND (NOT EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=i.kind AND s.code='')
    OR EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=i.kind AND s.code=i.code))
 ORDER BY id LIMIT 200
) v
