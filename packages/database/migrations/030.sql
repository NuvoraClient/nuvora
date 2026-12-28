ALTER TABLE playlists ADD COLUMN parts integer NOT NULL DEFAULT 15;
ALTER TABLE playlist_items ADD COLUMN usable boolean NOT NULL DEFAULT true;
CREATE VIEW active_items AS SELECT * FROM playlist_items WHERE usable;
CREATE TABLE lineup(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 media integer REFERENCES media ON DELETE CASCADE,
 kind text NOT NULL, code text NOT NULL, category text NOT NULL,
 PRIMARY KEY(playlist,media,kind,code)
);
CREATE INDEX lineup_by_group ON lineup(playlist,kind,code);
INSERT INTO lineup SELECT playlist,media,kind,'n:'||category,category FROM playlist_items;
CREATE TABLE lineup_selection(
 playlist integer REFERENCES playlists ON DELETE CASCADE, kind text, code text,
 PRIMARY KEY(playlist,kind,code)
);
CREATE TABLE playlist_shows(
 playlist integer REFERENCES playlists ON DELETE CASCADE, ref text, title text NOT NULL,
 code text NOT NULL, category text NOT NULL, poster text,
 PRIMARY KEY(playlist,ref)
);
ALTER TABLE playlist_stage DROP CONSTRAINT playlist_stage_pkey;
ALTER TABLE playlist_stage ADD COLUMN bucket text NOT NULL DEFAULT '';
ALTER TABLE playlist_stage ADD PRIMARY KEY(upload,fingerprint,bucket);
