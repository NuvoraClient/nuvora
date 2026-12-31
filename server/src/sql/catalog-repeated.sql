-- Match stage.sql. Each category keeps its last metadata and the category
-- first encountered last supplies the playable row. Rank on narrow keys so
-- sorting never copies encrypted artwork and playback URLs.
WITH groups AS (
 SELECT identity,kind,code,min(slot) AS first,max(slot) AS last
 FROM repeated_video GROUP BY identity,kind,code
), choices AS MATERIALIZED (
 SELECT last, row_number() OVER(PARTITION BY identity ORDER BY first DESC) AS preference
 FROM groups
), extra AS (
 INSERT INTO catalog_alternates
 SELECT e.generation,e.identity,e.kind,e.code,e.category
 FROM choices c JOIN repeated_video e ON e.slot=c.last WHERE preference>1
)
INSERT INTO {table}
SELECT generation,row_number() OVER(ORDER BY slot)::int,identity,address,content_ref,title,kind,
       category,code,provider,logo,art_key,ref,modified,series,season,episode,duration,connections,match_key
FROM repeated_video e JOIN choices c ON c.last=e.slot WHERE preference=1
