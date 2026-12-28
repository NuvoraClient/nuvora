WITH RECURSIVE /* guide.groups */ channels(id,name,first_id) AS ({channels}), visible AS (
       SELECT g.name,coalesce(p.display_position,0) AS priority,g.id,
          coalesce(pref.position::bigint-10000000000,o.position,g.first_id) AS position,g.first_id
       FROM channels g JOIN playlists p ON p.id=g.id
       LEFT JOIN preferred_groups pref ON pref.playlist=g.id AND pref.kind='live' AND pref.category=g.name
       LEFT JOIN group_order o ON o.playlist=g.id AND o.kind='live' AND o.category=g.name
     ), firsts AS (
       SELECT DISTINCT ON(name) * FROM visible ORDER BY name,priority,id DESC,position,first_id
     ), ordered AS (
       SELECT name,row_number() OVER(ORDER BY priority,id DESC,position,first_id) AS ordinal FROM firsts
     )
     SELECT name FROM ordered WHERE ($3::text IS NULL OR ordinal>(SELECT ordinal FROM ordered WHERE name=$3))
       AND strpos(lower(name),lower($4))>0
     ORDER BY ordinal LIMIT 51
