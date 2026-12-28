ALTER TABLE playlists ADD COLUMN display_position integer CHECK(display_position > 0);
