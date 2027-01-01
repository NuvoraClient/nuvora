-- Keep only the current attempt per connection. No provider URLs or response data.
ALTER TABLE catalog_jobs ADD COLUMN requested boolean NOT NULL DEFAULT false,
 ADD COLUMN started timestamptz, ADD COLUMN finished timestamptz,
 ADD COLUMN phase text, ADD COLUMN processed bigint NOT NULL DEFAULT 0,
 ADD COLUMN downloaded bigint NOT NULL DEFAULT 0, ADD COLUMN expected bigint;
