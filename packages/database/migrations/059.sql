-- ATTACH would synchronously build every parent index. Preserve existing
-- child indexes (including catalog_small) by detaching in this transaction.
DO $$
DECLARE child record; idx record;
BEGIN
 CREATE TEMP TABLE old_catalog_parts ON COMMIT DROP AS
 SELECT c.oid::regclass AS part,pg_get_expr(c.relpartbound,c.oid) AS bounds
 FROM pg_inherits i JOIN pg_class c ON c.oid=i.inhrelid
 WHERE i.inhparent='catalog_entries'::regclass;
 FOR child IN SELECT * FROM old_catalog_parts LOOP
   EXECUTE format('ALTER TABLE catalog_entries DETACH PARTITION %s',child.part);
 END LOOP;
 FOR idx IN SELECT indexrelid::regclass AS name FROM pg_index i
    JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_am a ON a.oid=c.relam
    WHERE indrelid='catalog_entries'::regclass AND a.amname='gin' LOOP
   EXECUTE format('DROP INDEX %s',idx.name);
 END LOOP;
 FOR child IN SELECT * FROM old_catalog_parts LOOP
   EXECUTE format('ALTER TABLE catalog_entries ATTACH PARTITION %s %s',child.part,child.bounds);
 END LOOP;
END $$;
CREATE TABLE catalog_index_jobs(
 generation integer PRIMARY KEY REFERENCES catalog_generations ON DELETE CASCADE,
 text_ready boolean NOT NULL DEFAULT false,
 trigram boolean NOT NULL,
 attempts integer NOT NULL DEFAULT 0,
 due timestamptz NOT NULL DEFAULT now()
);
-- A nullable hint allows all existing rows and nontrivial titles to use the
-- canonical SQL normalizer. The key is never accepted from a provider.
ALTER TABLE catalog_entries ADD COLUMN match_key text;
DROP INDEX catalog_entries_generation_catalog_key_idx;
CREATE INDEX catalog_entries_generation_catalog_key_idx ON catalog_entries
 (generation,(coalesce(match_key,catalog_key(title,provider,kind,season,episode))) COLLATE "C")
 WHERE ref IS NULL;

-- Bounded batches keep nextval atomic with unrelated media writers. A gap
-- anywhere (including between batches) starts a separate translation range.
CREATE OR REPLACE FUNCTION catalog_allocate(list integer,first_slot integer,last_slot integer)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE start_slot integer:=first_slot;
BEGIN
 WHILE start_slot<=last_slot LOOP
   WITH allocated AS MATERIALIZED (
     SELECT pos,nextval('media_id_seq')::int-pos AS shift
     FROM generate_series(start_slot,least(last_slot::bigint,start_slot::bigint+32767)::int) pos
   ), runs AS (
     SELECT min(pos) AS lo,max(pos) AS hi,shift FROM allocated GROUP BY shift
   ), extended AS (
     UPDATE catalog_ranges r SET hi=x.hi FROM runs x
     WHERE r.playlist=list AND r.hi=x.lo-1 AND r.delta=x.shift RETURNING x.lo
   )
   INSERT INTO catalog_ranges SELECT list,lo,hi,shift FROM runs WHERE lo NOT IN (SELECT lo FROM extended);
   EXIT WHEN last_slot-start_slot<32768;
   start_slot:=start_slot+32768;
 END LOOP;
END $$;

-- Authenticated record boundaries for eligible personal replacements.
ALTER TABLE playlist_uploads ADD COLUMN comparison text;
ALTER TABLE playlists ADD COLUMN comparison text;
