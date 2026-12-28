CREATE TABLE sync_state(
 owner integer PRIMARY KEY REFERENCES accounts ON DELETE CASCADE,
 epoch uuid NOT NULL DEFAULT gen_random_uuid(), cursor integer NOT NULL DEFAULT 0
);
CREATE TABLE sync_records(
 owner integer REFERENCES accounts ON DELETE CASCADE,
 name text NOT NULL, revision integer NOT NULL, data jsonb,
 PRIMARY KEY(owner,name), UNIQUE(owner,revision)
);
CREATE TABLE sync_receipts(
 owner integer REFERENCES accounts ON DELETE CASCADE, operation uuid,
 result jsonb NOT NULL, created timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(owner,operation)
);
CREATE TABLE sync_policy(
 owner integer REFERENCES accounts ON DELETE CASCADE,
 name text NOT NULL,data jsonb NOT NULL,PRIMARY KEY(owner,name)
);
CREATE TABLE refresh_leases(
 playlist integer REFERENCES playlists ON DELETE CASCADE, kind text,
 holder integer, expires timestamptz, updated timestamptz,
 PRIMARY KEY(playlist,kind)
);
ALTER TABLE sessions ADD COLUMN synced timestamptz;
