CREATE FUNCTION guide_art_title(text) RETURNS text LANGUAGE sql IMMUTABLE STRICT AS
   $$ SELECT lower(btrim(regexp_replace(btrim($1), ' +[(][12][0-9]{3}[)]$', ''))) $$;
   CREATE INDEX guide_movie_art ON playlist_items (guide_art_title(title),playlist)
     WHERE kind='vod' AND usable AND logo IS NOT NULL;
   CREATE INDEX guide_series_art ON playlist_shows (guide_art_title(title),playlist)
     WHERE poster IS NOT NULL;
