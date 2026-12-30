-- Merge deferred GIN writes after a bulk import, with the same privileges
-- as the importing role. A restricted installation can omit trigram indexes.
DO $refresh$
DECLARE
  idx regclass;
BEGIN
  IF has_function_privilege('pg_catalog.gin_clean_pending_list(regclass)', 'EXECUTE') THEN
    FOR idx IN SELECT oid FROM pg_class WHERE oid=ANY(ARRAY[
        to_regclass('library_text'),to_regclass('playlist_text'),to_regclass('picker_titles'),
        to_regclass('picker_show_titles'),to_regclass('channel_titles'),to_regclass('playlist_channel_titles')
    ]) AND pg_has_role(relowner,'USAGE') LOOP
      PERFORM pg_catalog.gin_clean_pending_list(idx);
    END LOOP;
  END IF;
  ANALYZE media,playlist_items,playlist_shows;
END $refresh$;
