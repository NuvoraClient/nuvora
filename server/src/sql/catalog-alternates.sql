-- Keep a physical membership only for videos with extra categories.
-- Do this in sets, including hidden groups and newly granted profiles.
WITH members AS MATERIALIZED (
 SELECT v.* FROM (SELECT DISTINCT identity FROM catalog_alternates WHERE generation=$2 AND ($3::bytea[] IS NULL OR identity=ANY($3))) a
 JOIN catalog_video v ON v.playlist=$1 AND v.generation=$2 AND v.identity=a.identity
), created AS (
 INSERT INTO media(id,owner,fingerprint,address,content_ref,title,kind,category,provider,duration,visible)
 SELECT id,owner,encode(identity,'hex'),address,content_ref,title,kind,category,provider,duration,enabled AND usable
 FROM members ON CONFLICT(id) DO NOTHING RETURNING id
), items AS (
 INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,usable,uses_media_text)
 SELECT playlist,id,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,usable,true
 FROM members JOIN created USING(id) RETURNING media
), pins AS (
 INSERT INTO catalog_pins SELECT $1,slot,id FROM members JOIN items ON media=id
), groups AS (
 INSERT INTO lineup
 SELECT $1,id,kind,code,category FROM members
 UNION ALL SELECT $1,v.id,a.kind,a.code,a.category FROM members v
 JOIN catalog_alternates a ON a.generation=$2 AND a.identity=v.identity
 ON CONFLICT DO NOTHING
)
INSERT INTO affected SELECT id FROM members ON CONFLICT DO NOTHING
