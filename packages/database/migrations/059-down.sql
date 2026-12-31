ALTER TABLE playlists DROP COLUMN comparison;
ALTER TABLE playlist_uploads DROP COLUMN comparison;
DROP TABLE catalog_index_jobs;
ALTER TABLE catalog_entries DROP COLUMN match_key;
CREATE INDEX catalog_entries_generation_catalog_key_idx ON catalog_entries
 (generation,catalog_key(title,provider,kind,season,episode) COLLATE "C") WHERE ref IS NULL;
CREATE INDEX ON catalog_entries USING gin(to_tsvector('simple',title || ' ' || category)) WHERE ref IS NULL;
DO $$ BEGIN
 IF EXISTS(SELECT FROM pg_extension WHERE extname='pg_trgm') THEN
   CREATE INDEX ON catalog_entries USING gin(lower(title) gin_trgm_ops);
 END IF;
END $$;
CREATE OR REPLACE FUNCTION catalog_allocate(list integer,first_slot integer,last_slot integer)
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
DELETE FROM migrations WHERE version=59;
