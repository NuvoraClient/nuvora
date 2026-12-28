WITH source AS (
      SELECT p.id AS playlist,i.archive_days,i.archive_zone,coalesce(x.channel,i.provider) AS channel,coalesce(x.minutes,0)*60 AS delta
      FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
      LEFT JOIN guide_settings x ON x.media=i.media AND x.playlist=i.playlist
      WHERE m.owner=$1 AND p.owner=m.owner AND m.visible AND p.enabled AND m.id=$2 AND i.kind='live'
        AND (CASE WHEN $4::int IS NULL THEN m.kind='live' ELSE p.id=$4 END)
        AND m.id NOT IN (SELECT media FROM hidden_channels WHERE owner=$1 AND media IS NOT NULL)
        AND CASE WHEN $4 IS NULL THEN m.category ELSE i.category END NOT IN (SELECT name FROM hidden_channels WHERE owner=$1 AND media IS NULL)
      ORDER BY p.quick DESC,p.id LIMIT 1
    )
