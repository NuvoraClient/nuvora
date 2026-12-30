SELECT id FROM connections WHERE mode<>'direct' AND kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','smb','debrid','alldebrid','premiumize','torbox')
 AND NOT EXISTS(SELECT FROM catalog_jobs j WHERE j.connection=connections.id AND j.state IN ('queued','running','retry'))
 AND EXISTS(SELECT 1 FROM profile_connections WHERE connection=connections.id)
 AND (lease IS NULL OR lease<now()) AND ((hours>0 AND COALESCE(refresh_due,refreshed+hours*interval '1 hour','-infinity')<=now())
 OR (guide_hours>0 AND COALESCE(guide_due,guided+guide_hours*interval '1 hour','-infinity')<=now())
 OR (all_profiles AND (refreshed IS NOT NULL OR hours>0 OR guide_hours>0) AND EXISTS(
   SELECT 1 FROM profile_connections x WHERE x.connection=connections.id AND NOT EXISTS(
     SELECT 1 FROM playlists p WHERE p.owner=x.profile AND p.connection=x.connection
   )
 ))) ORDER BY id
