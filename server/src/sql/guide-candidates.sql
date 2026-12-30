WITH channels AS (
      SELECT DISTINCT ON (i.media) i.media AS id,coalesce(m.channel_number::text || ' · ','') || coalesce(m.channel_name,CASE WHEN $3::int IS NULL THEN m.title ELSE i.title END) AS channel,i.playlist,
        coalesce(s.channel,i.provider) AS provider,coalesce(s.minutes,0)*60 AS delta
      FROM active_items i JOIN playlists p ON p.id=i.playlist
      -- Drive the channel list from memberships even before the first ANALYZE.
      JOIN LATERAL (SELECT id,title,category,kind,channel_name,channel_number,favorite
                    FROM media WHERE id=i.media AND owner=p.owner AND visible LIMIT 1) m ON true
      LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
      WHERE p.owner=$1 AND p.enabled AND i.kind='live'
        AND CASE WHEN $3 IS NULL THEN m.kind='live' ELSE i.playlist=$3 END AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND CASE WHEN $3::int IS NULL THEN m.category ELSE i.category END NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)
        AND (NOT $4::boolean OR m.favorite) AND ($5::text IS NULL OR CASE WHEN $3 IS NULL THEN m.category ELSE i.category END=$5)
        AND ($6::int IS NULL OR m.id IN (SELECT cm.media FROM channel_group_members cm JOIN channel_groups cg ON cg.id=cm.group_id WHERE cg.owner=$1 AND cg.id=$6))
      ORDER BY i.media,p.quick DESC,p.id
    )
