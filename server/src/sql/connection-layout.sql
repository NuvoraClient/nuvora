UPDATE profile_connections x SET direct_layout=$4::jsonb FROM connections c
       WHERE x.profile=$1 AND c.id=$2 AND c.revision=$3 AND c.id=x.connection AND x.enabled AND c.mode='direct'
       AND c.kind IN ('m3u','xtream') AND c.expose RETURNING x.connection
