-- Resolve each eligible channel once per playlist. A correlated lookup for
-- every programme can repeatedly scan the same large lineup during refresh.
WITH channels AS MATERIALIZED (
 SELECT provider AS channel FROM playlist_items WHERE playlist=$1 AND kind='live' AND NOT $3::boolean
 UNION
 SELECT channel FROM guide_settings WHERE playlist=$1 AND channel IS NOT NULL AND NOT $3
), accepted AS (
 SELECT s.channel,s.starts,s.ends,s.title,s.description,s.artwork,s.art_key
 FROM guide_stage s WHERE s.upload=$2 AND $3
 UNION ALL
 SELECT s.channel,s.starts,s.ends,s.title,s.description,s.artwork,s.art_key
 FROM guide_stage s JOIN channels USING(channel) WHERE s.upload=$2 AND NOT $3
)
