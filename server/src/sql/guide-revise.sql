UPDATE playlists p SET revision=revision+1,guide_digest=NULL
      WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND p.revision=$3 AND EXISTS(
      SELECT 1 FROM active_items i WHERE i.playlist=p.id AND i.media=$4 AND i.kind='live')
      RETURNING revision
