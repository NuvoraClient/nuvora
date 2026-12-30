WITH matches AS (
      SELECT i.playlist,i.title,i.logo AS image,'movie' AS kind FROM active_items i
        JOIN playlists p ON p.id=i.playlist JOIN media m ON m.id=i.media
        WHERE p.owner=$1 AND p.enabled AND m.owner=$1 AND m.visible AND i.kind='vod'
          AND i.logo IS NOT NULL AND guide_art_title(i.title)=guide_art_title($2)
      UNION ALL
      SELECT playlist,title,logo,'movie' FROM catalog_available
        WHERE owner=$1 AND enabled AND usable AND kind='vod' AND logo IS NOT NULL
          AND guide_art_title(title)=guide_art_title($2)
      UNION ALL
      SELECT s.playlist,s.title,s.poster,'show' FROM library_shows s JOIN playlists p ON p.id=s.playlist
        WHERE p.owner=$1 AND p.enabled AND s.poster IS NOT NULL AND guide_art_title(s.title)=guide_art_title($2)
          AND (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
          OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=s.code))
    )
    SELECT DISTINCT ON(kind,lower(btrim(title))) playlist,image FROM matches
      WHERE lower(btrim($2))=guide_art_title($2) OR lower(btrim(title))=lower(btrim($2))
      ORDER BY kind,lower(btrim(title)),playlist LIMIT 2
