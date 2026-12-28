UPDATE media SET live_watched=(
          SELECT coalesce(max(live_watched),0)+1 FROM media WHERE owner=$1 AND live_watched IS NOT NULL
        ) WHERE owner=$1 AND id=$2 AND visible
