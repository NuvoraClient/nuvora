ALTER TABLE media ADD COLUMN visible boolean NOT NULL DEFAULT true;
CREATE TABLE playlists(
 id serial PRIMARY KEY, owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 name text NOT NULL, enabled boolean NOT NULL DEFAULT true, quick boolean NOT NULL DEFAULT false,
 revision integer NOT NULL DEFAULT 1, handle uuid NOT NULL DEFAULT gen_random_uuid()
);
CREATE INDEX playlist_owner ON playlists(owner,id);
CREATE UNIQUE INDEX quick_imports ON playlists(owner) WHERE quick;
CREATE TABLE playlist_items(
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 media integer NOT NULL REFERENCES media ON DELETE CASCADE,
 title text NOT NULL,kind text NOT NULL,category text NOT NULL,provider text NOT NULL,duration integer,
 PRIMARY KEY(playlist,media)
);
CREATE INDEX media_sources ON playlist_items(media,playlist);
INSERT INTO playlists(owner,name,quick) SELECT DISTINCT owner,'Imported files',true FROM media;
INSERT INTO playlist_items SELECT p.id,m.id,m.title,m.kind,m.category,m.provider,m.duration
 FROM media m JOIN playlists p ON p.owner=m.owner;
CREATE UNLOGGED TABLE playlist_uploads(
 token text PRIMARY KEY, owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 expires timestamptz NOT NULL DEFAULT now()+interval '30 minutes'
);
CREATE INDEX stage_expiry ON playlist_uploads(expires);
CREATE UNLOGGED TABLE playlist_stage(
 upload text NOT NULL REFERENCES playlist_uploads ON DELETE CASCADE,
 fingerprint text NOT NULL, address text NOT NULL, seq bigserial, metadata jsonb NOT NULL,
 PRIMARY KEY(upload,fingerprint)
);
