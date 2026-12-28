SELECT p.id,i.category,min(i.media) FROM playlists p JOIN active_items i ON i.playlist=p.id
    JOIN media m ON m.id=i.media
    WHERE p.owner=$1 AND p.enabled AND ($2::int IS NULL OR p.id=$2) AND m.favorite AND m.owner=$1 AND m.visible AND i.kind='live'
    AND ($2::integer IS NOT NULL OR (m.kind='live' AND m.category=i.category))
    AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND i.category NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)
    GROUP BY p.id,i.category
