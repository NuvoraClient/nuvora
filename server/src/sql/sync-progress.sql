UPDATE current_media SET seconds=$1,completed=$5,revision=revision+1,progress_updated=statement_timestamp()
 WHERE id=$2 AND owner=$3 AND revision=$4 AND visible AND EXISTS(
 SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist
 WHERE i.media=$2 AND p.owner=$3 AND p.enabled AND i.kind IN ('vod','episode')) RETURNING revision
