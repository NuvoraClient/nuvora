SELECT /* guide.channels */ row_to_json(t) FROM (
  (SELECT id,{title} AS channel FROM {source}
   WHERE {filter} AND lower(title) LIKE lower($2) ESCAPE '!'
   ORDER BY id LIMIT (SELECT 51))
  UNION ALL
  (SELECT id,{title} AS channel FROM {edited}
   WHERE {filter} AND (channel_name IS NOT NULL OR channel_number IS NOT NULL)
     AND lower({title}) LIKE lower($2) ESCAPE '!' AND lower(title) NOT LIKE lower($2) ESCAPE '!'
   ORDER BY id LIMIT (SELECT 51))
) t ORDER BY t.id LIMIT 51
