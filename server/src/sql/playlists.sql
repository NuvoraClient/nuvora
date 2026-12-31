SELECT p.id,p.name,p.enabled,p.revision,p.handle,p.parts,p.quick,c.identity AS "connectionRef",
       c.kind AS "connectionKind",p.connection,(coalesce(s.items,0)-coalesce((SELECT sum(entries) FROM catalog_retired WHERE playlist=p.id),0)+coalesce(g.shows,s.shows,0)+coalesce(g.movies+g.episodes,0)
        -(SELECT count(*) FROM catalog_pins WHERE playlist=p.id))::int AS entries,
       coalesce(g.movies+g.episodes+g.shows,0)=0 AND coalesce(s.items>0 AND s.items=s.radio,false) AS "radioOnly"
FROM playlists p LEFT JOIN catalog_generations g ON g.id=p.generation LEFT JOIN connections c ON c.id=p.connection LEFT JOIN playlist_stats s ON s.playlist=p.id
WHERE p.owner=$1 AND (NOT $2::boolean OR p.connection IS NOT NULL)
ORDER BY COALESCE(p.display_position,0),p.id DESC
