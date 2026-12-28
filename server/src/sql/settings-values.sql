SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL AND name=ANY($2::text[]) AND name<>'theme'
       UNION ALL SELECT 'theme',to_jsonb(preferred_theme) FROM profiles WHERE id=$1 AND preferred_theme IS NOT NULL
