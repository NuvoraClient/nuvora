DROP INDEX media_progress_activity;
DROP INDEX catalog_entries_generation_catalog_key_idx;
CREATE INDEX catalog_entries_generation_catalog_key_idx ON catalog_entries
 (generation,catalog_key(title,provider,kind,season,episode)) WHERE ref IS NULL;
ALTER TABLE upload_frames ALTER COLUMN body TYPE text USING replace(encode(body,'base64'),E'\n','');
ALTER TABLE upload_frames ALTER COLUMN body SET STORAGE EXTENDED;
DELETE FROM migrations WHERE version=58;
