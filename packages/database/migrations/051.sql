ALTER TABLE sessions ADD COLUMN client jsonb, ADD COLUMN reported timestamptz, ADD COLUMN reminder uuid;
