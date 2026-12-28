CREATE TABLE appearance_templates(
 id serial PRIMARY KEY,
 name text NOT NULL CHECK(length(name) BETWEEN 1 AND 48),
 mode text NOT NULL CHECK(mode IN ('preference','lock')),
 theme text CHECK(theme IN ('light','dark','oled')),
 revision integer NOT NULL DEFAULT 1 CHECK(revision > 0)
);
CREATE UNIQUE INDEX appearance_template_name ON appearance_templates(lower(name));
