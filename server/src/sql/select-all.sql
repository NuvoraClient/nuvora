INSERT INTO lineup_selection SELECT $1::int,$2::text,code FROM lineup WHERE playlist=$1 AND kind=$2
            UNION SELECT $1,$2,code FROM playlist_shows WHERE playlist=$1 AND $2='episode'
            UNION SELECT $1,$2,''
