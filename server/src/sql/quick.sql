WITH input AS MATERIALIZED (
  SELECT * FROM unnest($3::text[],$4::text[],$5::text[],$6::text[],$7::text[],$8::text[],
    $9::text[],$10::text[],$11::text[],$12::text[],$13::text[],$14::int[],$15::int[],$16::int[],$17::int[],$18::int[])
    AS x(fingerprint,address,content_ref,title,kind,category,provider,logo,art_key,archive_zone,series,
          duration,archive_days,season,episode,connections)
), saved AS (
  INSERT INTO media AS m(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
  SELECT $1,fingerprint,address,content_ref,title,kind,category,provider,duration FROM input
  ON CONFLICT(owner,fingerprint) DO UPDATE SET visible=true,title=excluded.title,kind=excluded.kind,
      category=excluded.category,provider=excluded.provider,duration=excluded.duration
  WHERE (m.visible,m.title,m.kind,m.category,m.provider,m.duration)
    IS DISTINCT FROM (true,excluded.title,excluded.kind,excluded.category,excluded.provider,excluded.duration)
  RETURNING id,fingerprint
), existing AS (
  SELECT id,fingerprint FROM saved UNION ALL
  SELECT m.id,m.fingerprint FROM input x CROSS JOIN LATERAL
    (SELECT id,fingerprint FROM media WHERE owner=$1 AND fingerprint=x.fingerprint LIMIT 1) m
    WHERE NOT EXISTS (SELECT FROM saved WHERE fingerprint=x.fingerprint)
)
INSERT INTO playlist_items AS i(playlist,media,title,kind,category,provider,duration,logo,art_key,
    archive_days,archive_zone,series,season,episode,connections,uses_media_text)
SELECT $2,s.id,x.title,x.kind,x.category,x.provider,x.duration,x.logo,x.art_key,x.archive_days,
    x.archive_zone,x.series,x.season,x.episode,x.connections,true FROM existing s JOIN input x USING(fingerprint)
ON CONFLICT(playlist,media) DO UPDATE SET uses_media_text=true,title=excluded.title,kind=excluded.kind,
    category=excluded.category,provider=excluded.provider,duration=excluded.duration,logo=excluded.logo,
    art_key=excluded.art_key,archive_days=excluded.archive_days,archive_zone=excluded.archive_zone,
    series=excluded.series,season=excluded.season,episode=excluded.episode,connections=excluded.connections
WHERE NOT i.uses_media_text OR
 (i.title,i.kind,i.category,i.provider,i.duration,i.art_key,i.logo IS NULL,i.archive_days,i.archive_zone,i.series,i.season,i.episode,i.connections)
 IS DISTINCT FROM
 (excluded.title,excluded.kind,excluded.category,excluded.provider,excluded.duration,excluded.art_key,excluded.logo IS NULL,excluded.archive_days,excluded.archive_zone,excluded.series,excluded.season,excluded.episode,excluded.connections)
