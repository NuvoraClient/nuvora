# Nuvora Server 0.2.0-beta.6

Host private watch parties, preview recurring refresh and backup schedules in the Dashboard, and find playable versions of movies and episodes in large family libraries. Android beta 4 can keep using the server. Watch parties require Android beta 5 or later for everyone in the room.

## What changes

- A host can invite up to seven guests and control play, pause, seeking and the next episode. Each viewer uses a separate profile, their own permitted sources and a playback slot. Share the invitation code privately. [Watch together](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.6/docs/watch-party.md).
- The Dashboard previews upcoming runs for weekly schedules and five-field cron rules. Server jobs can catch up after downtime. A guide refresh can continue while people sign in.
- Shared catalogs reduce duplicate media rows. The server indexes title matches and reports import and cleanup progress. Backups store personal activity separately and keep unmatched entries for recovery. The new version 3 backup format requires this server or later.

## Upgrade from server beta 4 or beta 5

1. Stop writes and verify a PostgreSQL dump on an isolated installation. Save the old deployment files, backup volume, private configuration and original media key. For an embedded beta 4 library, [transfer an offline copy to PostgreSQL](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.6/docs/rust-migration.md#rehearsing-pglite-transfer) first.
2. Verify the release files against `SHA256SUMS`. Keep the same Compose project, volumes and private environment. Check for an old `NUVORA_IMAGE` override when building from source.
3. Start a single server. PostgreSQL migrates from schema 51 to 65. Allow time and disk space for index builds and two copies of the library. An [automatic background refresh](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.6/docs/catalog-performance.md#automatic-library-upgrades) contacts assigned managed sources once, even with timers off. Some device-only matches may need to be selected again.
4. Check `/health` and `/api/status`, reload the Dashboard and verify an existing session, a restricted profile, playback, a favorite and a backup preview. Connect protocol 4 is unchanged.

## Rollback

Keep the beta 6 image selected. Stop the server, leave PostgreSQL running and take a new backup. Follow the [offline rollback procedure](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.6/docs/rust-migration.md#rollout-and-rollback) with the original media key. Allow room for a copy of each shared catalog per profile. Wait for confirmation of schema 51 before starting the previous image. Earlier servers cannot read version 3 backups. Preserve a database dump and review what is lost on downgrade.
