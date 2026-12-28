INSERT INTO group_order SELECT $1::integer,metadata->>'kind',metadata->>'group',
        min(coalesce((metadata->>'groupOrder')::bigint,10001+seq))
        FROM playlist_stage WHERE upload=$2 GROUP BY metadata->>'kind',metadata->>'group'
