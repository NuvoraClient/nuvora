WITH inserted AS (
        INSERT INTO programmes(playlist,channel,starts,ends,title,description,artwork)
        SELECT $1,s.channel,s.starts,s.ends,s.title,s.description,s.artwork FROM guide_stage s
        WHERE s.upload=$2 AND ($3::boolean OR EXISTS(SELECT 1 FROM playlist_items i
          WHERE i.playlist=$1 AND i.kind='live' AND i.provider=s.channel)
          OR EXISTS(SELECT 1 FROM guide_settings x WHERE x.playlist=$1 AND x.channel=s.channel))
        RETURNING 1)
        SELECT count(*)::int AS processed FROM inserted
