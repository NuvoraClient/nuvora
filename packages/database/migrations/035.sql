CREATE TABLE connections (
 identity uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
 id serial PRIMARY KEY, label text NOT NULL, kind text NOT NULL, secret text NOT NULL,
 mode text NOT NULL, expose boolean NOT NULL, lan boolean NOT NULL, capacity integer,
 owner integer REFERENCES profiles ON DELETE CASCADE, revision integer NOT NULL DEFAULT 1,
 hours integer NOT NULL DEFAULT 24,guide_hours integer NOT NULL DEFAULT 24,
 refreshed timestamptz,guided timestamptz,last_error text,lease timestamptz
);
CREATE TABLE profile_connections (
 profile integer REFERENCES profiles ON DELETE CASCADE,
 connection integer REFERENCES connections ON DELETE CASCADE,
 enabled boolean NOT NULL DEFAULT true, PRIMARY KEY(profile,connection)
);
ALTER TABLE playlists ADD COLUMN connection integer REFERENCES connections ON DELETE RESTRICT;
CREATE UNIQUE INDEX service_playlist ON playlists(owner,connection) WHERE connection IS NOT NULL;
ALTER TABLE playbacks ADD COLUMN connection integer REFERENCES connections ON DELETE CASCADE;
