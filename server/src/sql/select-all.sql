INSERT INTO lineup_selection SELECT $1::int,$2::text,code FROM library_groups WHERE playlist=$1 AND kind=$2 UNION SELECT $1,$2,''
