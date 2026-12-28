SELECT c.id,c.kind,c.label,c.mode,c.parts,c.addon_disabled || coalesce(x.addon_hidden,'[]'::jsonb) AS disabled
       FROM connections c LEFT JOIN profile_connections x ON x.connection=c.id AND x.profile=$1
       WHERE CASE WHEN $1::integer IS NULL THEN c.owner IS NULL ELSE x.enabled END ORDER BY c.id
