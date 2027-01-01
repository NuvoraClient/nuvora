-- Compare the complete accepted set, including the case where a channel
-- was deselected. The API reports all accepted programmes, including matches.
-- Resolve each eligible channel once per playlist. A correlated lookup for
-- every programme can repeatedly scan the same large lineup during refresh.
WITH channels AS MATERIALIZED (
 SELECT provider AS channel FROM playlist_items WHERE playlist=$1 AND kind='live' AND NOT $3::boolean
 UNION
 SELECT channel FROM guide_settings WHERE playlist=$1 AND channel IS NOT NULL AND NOT $3
), accepted AS MATERIALIZED (
 SELECT s.channel,s.starts,s.ends,s.title,s.description,s.artwork,s.art_key
 FROM guide_stage s WHERE s.upload=$2 AND $3
 UNION ALL
 SELECT s.channel,s.starts,s.ends,s.title,s.description,s.artwork,s.art_key
 FROM guide_stage s JOIN channels USING(channel) WHERE s.upload=$2 AND NOT $3
), removed AS (
 DELETE FROM programmes p WHERE p.playlist=$1 AND NOT EXISTS(
   SELECT FROM accepted a WHERE a.channel=p.channel AND a.starts=p.starts)
), written AS (
 INSERT INTO programmes AS p(playlist,channel,starts,ends,title,description,artwork,art_key)
 SELECT $1,a.* FROM accepted a LEFT JOIN programmes b
     ON b.playlist=$1 AND b.channel=a.channel AND b.starts=a.starts
 WHERE b.starts IS NULL OR (b.ends,b.title,b.description,b.art_key,b.artwork IS NULL)
    IS DISTINCT FROM (a.ends,a.title,a.description,a.art_key,a.artwork IS NULL)
 ON CONFLICT(playlist,channel,starts) DO UPDATE SET ends=excluded.ends,title=excluded.title,
    description=excluded.description,artwork=excluded.artwork,art_key=excluded.art_key
)
SELECT count(*)::int AS processed FROM accepted
