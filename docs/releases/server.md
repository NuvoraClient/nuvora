# Nuvora Server 0.2.0-beta.4

Nuvora Server, Dashboard and web ship in one image. Administrators can see which Android versions family members use, send update reminders and manage automatic source selection by profile.

## Upgrade from beta 3

1. Follow the [installation and backup instructions](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.4/docs/beta-4.md#upgrade-from-beta-3). Keep a verified PostgreSQL dump, the original media key, private environment and previous deployment files.
2. Verify the Server downloads against this release’s `SHA256SUMS`. The packaged `compose.yaml` pins `ghcr.io/nuvoraclient/nuvora-server:0.2.0-beta.4` for Linux amd64 and arm64. Preserve the existing Compose project, network settings and volumes.
3. Startup applies migration 51. Verify `/health` and `/api/status`, save open forms, reload the Dashboard and test sign-in and playback.

Android runs on a separate release schedule. Existing beta 3 clients can keep connecting. Install the signed APK from **android-v0.2.0-beta.4** manually over beta 3 to enable future update offers.

## Family controls

- **Users → Synchronization** shows device versions and update status. Open an account’s **Devices** to send a reminder, or use **Remind all** for eligible devices. Android checks signed releases against the server’s compatibility rules and asks for confirmation before installation. The server makes no release checks.
- **Profiles → Settings → Sources** sets automatic source preferences. Apply a template to multiple profiles or lock individual preferences. Device overrides respect those locks.
- **Sync version 5** shares hidden Continue watching entries within a profile. Hiding a title preserves its position and watched status. Older clients can continue to write progress.
