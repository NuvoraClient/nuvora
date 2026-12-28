ALTER TABLE media ADD COLUMN content_ref text;
CREATE INDEX media_identity ON media(owner,content_ref) WHERE content_ref IS NOT NULL;
CREATE TABLE retained_activity(
 owner integer REFERENCES profiles ON DELETE CASCADE,
 content_ref text NOT NULL, title text NOT NULL, kind text NOT NULL,
 favorite boolean NOT NULL, seconds double precision NOT NULL, completed boolean NOT NULL,
 progress_updated timestamptz, live_watched integer, PRIMARY KEY(owner,content_ref)
);
