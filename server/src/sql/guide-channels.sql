SELECT m.id,coalesce(m.channel_number::text || ' · ','') || coalesce(m.channel_name,CASE WHEN $3::int IS NULL THEN m.title ELSE i.title END) AS channel FROM media m
      LEFT JOIN active_items i ON i.media=m.id AND i.playlist=$3
      LEFT JOIN playlists p ON p.id=i.playlist AND p.owner=m.owner AND p.enabled
      WHERE m.owner=$1 AND m.id>$7 AND m.visible AND CASE WHEN $3 IS NULL THEN m.kind='live' ELSE i.kind='live' AND p.id IS NOT NULL END
        AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND CASE WHEN $3::int IS NULL THEN m.category ELSE i.category END NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)
        AND (NOT $4::boolean OR m.favorite) AND ($5::text IS NULL OR CASE WHEN $3 IS NULL THEN m.category ELSE i.category END=$5)
        AND ($6::int IS NULL OR m.id IN (SELECT cm.media FROM channel_group_members cm JOIN channel_groups cg ON cg.id=cm.group_id WHERE cg.owner=$1 AND cg.id=$6))
        AND (strpos(lower(CASE WHEN $3 IS NULL THEN m.title ELSE i.title END),lower($2))>0 OR strpos(lower(coalesce(m.channel_number::text || ' · ','') || coalesce(m.channel_name,CASE WHEN $3::int IS NULL THEN m.title ELSE i.title END)),lower($2))>0)
      ORDER BY m.id LIMIT 51
