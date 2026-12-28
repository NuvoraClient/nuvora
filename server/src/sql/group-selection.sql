SELECT revision,NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=$1 AND kind=$3 AND code='') AS "all"
        FROM playlists WHERE id=$1 AND owner=$2
