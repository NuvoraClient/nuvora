# Nuvora 0.2.0-beta.3

Watch your own media and live TV on Android. Use Offline mode for a local library, or run Nuvora Server for family profiles, connected services, lists and playback progress. This English-language beta includes a universal APK and one Compose deployment for Linux amd64 and arm64. Bring your own authorized media. No channels, paid accounts or provider credentials are included.

## What changed in beta 3

### Start watching with one press

**Play** and **Resume** now check your profile’s preferred sources automatically. Select a **Continue watching** card to resume straight from Home, even if another provider supplies the stream. **Next up** starts the suggested episode.

- A lower-ranked result waits up to **three seconds from your button press** for higher-ranked sources. If all checks finish earlier, Nuvora can start sooner. If nothing is ready by then, the first playable result can still start.
- Choose [Show sources](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-sources.png) during the search to take over. Results can keep arriving without starting playback. You can also open **Sources** directly on the title or hold Select on an episode. Your profile order stays the same.
- If playback fails, use **Retry** or **Choose another source** without searching for the title again. **Play next** and autoplay still try to match your chosen release on the same provider.

### Browse on Android TV, phones and tablets

- [Home](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-continue.png) gives artwork more room and uses violet focus indicators and clearer progress bars. Your navigation destinations, defaults and custom layouts stay in place.
- The backdrop stays visible while another title loads. Moving between Resume, Continue watching and Next up for the same title keeps the artwork and description steady. The play action follows the episode you select.
- Home keeps your place when you back out of Resume quickly or scroll rapidly across rows. Android cancels outdated artwork requests as you move.
- [Series details](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-episode.png) now offer **Play** or **Resume** in place of the **Episodes** button. Press Down from a season tab to reach its episodes and Up to return. The page remembers your episode when you come back from playback.
- Use **More actions** to compare sources, change an episode’s watched status or mark a whole season watched or unwatched.
- Hold **Settings** on Home to open profile controls. [Settings](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-tv-settings.png) shows categories beside their controls on wide screens and a single list on phones. [Title controls](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-phone-title.png) and poster grids adapt to narrower screens and larger text. Changing genre keeps your chosen sort order.
- The Android connection screen groups Offline mode with its explanation. A progress indicator shows when a playlist import is running.

### Live TV, Multiview and subtitles

- **Automatic** tries MPEG-TS first when available, regardless of buffer size. Saved channel choices still take priority. Live TV and both Multiview panes can fall back to the original channel link.
- The [guide](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-tv-guide.png) updates programme previews as time passes. On wide screens, the player shows the channel logo when enabled and available. Live controls show programme progress, and the seek bar makes played and buffered sections easier to distinguish.
- Android skips unnecessary guide reads for channels without listings and reuses subtitle cues between changes, including during playback of long subtitle files.

### Schedule refreshes and backups

Use the [schedule editor](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/refresh-editor.png) on Android and the Dashboard to choose weekdays, a local time or a minute each hour. Check the time zone and next run before saving. Existing intervals stay in place until you change them.

- Give a channel list and its programme guide separate schedules. For example, update channels on Mondays at 04:00 and the guide every morning at 05:30.
- Connected profiles sync playlist and guide schedules across devices. The Android **Playlists** screen shows the schedule you saved.
- Schedule library refreshes, downloads and automatic backups. Direct sources refresh when you next open them on each device after the scheduled time. Power management can delay Android background jobs.

### Dashboard and account tools

- [First-time setup](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/first-source-mobile.png) walks you through adding a connection, choosing profiles and pairing Android. The [profile chooser](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/web-profile.png) shows avatars and locks, and you can cancel a PIN prompt.
- [Review addon features](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/addon-features.png) separates Stremio features from individual catalogs. Check which streams, metadata, Search results and Home rows to share. For M3U and Xtream, **Import content** lets you choose channels, movies, series and radio. **Refresh schedule** and **Stream limit** have separate controls.
- Settings templates show how many preferences you selected and flag unsaved changes. Dashboard navigation moves keyboard focus to the section you open.
- Browser profiles no longer offer playlist upload. Use **Settings → Live TV → Playlists** on Android to import a personal playlist.

### Large libraries and server reliability

