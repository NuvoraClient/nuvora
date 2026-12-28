ALTER TABLE sessions ADD COLUMN name text CHECK(length(name) BETWEEN 1 AND 48);
