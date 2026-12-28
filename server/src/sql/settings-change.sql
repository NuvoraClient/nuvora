WITH next AS (INSERT INTO sync_state(owner,cursor) VALUES($1,1) ON CONFLICT(owner) DO UPDATE SET cursor=sync_state.cursor+1 RETURNING cursor)
 INSERT INTO sync_records SELECT $1,$2,cursor,$3::jsonb FROM next ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data,revision=excluded.revision
