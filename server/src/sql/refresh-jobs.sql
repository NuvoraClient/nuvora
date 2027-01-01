SELECT id FROM connection_refresh_plan p
 WHERE NOT EXISTS(SELECT FROM catalog_jobs j WHERE j.connection=p.id AND j.state IN ('queued','running','retry'))
   AND (lease IS NULL OR lease<now())
   AND (library_at<=now() OR guide_at<=now() OR missing_profile)
 ORDER BY id
