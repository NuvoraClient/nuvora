-- Record the startup inventory once, even on an installation with no sources.
CREATE TABLE catalog_releases(version text PRIMARY KEY, started timestamptz NOT NULL DEFAULT now());
CREATE TABLE catalog_jobs(
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 version text NOT NULL REFERENCES catalog_releases ON DELETE CASCADE,
 connection integer REFERENCES connections ON DELETE CASCADE,
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 state text NOT NULL DEFAULT 'queued' CHECK(state IN ('queued','running','retry','failed','done')),
 attempts integer NOT NULL DEFAULT 0, due timestamptz NOT NULL DEFAULT now(),
 CHECK(num_nonnulls(connection,playlist)=1),
 UNIQUE(version,connection), UNIQUE(version,playlist)
);
CREATE INDEX catalog_work ON catalog_jobs(due,id) WHERE state IN ('queued','retry');
-- Local conversion checkpoints carry no provider strings or decrypted URLs.
CREATE TABLE catalog_checkpoint(
 playlist integer PRIMARY KEY REFERENCES playlists ON DELETE CASCADE, revision integer NOT NULL,
 last_media integer NOT NULL DEFAULT 0, mapped bigint NOT NULL DEFAULT 0, complete boolean NOT NULL DEFAULT false
);
CREATE TABLE catalog_prior(
 playlist integer REFERENCES catalog_checkpoint ON DELETE CASCADE, first_media integer,
 media integer[] NOT NULL, identities bytea[] NOT NULL,
 CHECK (cardinality(media) BETWEEN 1 AND 4096 AND cardinality(media)=cardinality(identities)),
 PRIMARY KEY(playlist,first_media)
);
ALTER TABLE catalog_generations ADD COLUMN personal integer REFERENCES playlists ON DELETE SET NULL;
CREATE INDEX catalog_personal ON catalog_generations(personal) WHERE personal IS NOT NULL;
ALTER TABLE upload_frames ADD COLUMN digest bytea;
ALTER TABLE playlists ADD COLUMN guide_digest bytea;
ALTER TABLE playlists ADD COLUMN guide_lineup bytea;

-- A private generation has exactly one named playlist. An orphaned
-- connection can never turn into a personal catalog.
CREATE VIEW catalog_access AS
SELECT p.id,p.owner,p.generation,p.connection,p.name,c.kind,c.mode,
       (p.enabled AND (g.personal=p.id OR (x.enabled AND c.mode<>'direct'))) IS TRUE AS enabled
FROM playlists p JOIN catalog_generations g ON g.id=p.generation
LEFT JOIN connections c ON c.id=p.connection
LEFT JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
WHERE (g.connection=p.connection AND x.profile=p.owner) OR
      (g.personal=p.id AND g.connection IS NULL AND p.connection IS NULL AND NOT p.quick);
CREATE OR REPLACE VIEW catalog_video AS
 SELECT p.id AS playlist,p.owner,p.connection,e.generation,e.slot,e.slot+r.delta AS id,
        e.series IS NOT NULL AS has_series,e.content_ref AS content_key,e.identity,e.title,e.kind,e.category,e.code,e.provider,e.duration,e.address,
        encode(e.content_ref,'hex') AS content_ref,e.logo,encode(e.art_key,'hex') AS art_key,
        CASE WHEN p.connection IS NULL THEN e.series WHEN e.series IS NOT NULL THEN encode(sha256(convert_to(p.owner||'|'||e.series,'UTF8')),'hex') END AS series,
        e.season,e.episode,e.connections,
        (NOT EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code='')
        OR EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code=e.code)) AS usable,
        p.enabled
 FROM catalog_access p
 JOIN catalog_ranges r ON r.playlist=p.id
 JOIN catalog_entries e ON e.generation=p.generation AND e.slot BETWEEN r.lo AND r.hi
 WHERE e.ref IS NULL;
