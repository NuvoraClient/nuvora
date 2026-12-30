-- Derived search keys only. Keep the original provider data for playback and
-- Android's final MediaMatch check. Bound keys even for malformed long titles.
CREATE FUNCTION public.catalog_words(text) RETURNS text LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
  SELECT btrim(regexp_replace(lower(normalize($1, NFKC) COLLATE "pg_unicode_fast"),
                             '[^[:alnum:]]+', ' ', 'g'))
$$;

CREATE FUNCTION public.catalog_dated(text) RETURNS text[] LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
  SELECT regexp_match($1 COLLATE "C",
    '^(.+) (18[89][0-9]|19[0-9]{2}|20[0-9]{2})(?: (?:2160p|4k|1080p|720p|480p|hdr|sdr|uhd|hevc|av1|h264|h265|x264|x265|mp4|mkv|webm|avi|mov|m4v|ts))*$')
$$;

CREATE FUNCTION catalog_show(text) RETURNS text LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
  SELECT left(coalesce((public.catalog_dated(public.catalog_words($1)))[1], public.catalog_words($1)),256)
$$;

-- One key per usable membership. Provider and bracketed IDs take precedence.
-- An undated episode is only a candidate when the client resolved its show.
CREATE FUNCTION catalog_key(title text, provider text, kind text, season int, episode int)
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

-- Fetch the matching membership for authorization and playback metadata.
-- Keep the B-tree narrow so repeated keys can share posting lists.
CREATE INDEX catalog_matches ON playlist_items(catalog_key(title,provider,kind,season,episode))
  WHERE usable AND kind IN ('vod','episode');
CREATE INDEX catalog_shows ON playlist_shows(playlist,catalog_show(title),ref);
-- Quick imports supply the canonical title and category until the playlist
-- becomes a regular one. Reuse the media indexes for these rows. Existing
-- and restored memberships keep their own text without a migration rewrite.
ALTER TABLE playlist_items ADD COLUMN uses_media_text boolean NOT NULL DEFAULT false;
CREATE FUNCTION separate_playlist_text() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE public.playlist_items SET uses_media_text=false
    WHERE playlist=NEW.id AND uses_media_text;
  RETURN NULL;
END $$;
CREATE TRIGGER separate_playlist_text AFTER UPDATE OF quick ON playlists
  FOR EACH ROW WHEN (OLD.quick AND NOT NEW.quick) EXECUTE FUNCTION separate_playlist_text();
CREATE INDEX playlist_text ON playlist_items USING gin(to_tsvector('simple',title || ' ' || category))
  WHERE usable AND NOT uses_media_text;

-- Partial indexes alone do not provide the selectivity of expressions
-- across the whole table. Without these statistics a rare name can cost
-- a full ordered scan, even when only one index entry matches.
CREATE STATISTICS playlist_words ON (to_tsvector('simple',title || ' ' || category)) FROM playlist_items;
CREATE STATISTICS playlist_keys ON (catalog_key(title,provider,kind,season,episode)) FROM playlist_items;
CREATE STATISTICS channel_names ON (lower(title)) FROM media;
CREATE STATISTICS playlist_channel_names ON (lower(title)) FROM playlist_items;

-- Exact show lookup for track metadata, including pre-upgrade Xtream episodes.
ALTER TABLE playlists ADD COLUMN catalog_digest text[];
CREATE INDEX playlist_episodes ON playlist_items(playlist) WHERE kind='episode';
ALTER TABLE playlist_items ADD COLUMN art_key text;
ALTER TABLE playlist_shows ADD COLUMN series text, ADD COLUMN source_revision integer,
  ADD COLUMN modified text, ADD COLUMN art_key text;
UPDATE playlist_shows s SET series=encode(sha256(convert_to(p.owner || '|xtream/' || p.connection || '/' || s.ref, 'UTF8')),'hex')
  FROM playlists p JOIN connections c ON c.id=p.connection
  WHERE p.id=s.playlist AND c.kind='xtream';
CREATE INDEX catalog_series ON playlist_shows(playlist,series) WHERE series IS NOT NULL;

-- Keep totals in the same transaction as imports, group edits, cascades and
-- restore. One aggregate update per playlist per statement, never per item.
CREATE TABLE playlist_stats(
  playlist integer PRIMARY KEY REFERENCES playlists ON DELETE CASCADE,
  items bigint NOT NULL DEFAULT 0, radio bigint NOT NULL DEFAULT 0,
  live bigint NOT NULL DEFAULT 0, shows bigint NOT NULL DEFAULT 0
);
INSERT INTO playlist_stats(playlist,items,radio,live)
  SELECT playlist,count(*),count(*) FILTER (WHERE kind='radio'),count(*) FILTER (WHERE kind='live' AND usable)
  FROM playlist_items GROUP BY playlist;
INSERT INTO playlist_stats(playlist,shows)
  SELECT playlist,count(*) FROM playlist_shows GROUP BY playlist
  ON CONFLICT (playlist) DO UPDATE SET shows=excluded.shows;

