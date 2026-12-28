SELECT p.id,c.name,c.first_id FROM playlists p CROSS JOIN LATERAL (SELECT i.category AS name,i.media AS first_id FROM active_items i
      JOIN LATERAL (SELECT 1 FROM media m WHERE m.id=i.media AND m.owner=$1 AND m.visible AND i.kind='live'
    AND ($2::integer IS NOT NULL OR (m.kind='live' AND m.category=i.category))
    AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND i.category NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL) LIMIT 1) matched ON true
      WHERE i.kind='live' AND i.playlist=p.id
      ORDER BY i.category,i.media LIMIT 1) c
      WHERE p.owner=$1 AND p.enabled AND ($2::int IS NULL OR p.id=$2)
    UNION ALL
    SELECT g.id,c.name,c.first_id FROM channels g CROSS JOIN LATERAL (SELECT i.category AS name,i.media AS first_id FROM active_items i
      JOIN LATERAL (SELECT 1 FROM media m WHERE m.id=i.media AND m.owner=$1 AND m.visible AND i.kind='live'
    AND ($2::integer IS NOT NULL OR (m.kind='live' AND m.category=i.category))
    AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND i.category NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL) LIMIT 1) matched ON true
      WHERE i.kind='live' AND i.playlist=g.id AND i.category>g.name
      ORDER BY i.category,i.media LIMIT 1) c
