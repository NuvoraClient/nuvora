CREATE OR REPLACE VIEW library_groups AS
 SELECT l.playlist,l.kind,l.code,l.category,l.media,1 AS entries FROM lineup l
 WHERE NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=l.playlist AND k.media=l.media)
 UNION ALL SELECT s.playlist,'episode',s.code,s.category,NULL,1 FROM playlist_shows s
 JOIN playlists p ON p.id=s.playlist WHERE p.generation IS NULL
 UNION ALL SELECT p.id,g.kind,g.code,g.category,NULL,g.entries FROM playlists p
 JOIN catalog_groups g ON g.generation=p.generation WHERE g.entries>0;
DROP TABLE catalog_alternates;
DO $$ BEGIN
 IF EXISTS(SELECT FROM playlists WHERE generation IS NOT NULL) THEN
  RAISE EXCEPTION 'Expand catalogs before rollback';
 END IF;
END $$;
CREATE OR REPLACE VIEW catalog_video AS
 SELECT p.id AS playlist,p.owner,p.connection,e.generation,e.slot,e.slot+r.delta AS id,
        e.series IS NOT NULL AS has_series,e.content_ref AS content_key,e.identity,e.title,e.kind,e.category,e.code,e.provider,e.duration,e.address,
        encode(e.content_ref,'hex') AS content_ref,e.logo,encode(e.art_key,'hex') AS art_key,
        CASE WHEN e.series IS NOT NULL THEN encode(sha256(convert_to(p.owner||'|'||e.series,'UTF8')),'hex') END AS series,
        e.season,e.episode,e.connections,
        (NOT EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code='')
        OR EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code=e.code)) AS usable,
        (p.enabled AND x.enabled AND c.mode<>'direct') AS enabled
 FROM playlists p JOIN catalog_generations g ON g.id=p.generation AND g.connection=p.connection
 JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
 JOIN catalog_ranges r ON r.playlist=p.id
 JOIN catalog_entries e ON e.generation=p.generation AND e.slot BETWEEN r.lo AND r.hi
 WHERE e.ref IS NULL;
CREATE OR REPLACE FUNCTION catalog_pin(profile_id integer,media_id integer) RETURNS void LANGUAGE plpgsql AS $$
DECLARE item record;
BEGIN
 IF EXISTS(SELECT FROM media WHERE id=media_id) THEN RETURN; END IF;
 -- Resolve by range first. A computed public id alone cannot seek the slot index.
 SELECT v.* INTO item FROM catalog_ranges r
 JOIN playlists p ON p.id=r.playlist
 JOIN catalog_available v ON v.playlist=r.playlist AND v.slot=media_id-r.delta
 WHERE p.owner=profile_id AND media_id BETWEEN r.lo+r.delta AND r.hi+r.delta
   AND v.id=media_id AND v.usable AND v.enabled FOR SHARE OF p;
 IF NOT FOUND THEN RETURN; END IF;
 INSERT INTO media(id,owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
 VALUES(item.id,profile_id,encode(item.identity,'hex'),item.address,item.content_ref,
      item.title,item.kind,item.category,item.provider,item.duration) ON CONFLICT(id) DO NOTHING;
 IF NOT FOUND THEN RETURN; END IF;
 INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,uses_media_text)
 VALUES(item.playlist,item.id,item.title,item.kind,item.category,item.provider,item.duration,item.logo,
        item.series,item.season,item.episode,item.connections,item.art_key,true);
 INSERT INTO lineup VALUES(item.playlist,item.id,item.kind,item.code,item.category);
 INSERT INTO catalog_pins VALUES(item.playlist,item.slot,item.id);
END $$;

DROP FUNCTION catalog_overlap(integer,text[]);
DROP FUNCTION catalog_materialize(integer,integer,boolean);
DROP VIEW catalog_access;
ALTER TABLE upload_frames DROP COLUMN digest;
ALTER TABLE playlists DROP COLUMN guide_digest, DROP COLUMN guide_lineup;
ALTER TABLE catalog_generations DROP COLUMN personal;
DROP TABLE catalog_prior,catalog_checkpoint,catalog_jobs,catalog_releases;
DELETE FROM migrations WHERE version=56;
