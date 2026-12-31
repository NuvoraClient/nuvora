-- Normalization happens in catalog_key. The picker compares those exact
-- identifiers for equality and pages by media ID, never by localized key order.
DROP INDEX catalog_entries_generation_catalog_key_idx;
CREATE INDEX catalog_entries_generation_catalog_key_idx ON catalog_entries
 (generation,catalog_key(title,provider,kind,season,episode) COLLATE "C")
 WHERE ref IS NULL;

-- Capture the final activity snapshot without scanning per-profile catalogs
-- while playback reservations are waiting to commit. Favorites have their own
-- existing partial index. Reset progress still counts as activity.
CREATE INDEX media_progress_activity ON media(owner,id)
 WHERE progress_updated IS NOT NULL OR seconds>0 OR completed;

-- Temporary M3U frames are already encrypted. Avoid base64 expansion and
-- attempts to compress ciphertext. Preserve unclaimed uploads across updates.
ALTER TABLE upload_frames ALTER COLUMN body TYPE bytea USING decode(body,'base64');
ALTER TABLE upload_frames ALTER COLUMN body SET STORAGE EXTERNAL;
