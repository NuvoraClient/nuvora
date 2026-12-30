SELECT p.id,p.name,p.enabled,p.revision,p.handle,p.parts,p.quick,c.identity AS "connectionRef",
       c.kind AS "connectionKind",p.connection,coalesce(s.items+s.shows,0)::int AS entries,
       coalesce(s.items>0 AND s.items=s.radio,false) AS "radioOnly"
FROM playlists p LEFT JOIN connections c ON c.id=p.connection LEFT JOIN playlist_stats s ON s.playlist=p.id
WHERE p.owner=$1 AND (NOT $2::boolean OR p.connection IS NOT NULL)
ORDER BY COALESCE(p.display_position,0),p.id DESC
