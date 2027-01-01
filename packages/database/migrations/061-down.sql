ALTER TABLE catalog_jobs DROP COLUMN requested, DROP COLUMN started, DROP COLUMN finished,
 DROP COLUMN phase, DROP COLUMN processed, DROP COLUMN downloaded, DROP COLUMN expected;
DELETE FROM migrations WHERE version=61;
