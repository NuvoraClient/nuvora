# Nuvora security

Use private development environments until deployment hardening is complete. Never expose an uninitialized service publicly. Use only authorized media. Keep environment files, playlists, session material and database copies private. Direct playback discloses the selected stream URL to the playing device and the device address to the provider. Use short-lived provider URLs where possible.

Report vulnerabilities privately to the repository owner. Include affected versions and a minimal reproduction with synthetic data. Do not publish live credentials, sensitive logs or private media.

The default loopback setup assumes a trusted local machine. Set a random `NUVORA_SETUP_CODE` before first start on shared systems. Keep `NUVORA_MEDIA_KEY` or the generated media.key with protected backups, separate from database dumps. Losing it prevents playback of encrypted URLs. Use HTTPS at a trusted reverse proxy for remote access. The current rate limit is per server process and peer IP. No recovery or second factor is implemented yet.
