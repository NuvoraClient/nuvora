-- ANALYZE refreshes estimates, but bulk inserts can leave the text index
-- with a large pending list until autovacuum runs. Merge those entries now
-- when the current role owns the index. Delegated imports need no new grants.
DO $refresh$
BEGIN
  IF pg_has_role((SELECT relowner FROM pg_class WHERE oid = 'library_text'::regclass), 'USAGE')
     AND has_function_privilege('pg_catalog.gin_clean_pending_list(regclass)', 'EXECUTE') THEN
    PERFORM pg_catalog.gin_clean_pending_list('library_text');
  END IF;
  ANALYZE media;
END $refresh$;
