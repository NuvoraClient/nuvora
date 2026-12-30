-- Flatten compact catalogs before removing the schema. Refuse to discard
-- any assignment if the offline conversion has not finished.
DO $$ BEGIN
 IF EXISTS(SELECT FROM playlists WHERE generation IS NOT NULL) THEN
  RAISE EXCEPTION 'Expand managed catalogs before rollback';
 END IF;
END $$;
ALTER TABLE programmes DROP COLUMN art_key;
ALTER TABLE guide_stage DROP COLUMN art_key;
DELETE FROM refresh_buckets b USING playlists p WHERE p.id=b.playlist AND p.connection IS NULL;
UPDATE playlists SET refresh_counts=NULL,refresh_revision=NULL WHERE connection IS NULL AND refresh_revision IS NOT NULL;
DELETE FROM playlist_uploads WHERE frames IS NOT NULL;
DROP TABLE upload_frames;
ALTER TABLE playlist_uploads DROP COLUMN frames;
DROP FUNCTION catalog_pin(integer,integer);
DROP VIEW library_groups,video_memberships;
DROP VIEW library_shows,catalog_available;
DROP VIEW catalog_series_rows,catalog_video;
DROP TABLE catalog_pins,catalog_ranges,catalog_groups,catalog_entries;
DROP FUNCTION catalog_allocate(integer,integer,integer);
ALTER TABLE playlists DROP COLUMN generation;
DROP TABLE catalog_generations;
DROP SEQUENCE catalog_generation_seq;
DROP INDEX lineup_media,guide_settings_media;
DELETE FROM migrations WHERE version=55;
