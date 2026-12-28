CREATE TABLE programmes(
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 channel text NOT NULL, starts bigint NOT NULL, ends bigint NOT NULL,
 title text NOT NULL, description text NOT NULL,
 PRIMARY KEY(playlist,channel,starts)
);
CREATE INDEX live_providers ON playlist_items(playlist,provider) WHERE kind='live';
CREATE UNLOGGED TABLE guide_stage(
 upload text NOT NULL, expires timestamptz NOT NULL DEFAULT now()+interval '30 minutes',
 channel text NOT NULL, starts bigint NOT NULL, ends bigint NOT NULL,
 title text NOT NULL, description text NOT NULL,
 PRIMARY KEY(upload,channel,starts)
);
CREATE INDEX guide_expiry ON guide_stage(expires);
