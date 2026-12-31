SELECT /* catalog.shows */ row_to_json(v) FROM (
  SELECT t.ref,t.title,t.code,t.category,t.provider,t.series,
    EXISTS(SELECT FROM active_items i WHERE i.playlist=t.playlist AND i.series=t.series
      AND i.kind='episode' LIMIT 1) AS expanded
  FROM library_shows t JOIN playlists p ON p.id=t.playlist
  WHERE p.owner=$1 AND p.enabled AND t.playlist=$2 AND t.ref>$3
    AND (p.connection IS NULL OR EXISTS (
      SELECT 1 FROM profile_connections x JOIN connections c ON c.id=x.connection
      WHERE x.profile=p.owner AND x.connection=p.connection AND x.enabled AND c.mode<>'direct'
    ))
    AND (t.provider=ANY($4::text[]) OR catalog_show(t.title) IN (left(catalog_words($5),256),catalog_show($5)))
    AND (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=t.playlist AND kind='episode' AND code='')
      OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=t.playlist AND kind='episode' AND code=t.code))
  ORDER BY t.ref LIMIT 200
) v ORDER BY v.ref
