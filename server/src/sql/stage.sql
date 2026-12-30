INSERT /* playlist.stage */ INTO playlist_stage(upload,fingerprint,address,bucket,metadata)
SELECT $1, x.* FROM unnest($2::text[],$3::text[],$4::text[],$5::jsonb[]) x
ON CONFLICT(upload,fingerprint,bucket) DO UPDATE SET metadata=excluded.metadata
