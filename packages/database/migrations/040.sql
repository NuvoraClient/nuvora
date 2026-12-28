ALTER TABLE connections ADD COLUMN parts integer NOT NULL DEFAULT 15 CHECK(parts BETWEEN 1 AND 15),
 ADD COLUMN provider_progress boolean NOT NULL DEFAULT false CHECK(NOT provider_progress OR (owner IS NOT NULL AND kind IN ('jellyfin','emby','plex')));
CREATE TABLE preferred_groups(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 kind text NOT NULL, category text NOT NULL, position integer NOT NULL,
 PRIMARY KEY(playlist,kind,category)
);
