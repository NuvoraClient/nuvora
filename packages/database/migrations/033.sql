ALTER TABLE server_settings ADD COLUMN preferences jsonb NOT NULL DEFAULT '{}';
ALTER TABLE appearance_groups ADD COLUMN preferences jsonb NOT NULL DEFAULT '{}';
CREATE TABLE settings_templates(id serial PRIMARY KEY,name text NOT NULL,revision integer NOT NULL DEFAULT 1,settings jsonb NOT NULL);
CREATE UNIQUE INDEX settings_template_name ON settings_templates(lower(name));
