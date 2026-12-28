INSERT INTO sync_writers(owner,epoch,writer,sequence,fingerprint,results) VALUES($1,$2,$3,$4,$5,$6)
         ON CONFLICT(owner,epoch,writer) DO UPDATE SET sequence=excluded.sequence,
         fingerprint=excluded.fingerprint,results=excluded.results
