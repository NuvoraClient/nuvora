-- Only for a new, connection-scoped playlist with unique identities. The
-- stream adapter supplies every category id and never emits episodes here.
WITH input AS MATERIALIZED (
  SELECT * FROM unnest($6::text[],$7::text[],$8::text[],$9::text[],$10::text[],
      $11::text[],$12::text[],$13::text[],$14::text[],$15::text[],$16::text[],$17::text[])
    AS x(fingerprint,address,content_ref,title,kind,category,code,provider,logo,art_key,ref,modified)
), shows AS (
  INSERT INTO playlist_shows(playlist,ref,title,code,category,poster,provider,series,source_revision,modified,art_key)
  SELECT $2,ref,title,'i:'||code,category,logo,provider,
    encode(sha256(convert_to($1::integer || '|xtream/' || $4::integer || '/' || ref,'UTF8')),'hex'),$5,modified,art_key
  FROM input WHERE ref IS NOT NULL
), saved AS (
  INSERT INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,visible)
  SELECT $1,fingerprint,address,content_ref,title,kind,category,provider,$3
  FROM input WHERE ref IS NULL RETURNING id,fingerprint
), memberships AS MATERIALIZED (
  SELECT s.id,x.title,x.kind,x.category,x.provider,x.logo,x.art_key,x.code
  FROM saved s JOIN input x USING(fingerprint)
), groups AS (
  INSERT INTO lineup(playlist,media,kind,code,category)
  SELECT $2,id,kind,'i:'||code,category FROM memberships
)
INSERT /* playlist.initial */ INTO playlist_items(playlist,media,title,kind,category,provider,logo,art_key)
SELECT $2,id,title,kind,category,provider,logo,art_key FROM memberships
