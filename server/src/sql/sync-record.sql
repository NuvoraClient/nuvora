INSERT INTO sync_records(owner,name,revision,data) VALUES($1,$2,$3,$4)
 ON CONFLICT(owner,name) DO UPDATE SET revision=excluded.revision,data=excluded.data
