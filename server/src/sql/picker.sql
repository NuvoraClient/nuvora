SELECT p.id,p.name,p.enabled,p.revision,p.handle,p.parts,p.quick,p.connection,
             c.identity AS "connectionRef",c.kind AS "connectionKind"
           FROM playlists p LEFT JOIN connections c ON c.id=p.connection
           WHERE p.owner=$1 AND (NOT $2::boolean OR p.connection IS NOT NULL)
           ORDER BY COALESCE(p.display_position, 0), p.id DESC
