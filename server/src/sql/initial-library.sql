-- A new managed playlist owns its fingerprints exclusively. Share canonical
-- text with the library index. Restored and personal rows remain independent.
WITH input AS MATERIALIZED (
  SELECT x.*, CASE WHEN ref IS NULL THEN nextval('media_id_seq')::int END AS id
  FROM unnest($6::text[],$7::text[],$8::text[],$9::text[],$10::text[],
      $11::text[],$12::text[],$13::text[],$14::text[],$15::text[],$16::text[],$17::text[],
      $18::text[],$19::text[],$20::int[],$21::int[],$22::int[],$23::int[],$24::int[])
    AS x(fingerprint,address,content_ref,title,kind,category,code,provider,logo,art_key,ref,modified,
          archive_zone,series,duration,archive_days,season,episode,connections)
), shows AS (
  INSERT INTO playlist_shows(playlist,ref,title,code,category,poster,provider,series,source_revision,modified,art_key)
  SELECT $2,ref,title,coalesce('i:'||code,'n:'||category),category,logo,provider,
    encode(sha256(convert_to($1::integer || '|xtream/' || $4::integer || '/' || ref,'UTF8')),'hex'),$5,modified,art_key
  FROM input WHERE ref IS NOT NULL
), saved AS (
  INSERT INTO media(id,owner,fingerprint,address,content_ref,title,kind,category,provider,visible,duration)
  SELECT id,$1,fingerprint,address,content_ref,title,kind,category,provider,$3,duration
  FROM input WHERE ref IS NULL
), memberships AS MATERIALIZED (
  SELECT id,title,kind,category,provider,logo,art_key,code,
    duration,archive_days,archive_zone,series,season,episode,connections
  FROM input WHERE ref IS NULL
), groups AS (
  INSERT INTO lineup(playlist,media,kind,code,category)
  SELECT $2,id,kind,coalesce('i:'||code,'n:'||category),category FROM memberships
)
INSERT /* playlist.initial */ INTO playlist_items(playlist,media,title,kind,category,provider,logo,art_key,
    duration,archive_days,archive_zone,series,season,episode,connections,uses_media_text)
SELECT $2,id,title,kind,category,provider,logo,art_key,duration,archive_days,archive_zone,series,season,episode,connections,$4::integer IS NOT NULL FROM memberships
