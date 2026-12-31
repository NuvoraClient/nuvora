   AND NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=p.id AND k.slot=e.slot OFFSET 0)
   AND (NOT EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code='')
       OR EXISTS(SELECT FROM lineup_selection s WHERE s.playlist=p.id AND s.kind=e.kind AND s.code=e.code))
