CREATE TEMP TABLE incoming_shows ON COMMIT DROP AS
  SELECT DISTINCT ON (metadata->>'showRef') metadata->>'showRef' AS ref,
    metadata->>'title' AS title,
    coalesce('i:'||(metadata->>'categoryId'),'n:'||(metadata->>'group')) AS code,
    metadata->>'group' AS category,metadata->>'logo' AS poster,metadata->>'providerId' AS provider,
    metadata->>'artKey' AS art_key,metadata->>'modified' AS modified,coalesce(c.catalog_revision,c.revision) AS source_revision,
    CASE WHEN c.kind='xtream' THEN
      encode(sha256(convert_to(p.owner || '|xtream/' || p.connection || '/' || (metadata->>'showRef'), 'UTF8')),'hex')
    END AS series
  FROM playlist_stage s JOIN playlists p ON p.id=$1 LEFT JOIN connections c ON c.id=p.connection
  WHERE $3::boolean AND s.upload=$2 AND metadata ? 'showRef'
  ORDER BY metadata->>'showRef',seq
