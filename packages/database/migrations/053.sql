-- Rebuildable comparison data. The stamp identifies a complete set of buckets
-- for a particular connection revision. Never backfill during startup.
ALTER TABLE playlists ADD COLUMN refresh_revision integer, ADD COLUMN refresh_counts integer[];
CREATE TABLE refresh_buckets(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 section smallint, slot smallint, digest bytea NOT NULL, entries bytea NOT NULL,
 PRIMARY KEY(playlist,section,slot)
);
CREATE TABLE unversioned_expansions(
 playlist integer, ref text,
 PRIMARY KEY(playlist,ref),
 FOREIGN KEY(playlist,ref) REFERENCES playlist_shows ON DELETE CASCADE
);
-- Read a publication in insertion order without sorting encrypted addresses.
CREATE INDEX stage_order ON playlist_stage(upload,seq);
