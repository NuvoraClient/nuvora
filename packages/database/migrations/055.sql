-- Managed video metadata belongs to a connection. Only a playlist assignment
-- grants a profile access. Small generations share one physical partition.
-- Foreign key probes during deletion must seek by media alone. The
-- playlist-first keys do not bound these checks with several profiles.
CREATE INDEX lineup_media ON lineup(media);
CREATE INDEX guide_settings_media ON guide_settings(media);
CREATE SEQUENCE catalog_generation_seq AS integer;
CREATE TABLE catalog_generations(
 id integer PRIMARY KEY, connection integer REFERENCES connections ON DELETE SET NULL,
 revision integer NOT NULL, high_slot integer NOT NULL DEFAULT 0,
 movies integer NOT NULL DEFAULT 0, episodes integer NOT NULL DEFAULT 0,
 shows integer NOT NULL DEFAULT 0
);
ALTER TABLE playlists ADD COLUMN generation integer REFERENCES catalog_generations;
CREATE INDEX catalog_assignments ON playlists(generation) WHERE generation IS NOT NULL;
CREATE TABLE catalog_entries(
 generation integer NOT NULL,slot integer NOT NULL,identity bytea NOT NULL,
 address text,content_ref bytea,title text NOT NULL,kind text NOT NULL,
 category text NOT NULL,code text NOT NULL,provider text NOT NULL,logo text,art_key bytea,
 ref text,modified text,series text,season integer,episode integer,duration integer,connections integer,
 PRIMARY KEY(generation,slot),UNIQUE(generation,identity)
) PARTITION BY RANGE(generation);
CREATE TABLE catalog_small PARTITION OF catalog_entries FOR VALUES FROM (MINVALUE) TO (0);
CREATE INDEX ON catalog_entries(generation,kind,slot);
CREATE INDEX ON catalog_entries(generation,content_ref) WHERE content_ref IS NOT NULL;
CREATE INDEX ON catalog_entries(generation,series,season,episode) WHERE series IS NOT NULL;
CREATE UNIQUE INDEX ON catalog_entries(generation,ref) WHERE ref IS NOT NULL;
CREATE INDEX ON catalog_entries(generation,provider) WHERE ref IS NOT NULL;
CREATE INDEX ON catalog_entries(generation,catalog_show(title),ref) WHERE ref IS NOT NULL;
CREATE INDEX ON catalog_entries(generation,catalog_key(title,provider,kind,season,episode)) WHERE ref IS NULL;
CREATE INDEX ON catalog_entries USING gin(to_tsvector('simple',title || ' ' || category)) WHERE ref IS NULL;
CREATE INDEX ON catalog_entries(guide_art_title(title)) WHERE logo IS NOT NULL;
DO $$ BEGIN
 IF EXISTS(SELECT FROM pg_extension WHERE extname='pg_trgm') THEN
   CREATE INDEX ON catalog_entries USING gin(lower(title) gin_trgm_ops);
 END IF;
END $$;
CREATE TABLE catalog_groups(
 generation integer REFERENCES catalog_generations ON DELETE CASCADE,
 kind text,code text,category text,entries integer NOT NULL,
 PRIMARY KEY(generation,kind,code,category)
);

-- A run of consecutive IDs needs only one mapping, even on a million entries.
-- Never assume nextval calls from different importers cannot interleave.
CREATE TABLE catalog_ranges(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 lo integer,hi integer NOT NULL,delta integer NOT NULL,
 PRIMARY KEY(playlist,lo),CHECK(hi>=lo)
);
CREATE INDEX catalog_by_media ON catalog_ranges((lo+delta),(hi+delta));
CREATE FUNCTION catalog_allocate(list integer,first_slot integer,last_slot integer)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE first_id integer; offset_id integer; current_id integer; start_slot integer:=first_slot;
BEGIN
 IF last_slot<first_slot THEN RETURN; END IF;
 first_id:=nextval('media_id_seq');
 offset_id:=first_id-first_slot;
 FOR pos IN first_slot+1..last_slot LOOP
   current_id:=nextval('media_id_seq');
   IF current_id-pos<>offset_id THEN
     INSERT INTO catalog_ranges VALUES(list,start_slot,pos-1,offset_id);
     start_slot:=pos;
     offset_id:=current_id-pos;
   END IF;
 END LOOP;
 INSERT INTO catalog_ranges VALUES(list,start_slot,last_slot,offset_id);
