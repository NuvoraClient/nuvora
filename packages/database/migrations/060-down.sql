DROP INDEX recovery_activity,recovery_labels;
DROP TABLE recovery_pending;
DELETE FROM migrations WHERE version=60;
