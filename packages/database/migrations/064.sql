CREATE OR REPLACE FUNCTION catalog_materialize(profile_id integer,media_id integer,overlap boolean) RETURNS void LANGUAGE plpgsql AS $$
DECLARE item record;
BEGIN
 IF EXISTS(SELECT FROM media WHERE id=media_id) THEN RETURN; END IF;
 -- Keep range resolution outside the catalog lookup. In a shared library,
 -- joining all grants first can scan every slot before filtering the public id.
 SELECT v.* INTO item FROM catalog_ranges r
 JOIN playlists p ON p.id=r.playlist
 CROSS JOIN LATERAL (
   SELECT a.* FROM catalog_available a
   WHERE a.playlist=r.playlist AND a.generation=p.generation
     AND a.slot=media_id-r.delta AND a.id=media_id OFFSET 0
 ) v
 WHERE p.owner=profile_id AND media_id BETWEEN r.lo+r.delta AND r.hi+r.delta
   AND ((v.usable AND v.enabled) OR (overlap AND p.connection IS NULL)) FOR SHARE OF p;
 IF NOT FOUND THEN RETURN; END IF;
 INSERT INTO media(id,owner,fingerprint,address,content_ref,title,kind,category,provider,duration,visible)
 VALUES(item.id,profile_id,encode(item.identity,'hex'),item.address,item.content_ref,
      item.title,item.kind,item.category,item.provider,item.duration,item.usable AND item.enabled) ON CONFLICT(id) DO NOTHING;
 IF NOT FOUND THEN RETURN; END IF;
 INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,usable,uses_media_text)
 VALUES(item.playlist,item.id,item.title,item.kind,item.category,item.provider,item.duration,item.logo,
        item.series,item.season,item.episode,item.connections,item.art_key,item.usable,item.connection IS NOT NULL);
 INSERT INTO lineup VALUES(item.playlist,item.id,item.kind,item.code,item.category);
 INSERT INTO catalog_pins VALUES(item.playlist,item.slot,item.id);
END $$;
