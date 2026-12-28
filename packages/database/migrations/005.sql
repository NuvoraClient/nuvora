ALTER TABLE accounts ALTER COLUMN preferred_theme DROP NOT NULL;
ALTER TABLE accounts ALTER COLUMN preferred_theme DROP DEFAULT;
CREATE TABLE server_settings(
 singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
 default_theme text NOT NULL CHECK(default_theme IN ('light','dark','oled'))
);
INSERT INTO server_settings(default_theme) VALUES('dark');
