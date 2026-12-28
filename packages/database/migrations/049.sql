DO $picker$
   BEGIN
     IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name='pg_trgm') THEN
       CREATE EXTENSION IF NOT EXISTS pg_trgm;
       CREATE INDEX picker_titles ON media USING gin(lower(title) gin_trgm_ops)
         WHERE visible AND kind IN ('vod','episode');
       CREATE INDEX picker_show_titles ON playlist_shows USING gin(lower(title) gin_trgm_ops);
     END IF;
   EXCEPTION WHEN insufficient_privilege OR undefined_object THEN
     RAISE NOTICE 'Title indexing unavailable';
   END $picker$;
