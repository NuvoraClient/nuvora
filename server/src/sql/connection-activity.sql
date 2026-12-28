INSERT INTO direct_activity(owner,service,ref,revision,favorite,visited,seconds,completed)
      SELECT $1,c.identity,$2,CASE WHEN $3::int IS NULL THEN 0 ELSE 1 END,coalesce($4,false),CASE WHEN $5 THEN now() END,$6,$7
      FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.profile=$1 AND c.id=$8 AND x.enabled AND c.revision=$9 AND c.mode='direct' AND c.expose
      AND (coalesce($3,0)=0 OR EXISTS(SELECT 1 FROM direct_activity WHERE owner=$1 AND service=c.identity AND ref=$2))
      ON CONFLICT(owner,service,ref) DO UPDATE SET
      favorite=coalesce($4,direct_activity.favorite),visited=coalesce(excluded.visited,direct_activity.visited),
      seconds=CASE WHEN $3 IS NULL THEN direct_activity.seconds ELSE $6 END,
      completed=CASE WHEN $3 IS NULL THEN direct_activity.completed ELSE $7 END,
      revision=direct_activity.revision+CASE WHEN $3 IS NULL THEN 0 ELSE 1 END
      WHERE $3 IS NULL OR direct_activity.revision=$3 RETURNING revision
