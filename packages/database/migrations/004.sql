ALTER TABLE sessions ADD COLUMN refresh_digest text UNIQUE;
ALTER TABLE sessions ADD COLUMN access_expires timestamptz;
UPDATE sessions SET access_expires=expires;
ALTER TABLE sessions ALTER COLUMN access_expires SET NOT NULL;
CREATE INDEX session_expiry ON sessions(expires);
CREATE TABLE used_refresh (
 digest text PRIMARY KEY,
 device integer NOT NULL REFERENCES sessions(id) ON DELETE CASCADE
);
CREATE INDEX used_refresh_device ON used_refresh(device);