CREATE FUNCTION catalog_totals() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP <> 'INSERT' THEN
    IF TG_TABLE_NAME='playlist_items' THEN
      UPDATE public.playlist_stats s SET items=s.items-d.items,radio=s.radio-d.radio,live=s.live-d.live
        FROM (SELECT playlist,count(*) AS items,count(*) FILTER (WHERE kind='radio') AS radio,
                     count(*) FILTER (WHERE kind='live' AND usable) AS live FROM removed GROUP BY playlist) d
        WHERE s.playlist=d.playlist;
    ELSE
      UPDATE public.playlist_stats s SET shows=s.shows-d.shows
        FROM (SELECT playlist,count(*) AS shows FROM removed GROUP BY playlist) d
        WHERE s.playlist=d.playlist;
    END IF;
  END IF;
  IF TG_OP <> 'DELETE' THEN
    IF TG_TABLE_NAME='playlist_items' THEN
      INSERT INTO public.playlist_stats(playlist,items,radio,live)
        SELECT playlist,count(*),count(*) FILTER (WHERE kind='radio'),count(*) FILTER (WHERE kind='live' AND usable)
        FROM added GROUP BY playlist ORDER BY playlist
        ON CONFLICT (playlist) DO UPDATE SET items=playlist_stats.items+excluded.items,
          radio=playlist_stats.radio+excluded.radio,live=playlist_stats.live+excluded.live;
    ELSE
      INSERT INTO public.playlist_stats(playlist,shows)
        SELECT playlist,count(*) FROM added GROUP BY playlist ORDER BY playlist
        ON CONFLICT (playlist) DO UPDATE SET shows=playlist_stats.shows+excluded.shows;
    END IF;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER items_added AFTER INSERT ON playlist_items REFERENCING NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION catalog_totals();
CREATE TRIGGER items_removed AFTER DELETE ON playlist_items REFERENCING OLD TABLE AS removed FOR EACH STATEMENT EXECUTE FUNCTION catalog_totals();
CREATE TRIGGER items_changed AFTER UPDATE ON playlist_items REFERENCING OLD TABLE AS removed NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION catalog_totals();
CREATE TRIGGER shows_added AFTER INSERT ON playlist_shows REFERENCING NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION catalog_totals();
CREATE TRIGGER shows_removed AFTER DELETE ON playlist_shows REFERENCING OLD TABLE AS removed FOR EACH STATEMENT EXECUTE FUNCTION catalog_totals();
CREATE TRIGGER shows_changed AFTER UPDATE ON playlist_shows REFERENCING OLD TABLE AS removed NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION catalog_totals();

-- A media row can occur in several playlists. Keep independent per-profile
-- totals for the overview and the unfiltered, deduplicated Live TV guide.
CREATE TABLE media_stats(
  owner integer REFERENCES profiles ON DELETE CASCADE, kind text, visible boolean, entries bigint NOT NULL,
  PRIMARY KEY(owner,kind,visible)
);
INSERT INTO media_stats SELECT owner,kind,visible,count(*) FROM media GROUP BY owner,kind,visible;
CREATE FUNCTION media_totals() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='DELETE' THEN
    UPDATE public.media_stats s SET entries=s.entries-d.n
      FROM (SELECT owner,kind,visible,count(*) AS n FROM removed GROUP BY owner,kind,visible) d
      WHERE (s.owner,s.kind,s.visible)=(d.owner,d.kind,d.visible);
  ELSIF TG_OP='INSERT' THEN
    INSERT INTO public.media_stats
      SELECT owner,kind,visible,count(*) FROM added GROUP BY owner,kind,visible ORDER BY owner,kind,visible
      ON CONFLICT(owner,kind,visible) DO UPDATE SET entries=media_stats.entries+excluded.entries;
  ELSE
    -- A progress or favorite change never takes a write lock on the totals.
    INSERT INTO public.media_stats
      SELECT owner,kind,visible,sum(n) FROM (
        SELECT owner,kind,visible,1 AS n FROM added
        UNION ALL SELECT owner,kind,visible,-1 FROM removed
      ) delta GROUP BY owner,kind,visible HAVING sum(n)<>0 ORDER BY owner,kind,visible
      ON CONFLICT(owner,kind,visible) DO UPDATE SET entries=media_stats.entries+excluded.entries;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER media_added AFTER INSERT ON media REFERENCING NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION media_totals();
CREATE TRIGGER media_removed AFTER DELETE ON media REFERENCING OLD TABLE AS removed FOR EACH STATEMENT EXECUTE FUNCTION media_totals();
CREATE TRIGGER media_changed AFTER UPDATE ON media REFERENCING OLD TABLE AS removed NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION media_totals();

-- Find the earliest programme of each playlist without walking its channels.
CREATE INDEX programme_start ON programmes(playlist,starts);

-- Use the extension only when it is already available to this role. The
-- literal substring query still works on a restricted PostgreSQL install.
DO $channels$
BEGIN
  IF EXISTS(SELECT 1 FROM pg_extension WHERE extname='pg_trgm') THEN
    CREATE INDEX channel_titles ON media USING gin(lower(title) gin_trgm_ops)
      WHERE visible AND kind='live';
    CREATE INDEX playlist_channel_titles ON playlist_items USING gin(lower(title) gin_trgm_ops)
      WHERE usable AND kind='live' AND NOT uses_media_text;
  END IF;
EXCEPTION WHEN insufficient_privilege OR undefined_object THEN
  RAISE NOTICE 'Channel title indexing unavailable';
END $channels$;

ANALYZE media;
ANALYZE playlist_items;
ANALYZE playlist_shows;
