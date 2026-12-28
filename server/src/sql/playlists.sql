SELECT p.id,p.name,p.enabled,p.revision,p.handle,p.parts,p.quick,(SELECT identity FROM connections WHERE id=p.connection) AS "connectionRef",(SELECT kind FROM connections WHERE id=p.connection) AS "connectionKind",p.connection,(count(i.media)+(SELECT count(*) FROM playlist_shows s WHERE s.playlist=p.id))::int AS entries,
        coalesce(bool_and(i.kind='radio'),false) AS "radioOnly"
     FROM playlists p LEFT JOIN playlist_items i ON i.playlist=p.id WHERE p.owner=$1 AND (NOT $2::boolean OR p.connection IS NOT NULL)
     GROUP BY p.id ORDER BY COALESCE(p.display_position, 0), p.id DESC
