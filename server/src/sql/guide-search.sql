/* guide.search */ SELECT c.id,c.channel,g.title,(g.starts+c.delta)::float8 AS start,(g.ends+c.delta)::float8 AS stop
    FROM programmes g JOIN channels c ON c.playlist=g.playlist AND c.provider=g.channel
    WHERE ($7::bigint IS NULL OR g.starts >= $7-(SELECT max(delta) FROM channels))
      AND to_tsvector('simple',g.title) @@ to_tsquery('simple',$2) AND ($7::bigint IS NULL OR (g.starts+c.delta,c.id)>($7,$8::int))
    ORDER BY g.starts+c.delta,c.id LIMIT 51
