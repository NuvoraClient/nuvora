CREATE TABLE group_order(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 kind text NOT NULL, category text NOT NULL, position bigint NOT NULL,
 PRIMARY KEY(playlist,kind,category)
);
