SELECT c.label AS name,c.kind,c.identity FROM connections c JOIN profile_connections x ON x.connection=c.id
        WHERE x.profile=$1 AND x.enabled AND c.mode='direct' AND c.expose AND c.kind IN ('addon','plex','jellyfin','emby') ORDER BY c.id
