ALTER TABLE playlist_items ADD COLUMN logo text;
CREATE TABLE channel_logos(
 media integer PRIMARY KEY REFERENCES media ON DELETE CASCADE,
 revision integer NOT NULL CHECK(revision>0),
 pixels text CHECK(length(pixels)=32768)
);
