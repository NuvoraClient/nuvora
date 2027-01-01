-- Resolve one series before ordering its visible episodes. Keeping just
-- the series key lets PostgreSQL share it across an entire run of episodes.
DROP INDEX episode_sequence;
CREATE INDEX episode_sequence ON playlist_items(series) WHERE series IS NOT NULL;
