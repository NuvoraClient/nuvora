ALTER TABLE accounts ADD COLUMN playback_limit integer
    CHECK(playback_limit IS NULL OR (playback_limit > 0 AND NOT admin));
CREATE TABLE playbacks(
 id serial PRIMARY KEY,
 device integer NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
 expires timestamptz NOT NULL
);
CREATE INDEX playback_device ON playbacks(device);
CREATE INDEX playback_expiry ON playbacks(expires);
