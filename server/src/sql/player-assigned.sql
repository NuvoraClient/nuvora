SELECT c.capacity FROM connections c JOIN profile_connections x ON x.connection=c.id
               WHERE c.id=$1 AND x.profile=$2 AND x.enabled AND (c.mode='full' OR c.expose) FOR UPDATE OF c,x
