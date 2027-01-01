DROP VIEW connection_refresh_plan;
ALTER TABLE connections DROP COLUMN refresh_finished;
DELETE FROM migrations WHERE version=62;
