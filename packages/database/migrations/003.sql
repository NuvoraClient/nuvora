ALTER TABLE accounts ADD COLUMN preferred_theme text NOT NULL DEFAULT 'dark' CHECK(preferred_theme IN ('light','dark','oled'));
ALTER TABLE accounts ADD COLUMN locked_theme text CHECK(locked_theme IN ('light','dark','oled'));
