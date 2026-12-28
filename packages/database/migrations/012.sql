ALTER TABLE media ADD COLUMN duration integer CHECK(duration BETWEEN 1 AND 31536000);
