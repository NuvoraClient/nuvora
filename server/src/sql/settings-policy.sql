SELECT v.preferences || coalesce(g.preferences,'{}') AS defaults,
 coalesce(g.enforced,'{}') || coalesce((SELECT jsonb_object_agg(name,data) FROM sync_policy WHERE owner=p.id),'{}') || v.enforced AS locks
 FROM profiles p CROSS JOIN server_settings v LEFT JOIN appearance_groups g ON g.id=p.appearance_group WHERE p.id=$1
