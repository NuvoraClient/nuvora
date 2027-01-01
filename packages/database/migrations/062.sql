-- Scheduled and synchronous attempts may have no row in the startup queue.
ALTER TABLE connections ADD COLUMN refresh_finished timestamptz;

-- The worker and the Dashboard use the same assignment and timing rules.
-- NULL disables a timer. An interval without a first success is due immediately.
CREATE VIEW connection_refresh_plan AS
 SELECT id, lease,
   CASE WHEN hours>0 THEN coalesce(refresh_due,refreshed+hours*interval '1 hour','-infinity') END AS library_at,
   CASE WHEN guide_hours>0 THEN coalesce(guide_due,guided+guide_hours*interval '1 hour','-infinity') END AS guide_at,
   all_profiles AND (refreshed IS NOT NULL OR hours>0 OR guide_hours>0) AND EXISTS(
     SELECT FROM profile_connections x WHERE x.connection=connections.id AND NOT EXISTS(
       SELECT FROM playlists p WHERE p.owner=x.profile AND p.connection=x.connection
     )
   ) AS missing_profile
 FROM connections WHERE mode<>'direct'
   AND kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','smb','debrid','alldebrid','premiumize','torbox')
   AND EXISTS(SELECT FROM profile_connections WHERE connection=connections.id);
