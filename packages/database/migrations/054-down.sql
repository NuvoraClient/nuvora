-- Older builds search canonical text only for quick playlists.
UPDATE playlist_items i SET uses_media_text=false FROM playlists p
WHERE p.id=i.playlist AND p.connection IS NOT NULL AND i.uses_media_text;
UPDATE playlists SET catalog_digest=NULL,refresh_revision=NULL,refresh_counts=NULL
WHERE connection IS NULL AND catalog_digest IS NOT NULL;
ALTER TABLE connections DROP COLUMN catalog_revision;
ALTER TABLE playlists DROP COLUMN feed_validator, DROP COLUMN canonical_search;
ALTER TABLE playlist_uploads DROP COLUMN upload_digest;
CREATE OR REPLACE FUNCTION catalog_key(title text, provider text, kind text, season int, episode int)
RETURNS text LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE AS $$
DECLARE
  external_id text := lower(provider);
  parts text[];
  head text := title;
  suffix text := '';
  words text;
BEGIN
  -- Expression statistics sample all kinds, including live channels.
  IF kind NOT IN ('vod','episode') THEN RETURN NULL; END IF;
  FOR attempt IN 1..2 LOOP
    -- Numeric playlist identifiers are common and cannot be catalog IDs.
    IF starts_with(external_id,'imdb:') THEN external_id := substr(external_id,6); END IF;
    IF starts_with(external_id,'t') THEN
      IF external_id ~ '^(tt[0-9]{7,10}|tvdb:[1-9][0-9]{0,8})$'
          OR (kind='vod' AND external_id ~ '^tmdb:[1-9][0-9]{0,8}$') THEN
        RETURN external_id;
      END IF;
      IF kind='episode' THEN
        parts := regexp_match(external_id, '^(tt[0-9]{7,10}|tmdb:[1-9][0-9]{0,8}):([0-9]{1,4}):([0-9]{1,5})$');
        IF parts IS NOT NULL THEN
          RETURN parts[1] || ':' || parts[2]::int || ':' || parts[3]::int;
        END IF;
      END IF;
    END IF;
    EXIT WHEN attempt=2 OR (strpos(title,'[')=0 AND strpos(title,'{')=0);
    external_id := substring(title FROM '[\[{](tt[0-9]+|(?:tmdb|tvdb):[0-9:]+)[\]}]');
  END LOOP;
  IF kind='episode' THEN
    IF strpos(title,'S')>0 OR strpos(title,'s')>0 THEN
      parts := regexp_match(title COLLATE "pg_unicode_fast",
        '(^.*?)(?<![[:alnum:]])[sS]([0-9]{1,4})[ ._-]*[eE]([0-9]{1,5})(?![0-9])');
    END IF;
    IF parts IS NOT NULL THEN
      head := parts[1];
      season := parts[2]::int;
      episode := parts[3]::int;
    END IF;
    IF season IS NULL OR episode IS NULL THEN RETURN NULL; END IF;
    suffix := ':' || season || ':' || episode;
  END IF;
  words := public.catalog_words(head);
  parts := public.catalog_dated(words);
  IF parts IS NOT NULL THEN
    RETURN 'name:' || left(parts[1],256) || ':' || parts[2] || suffix;
  ELSIF kind='episode' THEN
    RETURN 'bare:' || left(words,256) || suffix;
  END IF;
  RETURN NULL;
END $$;
DELETE FROM migrations WHERE version=54;
