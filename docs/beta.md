# Nuvora 0.2.0-beta.3

Watch your own media and live TV on Android. Use Offline mode for a local library, or run Nuvora Server for family profiles, connected services, lists and playback progress. This English-language beta includes a universal APK and one Compose deployment for Linux amd64 and arm64. Bring your own authorized media. No channels, paid accounts or provider credentials are included.

## What changed in beta 3

### Get to playback faster

- **Play** and **Resume** use your profile’s source order. Higher-ranked sources get up to three seconds from the start of the search. After that, Nuvora starts the best playable result available. Choose **Show sources** to pick a version yourself. **Play next** still looks for the same release.
- For **Live TV** and **Multiview**, Automatic now tries MPEG-TS first when available, regardless of buffer size. Your saved channel choices still take priority.
- On Android TV, phones and tablets, larger artwork and clearer focus indicators make it easier to browse. Home keeps the backdrop steady when you move from Resume to the same title in Continue watching or Next up. Back cancels pending lookups when you leave Resume.
- Search results use the full width again. Descriptions no longer take focus, and the Episodes heading sits above the season tabs.

### Manage your library

- On Android and the Dashboard, choose the days and local time for recurring refreshes and backups, or run them hourly. Existing intervals stay in place until you change them.
- The Dashboard guides you through adding a connection, granting profile access and pairing a device. Review addon features and catalogs separately. Import content, refresh schedules and stream limits have their own controls.
- To import a personal playlist, use **Settings → Live TV → Playlists** on Android. The web profile page no longer offers playlist upload.
- Nuvora Server adds indexes for browsing channels and finding sources, reduces memory use during imports and backups, and handles sync retries from updated Android devices. Older clients can still sync.

See the [full changelog](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.3/CHANGELOG.md).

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
