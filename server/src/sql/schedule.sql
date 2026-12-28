WITH /* guide.schedule */ channels AS (
      SELECT DISTINCT ON(i.media) i.media,i.playlist,p.name,i.archive_days,coalesce(s.channel,i.provider) AS provider,
coalesce(s.minutes,0)*60 AS delta,$4::bigint-coalesce(s.minutes,0)*60 AS instant
      FROM active_items i JOIN playlists p ON p.id=i.playlist
      LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
      WHERE p.owner=$1 AND p.enabled AND i.media=ANY($2::int[]) AND i.kind='live'
AND ($3::int IS NULL OR p.id=$3)
      ORDER BY i.media,p.quick DESC,p.id
    )
    SELECT c.media,c.name,l.revision,(SELECT jsonb_strip_nulls(jsonb_agg(g ORDER BY g.start)) FROM ({schedule}) g) AS guide
    FROM channels c LEFT JOIN channel_logos l ON l.media=c.media AND l.pixels IS NOT NULL
