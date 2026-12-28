SELECT /* playlist.shows */ t.ref,t.title,t.code,t.category,t.poster,t.provider FROM playlist_shows t JOIN playlists p ON t.playlist=p.id
      WHERE p.owner=$1 AND p.enabled AND p.id=$2 AND (lower(t.title) LIKE lower($3) ESCAPE '!' OR t.provider=$5) AND
      (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
       OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=t.code))
       ORDER BY t.title,t.ref LIMIT 50 OFFSET $4
