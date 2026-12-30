-- Older servers invalidate the whole series section on an undated expansion.
UPDATE playlists SET catalog_digest=NULL WHERE id IN (SELECT playlist FROM unversioned_expansions);
DROP TABLE unversioned_expansions,refresh_buckets;
DROP INDEX stage_order;
ALTER TABLE playlists DROP COLUMN refresh_revision, DROP COLUMN refresh_counts;
DELETE FROM migrations WHERE version=53;
