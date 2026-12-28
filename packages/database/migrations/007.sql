ALTER TABLE accounts ADD COLUMN device_limit integer
    CHECK(device_limit IS NULL OR (device_limit > 0 AND NOT admin));
