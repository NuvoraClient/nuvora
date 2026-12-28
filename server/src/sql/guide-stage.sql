INSERT INTO guide_stage(upload,channel,starts,ends,title,description,artwork)
      SELECT $1,channel,"start",stop,title,description,artwork
      FROM jsonb_to_recordset($2::jsonb) AS x(channel text,"start" bigint,stop bigint,title text,description text,artwork text)
      ON CONFLICT DO NOTHING
