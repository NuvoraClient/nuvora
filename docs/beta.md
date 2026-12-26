# Nuvora 0.2.0-beta.3

**Beta 3 brings a cinematic redesign to Android and the Dashboard.** Resume a title from Home with one press, browse without losing your place and choose a different source right in the player. In our SHIELD scrolling test, Home made **80% fewer artwork requests** and kept focus through all 900 D-pad moves.

If you use a connected library, [upgrade Nuvora Server before Android](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/beta.md#upgrade-from-beta-2).

## What changed in beta 3

### UI redesign for TV, phones, tablets and web

| Android TV Home | Dashboard setup |
| --- | --- |
| ![Westward with Resume, Sources and the focused Continue watching card](https://raw.githubusercontent.com/NuvoraClient/nuvora/v0.2.0-beta.3/docs/images/android-continue.png) | ![First connection setup with profile access and Android pairing steps](https://raw.githubusercontent.com/NuvoraClient/nuvora/v0.2.0-beta.3/docs/images/first-source.png) |

- **TV.** Artwork fills the space behind the navigation rail. Larger titles and a violet Play or Resume button draw attention to the selected title. The focused poster zooms inside its frame while neighbouring cards stay put. Set motion to zero to turn off the zoom.
- **Phones and tablets.** [Title controls](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-phone-title.png) stack on small screens, poster grids adapt to text size and buttons have a minimum 48 dp touch target. [Settings](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-tv-settings.png) shows categories and controls side by side on wide screens and a single list on phones.
- **Android setup.** The [connection screen](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-connect.png) groups Offline mode with its explanation. Playlist imports now show an activity indicator.
- **Web.** A new illustrated background, locally bundled Manrope headings and profile tiles carry the redesign through sign-in, pairing and account tools. Long dialogs keep their header controls in view as you scroll.

Your existing destinations, custom layouts and navigation defaults stay in place.

### UX improvements from browsing to playback

- **One press from Home.** Select **Continue watching** to resume at your saved position, even across providers. **Next up** starts the suggested episode.
- **Fewer trips through menus.** Hold **Settings** on Home to jump to profile controls. When browsing movies or series, changing genre keeps your chosen sort order.
- **Automatic source selection.** Play and Resume check your profile’s source order. A lower-ranked match waits up to three seconds from your button press. Playback can start sooner if all checks finish. If nothing is ready by the deadline, the first playable result can still start. Choose [Show sources](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-sources.png) to pick a version without changing your profile order. You can also open **Sources** on the title or hold Select on an episode.
- **Steadier navigation.** Home keeps the backdrop visible while another title loads. Moving between Resume and a matching card keeps the artwork and description in place. Backing out of Resume stops pending lookups without moving focus.
- **Simpler [series details](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-episode.png).** Play or Resume replaces the Episodes button. Press Down from a season to reach the episode cards and Up to return. Nuvora remembers the selected episode. Use **More actions** for source and watched-status controls.
- **Playback recovery.** Choose **Retry** or **Choose another source** after a failure without finding the title again. You can also switch sources from the player. **Play next** and autoplay still try to match your chosen release.

### Performance improvements

Home reuses poster cards and cancels artwork requests for titles you scroll past. The web account page downloads Dashboard code only when you need it. Server indexes speed up source and guide lookups, while large imports and backups use less peak memory in our tests.

| Synthetic workload | Before | After |
| --- | ---: | ---: |
| SHIELD artwork requests across three passes through Home | 979 | 193 |
| First web visit, scripts and styles transferred with a Brotli-capable browser | 481 KB | 77 KB |
| Local PostgreSQL 18 movie lookup with two provider tags | 100 ms | 2 ms |
| Local PostgreSQL 18 first guide page for one playlist | 196 ms | 8 ms |
| Peak memory converting 100,000 Stalker channels | 378 MiB | 160 MiB |
| Peak memory encoding 100,000 backup activity records | 334 MiB | 123 MiB |

These [device and browser tests](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/performance-audit.md#measurements) and [server benchmarks](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/performance.md#postgresql-source-picker-and-live-tv) measured individual changes during development. Network speed and provider response times vary. SHIELD cold launch and time to first video frame showed no consistent improvement.

### Live TV, Multiview and subtitles

- **Automatic** tries MPEG-TS first when available, regardless of buffer size. Saved channel choices still take priority. Live TV and both Multiview panes can fall back to the original channel link.
- The [guide](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/android-tv-guide.png) updates programme previews as time passes. On wide screens, the player shows the channel logo when enabled and available. Live controls show programme progress, and the seek bar makes played and buffered sections easier to distinguish.
- Android skips unnecessary guide reads for channels without listings and reuses subtitle cues between changes, including during playback of long subtitle files.

### Schedule refreshes and backups

Use the [schedule editor](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/images/refresh-editor.png) on Android and the Dashboard to choose weekdays, a local time or a minute each hour. Check the time zone and next run before saving. On the Dashboard, **Weekdays** and **Every day** let you select common schedules in one click. Existing intervals stay in place until you change them.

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
- Nuvora Server processes cloud files and Stalker channels as they arrive. Request IDs help trace failures in [Docker logs](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/deployment.md#debugging-requests-in-docker).

See the [full changelog](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/CHANGELOG.md) for more fixes, measurements and verification details. [Compare all changes since beta 2](https://github.com/NuvoraClient/nuvora/compare/v0.2.0-beta.2...v0.2.0-beta.3).

## Upgrade from beta 2

Download and verify the [beta 3 release files](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.3) as described below. **Update Nuvora Server before Android** for connected libraries. Offline users can skip to step 4.

1. Back up the database and configuration. Keep the previous image and store the media key separately. Verify the backup using the [upgrade and rollback guide](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/deployment.md#backups-and-upgrades).
2. In your existing deployment directory, replace `compose.yaml` with the beta 3 release copy. Keep the same Compose project, volumes and private `.env`. Run `docker compose config --quiet`, `docker compose pull server` and `docker compose up -d --no-build server`.
3. Startup applies migrations 47–50 for sync retries, search indexes and refresh schedules. [Large libraries](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/docs/deployment.md#upgrading-large-libraries) need extra time and disk space for indexing. Check `docker compose logs --tail=50 server` and `curl -fsS http://localhost:8787/health` using your configured port.
4. Install the signed APK over beta 2 with `adb install -r Nuvora-0.2.0-beta.3.apk`. Keep the existing app installed to preserve local data. If Android reports a signing mismatch, stop and check the package and certificate. Verify your profiles, resume positions and schedules after the upgrade.

## Install from a published release

Watch your own media and live TV on Android. Use Offline mode for a local library, or run Nuvora Server for family profiles, connected services, lists and playback progress. This English-language beta includes a universal APK and one Compose deployment for Linux amd64 and arm64. Bring your own authorized media. No channels, paid accounts or provider credentials are included.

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
