SELECT /* catalog.episodes */ json_build_object('episodes',count(*))
FROM playlists p JOIN playlist_shows t ON t.playlist=p.id
JOIN connections c ON c.id=p.connection
JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
JOIN playlist_items i ON i.playlist=p.id AND i.series=t.series
WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND x.enabled AND c.kind='xtream'
  AND c.mode<>'direct' AND t.ref=$3 AND t.series IS NOT NULL
  AND (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
    OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=t.code))
HAVING count(*)>0
