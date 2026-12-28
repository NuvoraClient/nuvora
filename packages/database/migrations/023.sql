ALTER TABLE playbacks ADD COLUMN media integer REFERENCES media ON DELETE SET NULL,
    ADD COLUMN reported boolean NOT NULL DEFAULT false;
CREATE INDEX playback_media ON playbacks(media);
ALTER TABLE media ADD COLUMN live_watched integer CHECK(live_watched>0);
CREATE UNIQUE INDEX live_history ON media(owner,live_watched) WHERE live_watched IS NOT NULL;