- The Dashboard uploads a restore file once for preview and restore. Nuvora Server verifies encrypted archives before processing large restores in batches. Android and server backups write library entries incrementally.
- Updated Android devices can retry sync after a lost response or restart without applying the same batch twice. Older clients can still sync.
- The web account page loads Dashboard code only when needed. Repeat visits can reuse cached scripts and styles.
- Nuvora Server indexes source lookups and guide pages, processes cloud files and Stalker channels as they arrive, and adds request IDs to help trace failures in [Docker logs](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/deployment.md#debugging-requests-in-docker).
- In a [synthetic SHIELD test](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/performance-audit.md#measurements), three passes through Home made 193 artwork requests, down from 979. In a [local PostgreSQL 18 test](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/performance.md#postgresql-source-picker-and-live-tv), the first guide page for one playlist took 8 ms, down from 196 ms. These measurements exclude provider streaming time.

See the [full changelog](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/CHANGELOG.md) for more fixes, measurements and verification details. [Compare all changes since beta 2](https://github.com/NuvoraClient/nuvora/compare/v0.2.0-beta.2...v0.2.0-beta.3).

## Upgrade from beta 2

Download and verify the [beta 3 release files](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.3) as described below. **Update Nuvora Server before Android** for connected libraries. Offline users can skip to step 4.

1. Back up the database and configuration. Keep the previous image and store the media key separately. Verify the backup using the [upgrade and rollback guide](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/deployment.md#backups-and-upgrades).
2. In your existing deployment directory, replace `compose.yaml` with the beta 3 release copy. Keep the same Compose project, volumes and private `.env`. Run `docker compose config --quiet`, `docker compose pull server` and `docker compose up -d --no-build server`.
3. Startup applies migrations 47–50 for sync retries, search indexes and refresh schedules. [Large libraries](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/deployment.md#upgrading-large-libraries) need extra time and disk space for indexing. Check `docker compose logs --tail=50 server` and `curl -fsS http://localhost:8787/health` using your configured port.
4. Install the signed APK over beta 2 with `adb install -r Nuvora-0.2.0-beta.3.apk`. Keep the existing app installed to preserve local data. If Android reports a signing mismatch, stop and check the package and certificate. Verify your profiles, resume positions and schedules after the upgrade.

## Install from a published release

1. Download the assets from the [GitHub release](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.3). On Linux, run `sha256sum -c SHA256SUMS --ignore-missing` in the download directory and check that each downloaded file is listed as OK. Compare the APK signer with a trusted copy of the maintainer's fingerprint using `apksigner verify --print-certs Nuvora-0.2.0-beta.3.apk`. Stop on any mismatch.
2. Install `Nuvora-0.2.0-beta.3.apk` on Android 7.0 or later. With an authorized TV connected by ADB, use `adb install -r Nuvora-0.2.0-beta.3.apk`. If you are switching from a development build, the release package `io.github.nuvoraclient.nuvora` has separate data. Sign in again or restore an Offline backup. Keep the development app until the transfer is verified.
3. For a new server, put `compose.yaml` and `env.example` together in a private directory. Use `umask 077` and copy `env.example` to `.env` once. Generate three different values with `openssl rand -hex 32` and fill the blank settings. Protect the media key separately from the database backup.
4. Run `docker compose config --quiet`, `docker compose pull` and `docker compose up -d --no-build`. Check `curl -fsS http://localhost:8787/health`. Create the first administrator at http://localhost:8787 using `NUVORA_SETUP_CODE` from `.env`. The Dashboard opens on **Connections**. Select **Add connection**, choose a provider and assign it to your new profile.
5. For a TV, set `NUVORA_HOST` to the server's LAN IPv4 address and run `docker compose up -d --no-build` again. Allow only trusted clients through the firewall. Enter the server address and port 8787 on Android. HTTP exposes passwords and media to network observers. Remote access and TLS are managed outside Nuvora.

On Android choose **Use a password** or enter the one-time code from **Devices → Pair a device** in the browser. Add family logins in **Users** and grant each access to a profile. Members can opt into 30 days on a trusted Android device. Browser and administrator sessions last up to 12 hours. Revoke a lost device in **Devices**.

## Limitations and recovery

**Addon compatibility varies by link.** Some providers restrict delivery origins or return unsupported media formats. Try another result or refresh the picker if a link fails.

**Review what you share.** Enabled searchable addon catalogs receive your search text. Subtitle addons can receive video identifiers and file details when playback starts, even if subtitles are off. Disable subtitle imports for that addon to stop those requests. Turn off all four playback segments to stop TheIntroDB lookups. See [addon privacy](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/SECURITY.md#nuvora-addons) and [playback markers](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/providers.md#playback-markers).

SHIELD is the reference TV. Physical phones and tablets are experimental. Video and audio capabilities depend on hardware and connected equipment. Use the browser for the Dashboard, profile tools and pairing. Playback requires Android. DRM, parental controls, two-factor authentication and automatic updates are outside this beta.

For help, include versions, a synthetic reproduction and the optional summary from **Settings → System → About Nuvora → Export**. Keep private links, pairing codes, logs and credentials out of public issues. See [security reporting](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/SECURITY.md).
