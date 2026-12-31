-- The provider is the source of the replacement. Discard only derived, incomplete
-- identity checkpoints. The previous playable catalog stays intact.
DELETE FROM catalog_checkpoint;

-- Each row is a cleanup transaction, even when old sequence values interleave.
-- Store exact disjoint ranges so an unrelated playlist can never be reclaimed.
CREATE TABLE catalog_retired (
 batch bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 kind text NOT NULL CHECK (kind IN ('vod','episode')),
 ids int4multirange NOT NULL,
 entries integer NOT NULL CHECK(entries BETWEEN 1 AND 4096)
);
CREATE INDEX catalog_retired_playlist ON catalog_retired(playlist);
CREATE FUNCTION retired_ids() RETURNS int4multirange LANGUAGE SQL STABLE PARALLEL SAFE AS $$
 SELECT coalesce(range_agg(ids),'{}'::int4multirange) FROM catalog_retired
$$;
-- The scalar subquery is evaluated once in the reader's snapshot. The cleanup
-- transaction removes both physical data and its exclusion at the same commit.
CREATE VIEW current_media AS SELECT * FROM media WHERE NOT id <@ (SELECT retired_ids());
CREATE VIEW current_items AS SELECT * FROM playlist_items WHERE NOT media <@ (SELECT retired_ids());
CREATE VIEW current_lineup AS SELECT * FROM lineup WHERE NOT media <@ (SELECT retired_ids());
CREATE OR REPLACE VIEW active_items AS SELECT playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,usable FROM current_items WHERE usable;

-- A saved title may have an ID outside the new allocation. Its physical pin
-- is authoritative for lookup, portable archives and offline expansion.
CREATE OR REPLACE VIEW catalog_video AS
 SELECT p.id AS playlist,p.owner,p.connection,e.generation,e.slot,coalesce(k.media,e.slot+r.delta) AS id,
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
 LEFT JOIN catalog_pins k ON k.playlist=p.id AND k.slot=e.slot
 WHERE e.ref IS NULL;
CREATE OR REPLACE VIEW library_groups AS
 SELECT l.playlist,l.kind,l.code,l.category,l.media,1 AS entries FROM current_lineup l
 WHERE NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=l.playlist AND k.media=l.media)
 UNION ALL SELECT s.playlist,'episode',s.code,s.category,NULL,1 FROM playlist_shows s
 JOIN playlists p ON p.id=s.playlist WHERE p.generation IS NULL
 UNION ALL SELECT p.id,g.kind,g.code,g.category,NULL,g.entries FROM playlists p
 JOIN catalog_groups g ON g.generation=p.generation WHERE g.entries>0
 UNION ALL SELECT p.id,a.kind,a.code,a.category,NULL,1 FROM playlists p
 JOIN catalog_alternates a ON a.generation=p.generation;

-- Unattached COPY destinations have no readers. A failed or interrupted
-- build stays registered until the next sweep (or an offline downgrade).
CREATE TABLE catalog_builds(id integer PRIMARY KEY CHECK(id>0));

-- Preserve the schema 54 parser verbatim as the fallback. Keep catalog_key's
-- OID and identical results for existing expression indexes. The SQL wrapper
-- lets PostgreSQL inline the common path during bulk index construction.
DO $$ BEGIN
 EXECUTE format('CREATE FUNCTION public.catalog_key_full(title text, provider text, kind text, season int, episode int)
     RETURNS text LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE AS %L',
     (SELECT prosrc FROM pg_proc WHERE oid='public.catalog_key(text,text,text,integer,integer)'::regprocedure));
END $$;
CREATE OR REPLACE FUNCTION catalog_key(title text, provider text, kind text, season int, episode int)
RETURNS text LANGUAGE SQL IMMUTABLE PARALLEL SAFE AS $$
 SELECT CASE
   WHEN kind='vod' AND provider='' AND title COLLATE "C" ~
     '^[A-Za-z0-9]+( [A-Za-z0-9]+)* [(](18[89][0-9]|19[0-9]{2}|20[0-9]{2})[)]$'
   THEN 'name:' || lower(left(left(title,-7),256) COLLATE "C") || ':' || left(right(title,5),4)
   WHEN kind='vod' AND provider COLLATE "C" ~ '^tmdb:[1-9][0-9]{0,8}$' THEN provider
   ELSE public.catalog_key_full(title,provider,kind,season,episode) END
$$;
CREATE OR REPLACE FUNCTION catalog_show(text) RETURNS text LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
 SELECT CASE WHEN $1 COLLATE "C" ~ '^[A-Za-z0-9]+( [A-Za-z0-9]+)* [(](18[89][0-9]|19[0-9]{2}|20[0-9]{2})[)]$'
  THEN lower(left(left($1,-7),256) COLLATE "C")
  ELSE left(coalesce((public.catalog_dated(public.catalog_words($1)))[1], public.catalog_words($1)),256) END
$$;
