WITH input AS (
     SELECT * FROM jsonb_to_recordset($2::jsonb) AS x(fingerprint text,address text,title text,kind text,"group" text,"providerId" text,duration integer,logo text,"archiveDays" integer,"archiveZone" text,series text,season integer,episode integer,connections integer)
   ), saved AS (INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,duration)
   SELECT $1,x.fingerprint,x.address,x.title,x.kind,x."group",x."providerId",x.duration
   FROM input x
   ON CONFLICT(owner,fingerprint) DO UPDATE SET visible=true,title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration
   RETURNING id,fingerprint)
   INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,uses_media_text)
   SELECT $3,s.id,x.title,x.kind,x."group",x."providerId",x.duration,x.logo,x."archiveDays",x."archiveZone",x.series,x.season,x.episode,x.connections,true FROM saved s JOIN input x USING(fingerprint)
   ON CONFLICT(playlist,media) DO UPDATE SET uses_media_text=true,title=excluded.title,kind=excluded.kind,category=excluded.category,provider=excluded.provider,duration=excluded.duration,logo=excluded.logo,
     archive_days=excluded.archive_days,archive_zone=excluded.archive_zone,series=excluded.series,season=excluded.season,episode=excluded.episode,connections=excluded.connections
