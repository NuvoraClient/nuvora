CREATE TABLE guide_settings(
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 media integer NOT NULL REFERENCES media ON DELETE CASCADE,
 channel text, minutes integer NOT NULL CHECK(minutes BETWEEN -1440 AND 1440),
 PRIMARY KEY(playlist,media)
);
CREATE INDEX manual_channels ON guide_settings(playlist,channel) WHERE channel IS NOT NULL;
