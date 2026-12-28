ALTER TABLE connections ADD COLUMN refresh_schedule jsonb, ADD COLUMN guide_schedule jsonb,
    ADD COLUMN refresh_due timestamptz, ADD COLUMN guide_due timestamptz;
