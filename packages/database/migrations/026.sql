ALTER TABLE media ADD COLUMN completed boolean NOT NULL DEFAULT false;
    ALTER TABLE playlist_items ADD COLUMN series text, ADD COLUMN season integer, ADD COLUMN episode integer;
    CREATE INDEX episode_sequence ON playlist_items(series,season,episode,media) WHERE series IS NOT NULL;
