UPDATE playlists p SET display_position=desired.rank::integer
       FROM unnest($2::integer[]) WITH ORDINALITY AS desired(id,rank)
       WHERE p.owner=$1 AND p.id=desired.id AND p.display_position IS DISTINCT FROM desired.rank
