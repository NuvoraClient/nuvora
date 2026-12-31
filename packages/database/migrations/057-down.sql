DO $$ BEGIN
 IF EXISTS(SELECT FROM catalog_retired) OR EXISTS(SELECT FROM playlists WHERE generation IS NOT NULL) THEN
   RAISE EXCEPTION 'Drain retired rows and expand catalogs before rollback';
 END IF;
END $$;
CREATE OR REPLACE VIEW active_items AS SELECT playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,usable FROM playlist_items WHERE usable;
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
CREATE OR REPLACE VIEW library_groups AS
 SELECT l.playlist,l.kind,l.code,l.category,l.media,1 AS entries FROM lineup l
 WHERE NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=l.playlist AND k.media=l.media)
 UNION ALL SELECT s.playlist,'episode',s.code,s.category,NULL,1 FROM playlist_shows s
 JOIN playlists p ON p.id=s.playlist WHERE p.generation IS NULL
 UNION ALL SELECT p.id,g.kind,g.code,g.category,NULL,g.entries FROM playlists p
 JOIN catalog_groups g ON g.generation=p.generation WHERE g.entries>0
 UNION ALL SELECT p.id,a.kind,a.code,a.category,NULL,1 FROM playlists p
 JOIN catalog_alternates a ON a.generation=p.generation;
DROP VIEW current_media,current_items,current_lineup;
DROP FUNCTION retired_ids();
DROP TABLE catalog_retired;
DELETE FROM migrations WHERE version=57;
DO $$ DECLARE n integer;
BEGIN
 FOR n IN SELECT id FROM catalog_builds LOOP
   EXECUTE format('DROP TABLE catalog_part_%s',n);
 END LOOP;
END $$;
DROP TABLE catalog_builds;
DO $$ BEGIN
 EXECUTE format('CREATE OR REPLACE FUNCTION public.catalog_key(title text, provider text, kind text, season int, episode int)
     RETURNS text LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE AS %L',
     (SELECT prosrc FROM pg_proc WHERE oid='public.catalog_key_full(text,text,text,integer,integer)'::regprocedure));
END $$;
DROP FUNCTION catalog_key_full(text,text,text,integer,integer);
CREATE OR REPLACE FUNCTION catalog_show(text) RETURNS text LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
 SELECT left(coalesce((public.catalog_dated(public.catalog_words($1)))[1], public.catalog_words($1)),256)
$$;
