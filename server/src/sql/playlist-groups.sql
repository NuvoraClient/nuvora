WITH groups AS (SELECT * FROM library_groups WHERE playlist=$1 AND kind=$2)
      SELECT g.code,min(g.category) AS name,sum(g.entries)::int AS entries,
      ($5 OR EXISTS(SELECT 1 FROM lineup_selection s WHERE s.playlist=$1 AND s.kind=$2 AND s.code=g.code)) AS enabled
      FROM groups g LEFT JOIN group_order o ON o.playlist=$1 AND o.kind=$2 AND o.category=g.category
      LEFT JOIN preferred_groups pref ON pref.playlist=$1 AND pref.kind=$2 AND pref.category=g.category
      WHERE strpos(lower(g.category),lower($3))>0 GROUP BY g.code
      ORDER BY min(pref.position) NULLS LAST,min(coalesce(o.position,g.media)),g.code LIMIT 50 OFFSET $4