CREATE OR REPLACE FUNCTION catalog_materialize(profile_id integer,media_id integer,overlap boolean) RETURNS void LANGUAGE plpgsql AS $$
DECLARE item record;
BEGIN
 IF EXISTS(SELECT FROM media WHERE id=media_id) THEN RETURN; END IF;
 -- Resolve by range first. A computed public id alone cannot seek the slot index.
 SELECT v.* INTO item FROM catalog_ranges r
 JOIN playlists p ON p.id=r.playlist
 JOIN catalog_available v ON v.playlist=r.playlist AND v.slot=media_id-r.delta
 WHERE p.owner=profile_id AND media_id BETWEEN r.lo+r.delta AND r.hi+r.delta
   AND v.id=media_id AND ((v.usable AND v.enabled) OR (overlap AND p.connection IS NULL)) FOR SHARE OF p;
 IF NOT FOUND THEN RETURN; END IF;
 INSERT INTO media(id,owner,fingerprint,address,content_ref,title,kind,category,provider,duration,visible)
 VALUES(item.id,profile_id,encode(item.identity,'hex'),item.address,item.content_ref,
      item.title,item.kind,item.category,item.provider,item.duration,item.usable AND item.enabled) ON CONFLICT(id) DO NOTHING;
 IF NOT FOUND THEN RETURN; END IF;
 INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,usable,uses_media_text)
 VALUES(item.playlist,item.id,item.title,item.kind,item.category,item.provider,item.duration,item.logo,
        item.series,item.season,item.episode,item.connections,item.art_key,item.usable,item.connection IS NOT NULL);
 INSERT INTO lineup VALUES(item.playlist,item.id,item.kind,item.code,item.category);
 INSERT INTO catalog_pins VALUES(item.playlist,item.slot,item.id);
END $$;

CREATE OR REPLACE FUNCTION catalog_pin(profile_id integer,media_id integer) RETURNS void LANGUAGE sql AS $$
 SELECT catalog_materialize(profile_id,media_id,false)
$$;

-- When a second personal playlist uses a URL, both memberships must
-- point to the original media id even if the first playlist is disabled.
CREATE FUNCTION catalog_overlap(profile_id integer, keys text[]) RETURNS void LANGUAGE sql AS $$
 SELECT catalog_materialize(profile_id,e.slot+r.delta,true)
 FROM playlists p JOIN catalog_generations g ON g.personal=p.id AND g.id=p.generation
 CROSS JOIN unnest(keys) AS k(identity)
 JOIN catalog_entries e ON e.generation=g.id AND e.identity=decode(k.identity,'hex')
 JOIN catalog_ranges r ON r.playlist=p.id AND e.slot BETWEEN r.lo AND r.hi
 WHERE p.owner=profile_id AND p.connection IS NULL
 AND NOT EXISTS(SELECT FROM catalog_pins pin WHERE pin.playlist=p.id AND pin.slot=e.slot)
$$;

-- Only store memberships beyond the canonical video row. They follow the
-- generation on grants, without duplicating unrelated titles per profile.
CREATE TABLE catalog_alternates(
 generation int REFERENCES catalog_generations ON DELETE CASCADE, identity bytea,
 kind text, code text, category text NOT NULL,
 PRIMARY KEY(generation,identity,kind,code)
);
CREATE OR REPLACE VIEW library_groups AS
 SELECT l.playlist,l.kind,l.code,l.category,l.media,1 AS entries FROM lineup l
 WHERE NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=l.playlist AND k.media=l.media)
 UNION ALL SELECT s.playlist,'episode',s.code,s.category,NULL,1 FROM playlist_shows s
 JOIN playlists p ON p.id=s.playlist WHERE p.generation IS NULL
 UNION ALL SELECT p.id,g.kind,g.code,g.category,NULL,g.entries FROM playlists p
 JOIN catalog_groups g ON g.generation=p.generation WHERE g.entries>0
 UNION ALL SELECT p.id,a.kind,a.code,a.category,NULL,1 FROM playlists p
 JOIN catalog_alternates a ON a.generation=p.generation;
