INSERT INTO playlist_stage(upload,fingerprint,address,metadata,bucket)
 SELECT $1,x->>'fingerprint',x->>'address',x - 'address' - 'fingerprint',(x->>'kind')||':'||coalesce('i:'||(x->>'categoryId'),'n:'||(x->>'group'))
 FROM jsonb_array_elements($2::jsonb) x
 ON CONFLICT(upload,fingerprint,bucket) DO UPDATE SET metadata=excluded.metadata
