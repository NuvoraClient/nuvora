# Nuvora 0.2.0-beta.2

Watch your own media and live TV on Android. Use Offline mode for a local library, or run Nuvora Server for family profiles, connected services, lists and playback progress. This English-language beta includes a universal APK and one Compose deployment for Linux amd64 and arm64. Bring your own authorized media. No channels, paid accounts or provider credentials are included.

## What changed in beta 2

- **Playback** keeps buffered video when you pause. Configure recap, intro, credits and preview skips separately. On TV, press Select once to use the visible Skip or Play next prompt. The autoplay countdown starts when the episode ends. Play next and autoplay check for your chosen release before showing the picker. Select **Show sources** to choose manually. The picker opens automatically if there is no unique playable match.
- **Continue watching** shares progress across matched sources. **Next up** finds the next unwatched episode. Hold Select on a movie, episode or season to change its watched status.
- **Sources and addons** let you choose a metadata provider, reorder sources and import supported Stremio catalogs, channels and schedules. The picker loads results in batches. The player groups subtitles by language and can select a matching addon track automatically.
- **Android TV** adds illustrated profiles, smoother navigation and more consistent keyboard controls. Search covers movies and series. Look for channels and programmes in Live TV.
- **Dashboard** lets administrators manage all 84 portable Android preferences, including source order and playback segments. Controls for assigned addons let administrators choose which features and catalogs profiles can use.

## Upgrade from beta 1

Download and verify the [beta 2 release files](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.2) as described below. Offline users can skip the server steps.

1. For a connected library, back up the existing server configuration and database first. Keep the previous image and verify the backup using the [upgrade and rollback guide](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/deployment.md#backups-and-upgrades).
2. In your existing deployment directory, replace `compose.yaml` with the beta 2 release copy. Keep the same Compose project, volumes, private `.env` and media key. Run `docker compose config --quiet`, `docker compose pull server` and `docker compose up -d --no-build server`. Startup applies migrations 44–46 for series identifiers, paused playback and addon preferences. Check `curl -fsS http://localhost:8787/health` using your configured port.
3. Install the signed APK over beta 1 with `adb install -r Nuvora-0.2.0-beta.2.apk`. Keep the existing app installed to preserve local data. If Android reports a signing mismatch, stop and check the package and certificate before retrying.

## Install from a published release

1. Download the assets from the [GitHub release](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.2). On Linux, run `sha256sum -c SHA256SUMS --ignore-missing` in the download directory and check that each downloaded file is listed as OK. Compare the APK signer with a trusted copy of the maintainer's fingerprint using `apksigner verify --print-certs Nuvora-0.2.0-beta.2.apk`. Stop on any mismatch.
2. Install `Nuvora-0.2.0-beta.2.apk` on Android 7.0 or later. With an authorized TV connected by ADB, use `adb install -r Nuvora-0.2.0-beta.2.apk`. If you are switching from a development build, the release package `io.github.nuvoraclient.nuvora` has separate data. Sign in again or restore an Offline backup. Keep the development app until the transfer is verified.
3. For a new server, put `compose.yaml` and `env.example` together in a private directory. Use `umask 077` and copy `env.example` to `.env` once. Generate three different values with `openssl rand -hex 32` and fill the blank settings. Protect the media key separately from the database backup.
4. Run `docker compose config --quiet`, `docker compose pull` and `docker compose up -d --no-build`. Check `curl -fsS http://localhost:8787/health`. Create the first administrator at http://localhost:8787 using `NUVORA_SETUP_CODE` from `.env`. The Dashboard opens on **Connections**. Select **Add connection**, choose a provider and assign it to your new profile.
5. For a TV, set `NUVORA_HOST` to the server's LAN IPv4 address and run `docker compose up -d --no-build` again. Allow only trusted clients through the firewall. Enter the server address and port 8787 on Android. HTTP exposes passwords and media to network observers. Remote access and TLS are managed outside Nuvora.

On Android choose **Use a password** or enter the one-time code from **Devices → Pair a device** in the browser. Add family logins in **Users** and grant each access to a profile. Members can opt into 30 days on a trusted Android device. Browser and administrator sessions last up to 12 hours. Revoke a lost device in **Devices**.

## Limitations and recovery

SHIELD is the reference TV. Physical phones and tablets are experimental. Video and audio capabilities depend on hardware and connected equipment. Use the browser for the Dashboard, profile tools and pairing. Playback requires Android. DRM, parental controls, two-factor authentication and automatic updates are outside this beta.

For help, include versions, a synthetic reproduction and the optional summary from **Settings → System → About Nuvora → Export**. Keep private links, pairing codes, logs and credentials out of public issues. See [security reporting](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/SECURITY.md).
