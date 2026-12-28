INSERT INTO guide_settings(playlist,media,channel,minutes) VALUES($1,$2,$3,$4)
      ON CONFLICT(playlist,media) DO UPDATE SET channel=excluded.channel,minutes=excluded.minutes
