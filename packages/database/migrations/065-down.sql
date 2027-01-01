DROP INDEX episode_sequence;
CREATE INDEX episode_sequence ON playlist_items(series,season,episode,media) WHERE series IS NOT NULL;
DELETE FROM migrations WHERE version=65;