END $$;

-- Only interacted-with videos need physical profile records. Their existing
-- media rows remain the authority for activity, sync and playback sessions.
CREATE TABLE catalog_pins(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 slot integer,media integer UNIQUE NOT NULL REFERENCES media ON DELETE CASCADE,
 PRIMARY KEY(playlist,slot)
);
CREATE VIEW catalog_video AS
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
CREATE VIEW catalog_available AS
 SELECT v.* FROM catalog_video v WHERE NOT EXISTS(
    SELECT FROM catalog_pins k WHERE k.playlist=v.playlist AND k.slot=v.slot OFFSET 0
 );
CREATE VIEW catalog_series_rows AS
 SELECT p.id AS playlist,e.ref,e.title,e.code,e.category,e.logo AS poster,e.provider,
  encode(sha256(convert_to(p.owner||'|xtream/'||p.connection||'/'||e.ref,'UTF8')),'hex') AS series,
  g.revision AS source_revision,e.modified,encode(e.art_key,'hex') AS art_key
 FROM playlists p JOIN catalog_generations g ON g.id=p.generation AND g.connection=p.connection
 JOIN catalog_entries e ON e.generation=p.generation AND e.ref IS NOT NULL;
CREATE VIEW library_shows AS
 SELECT playlist,ref,title,code,category,poster,provider,series,source_revision,modified,art_key FROM playlist_shows
 UNION ALL SELECT v.* FROM catalog_series_rows v
 WHERE NOT EXISTS(SELECT FROM playlist_shows s WHERE s.playlist=v.playlist AND s.ref=v.ref OFFSET 0);

CREATE FUNCTION catalog_pin(profile_id integer,media_id integer) RETURNS void LANGUAGE plpgsql AS $$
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

CREATE VIEW video_memberships AS
 SELECT playlist,media,title,kind,category,provider,duration,series,season,episode FROM active_items WHERE kind IN ('vod','episode')
 UNION ALL SELECT playlist,id,title,kind,category,provider,duration,series,season,episode FROM catalog_available WHERE has_series AND enabled AND usable;

-- Group counts include the unpublished-to-profile rows exactly once.
CREATE VIEW library_groups AS
 SELECT l.playlist,l.kind,l.code,l.category,l.media,1 AS entries FROM lineup l
 WHERE NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=l.playlist AND k.media=l.media)
 UNION ALL SELECT s.playlist,'episode',s.code,s.category,NULL,1 FROM playlist_shows s
 JOIN playlists p ON p.id=s.playlist WHERE p.generation IS NULL
 UNION ALL SELECT p.id,g.kind,g.code,g.category,NULL,g.entries FROM playlists p
 JOIN catalog_groups g ON g.generation=p.generation WHERE g.entries>0;

-- Random encryption nonces must not turn identical artwork into a change.
ALTER TABLE programmes ADD COLUMN art_key bytea;
ALTER TABLE guide_stage ADD COLUMN art_key bytea;

-- Named uploads are disposable. A crash invalidates the token and all its
-- frames together. Address-bearing frames are authenticated ciphertext.
CREATE UNLOGGED TABLE upload_frames(
 upload text REFERENCES playlist_uploads ON DELETE CASCADE,
 frame integer,body text NOT NULL,PRIMARY KEY(upload,frame)
);
ALTER TABLE playlist_uploads ADD COLUMN frames integer;
