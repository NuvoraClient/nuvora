SELECT coalesce(g.preferences->>'theme',g.theme,v.preferences->>'theme',v.default_theme,'dark') AS base,
             coalesce(v.enforced->>'theme',l.data#>>'{}',p.locked_theme,g.enforced->>'theme') AS enforced
      FROM profiles p CROSS JOIN server_settings v LEFT JOIN appearance_groups g ON g.id=p.appearance_group
      LEFT JOIN sync_policy l ON l.owner=p.id AND l.name='theme' WHERE p.id=$1
