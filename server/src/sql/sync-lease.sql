INSERT INTO refresh_leases(playlist,kind,holder,expires) VALUES($1,$2,$3,now()+interval '20 minutes')
 ON CONFLICT(playlist,kind) DO UPDATE SET holder=$3,expires=excluded.expires
 WHERE (refresh_leases.expires IS NULL OR refresh_leases.expires<=now()) AND
 (refresh_leases.updated IS NULL OR (refresh_leases.updated<=now()-$4::integer*interval '1 minute'
   AND ($5::bigint IS NULL OR refresh_leases.updated<to_timestamp($5::bigint)))) RETURNING holder
