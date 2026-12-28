ALTER TABLE accounts ADD COLUMN can_record boolean NOT NULL DEFAULT false;
    ALTER TABLE playlist_items ADD COLUMN recordable boolean NOT NULL DEFAULT false;
    ALTER TABLE playbacks ADD COLUMN capture boolean NOT NULL DEFAULT false;
