# Nuvora 0.2.0-beta.4

**Select a title to see details. Hold it to resume, change sources or hide it without losing your place.** Beta 4 also adds optional Android TV Home rows, automatic source preferences and in-app updates.

[Skip to downloads](#downloads) · [Upgrade from beta 3](#upgrade-from-beta-3) · [First installation](#first-installation)

## What changed since beta 3

| Beta 3 · Resume in the header | Beta 4 · Hold the card for playback controls |
| --- | --- |
| ![Beta 3 preview with Resume, Sources and a heart button](https://raw.githubusercontent.com/NuvoraClient/nuvora/v0.2.0-beta.3/docs/images/android-continue.png) | ![The same episode with a larger backdrop and progress on the card](images/android-continue.png) |

| When you… | In beta 3 | In beta 4 |
| --- | --- | --- |
| Select Continue watching or Next up | Playback starts immediately. | Details open with the right episode selected. Select it to play or [hold for actions](images/android-episode-actions.png). |
| Browse on TV | The preview includes playback buttons. | Artwork and text fade together. The [sidebar](images/android-sidebar.png) expands in place and [Filters](images/android-grid-tv.png) keeps controls above the artwork. |
| Pick a stream | Provider order decides which source goes first. | Keep Provider first, prefer the closest match across providers or ask every time. [Adjust this profile or device](images/android-source-settings.png). |
| Open Android TV Home | Open Nuvora to browse saved rows. | [Add four optional rows](images/android-tv-channels.png) on supported launchers. Shared artwork and titles are visible to everyone using the TV. |
| Help a family member update | Each device needs a manual APK download. | After the initial upgrade, compatible updates appear in the app. Admins can check status and send reminders. Android asks for confirmation. |
| Deploy a server update | One release tag covers both downloads. | Update Server, Dashboard and web together. Android can ship independently. |

| Device status and reminders | Source selection by profile |
| --- | --- |
| ![Living room TV showing a simulated future update](images/dashboard-update.png) | ![The Best match preference for the Kids profile](images/dashboard-source-policy.png) |

*The Dashboard screenshots use a test household and a simulated beta 5 offer.*

See the illustrated [Android changes](releases/android.md), [Dashboard changes](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) and [SHIELD measurements](performance.md#vertical-browsing-and-artwork-reuse).

## Downloads

**Android and Server have separate downloads.** Find each tag in [GitHub Releases](https://github.com/NuvoraClient/nuvora/releases). If a tag is missing, that component has yet to be published. For the previous combined package, see [beta 3](beta.md).

| What you use | Release tag | Files to download |
| --- | --- | --- |
| [Android](releases/android.md) on TV, phone or tablet | `android-v0.2.0-beta.4` | `Nuvora-0.2.0-beta.4.apk`, `certificate.txt`, `SHA256SUMS` |
| [Server](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) with Dashboard and web | `server-v0.2.0-beta.4` | `compose.yaml`, `env.example`, `SHA256SUMS` |

Keep the downloads in separate folders. Each release has its own `SHA256SUMS`. On Linux, run `sha256sum --check --ignore-missing SHA256SUMS` in each folder. Check that **every** file you downloaded appears with `OK`. Use `apksigner verify --print-certs Nuvora-0.2.0-beta.4.apk` to compare the SHA-256 signing fingerprint with your trusted beta 3 APK or a fingerprint obtained separately from the maintainer. Stop on a mismatch.

## Upgrade from beta 3

If you use **Offline mode**, skip to [Android](#android). For a family library, upgrade the server first. Existing beta 3 clients can keep connecting while you update devices one at a time.

### Server

1. Follow [Backups and upgrades](deployment.md#backups-and-upgrades) to stop writes and save a verified PostgreSQL dump. Keep the previous Compose file, image, private `.env` and media key. Store the key separately from the dump.
2. Compare the new `compose.yaml` with the deployed file. Apply the replacement in the existing project, retaining your project name, volumes, network settings and private `.env`. The packaged Compose file pins `ghcr.io/nuvoraclient/nuvora-server:0.2.0-beta.4`. Leave `env.example` out of an existing deployment.
3. Run these commands in the deployment directory.

   ```sh
   docker compose config --quiet
   docker compose pull server
   docker compose up -d --no-deps server
   docker compose ps
   ```

4. Allow startup to apply migration 51. Check `/health` and confirm `/api/status` reports Server `0.2.0-beta.4` and Android protocol 4. Reload the Dashboard, then verify sign-in, profiles and playback. For rollback, [restore the matching pre-upgrade dump](deployment.md#backups-and-upgrades) with the previous image and original media key.

### Android

Install the signed APK over your existing app and accept Android’s confirmation. For a connected ADB device, run `adb install -r Nuvora-0.2.0-beta.4.apk`. Keep the old installation in place if Android reports a signing error. The debug app has a separate identity and separate data.

Verify your profiles, preferences and resume positions. Open **Settings → System → Updates**. Beta 3 needs this manual upgrade once. Build 5 can offer future compatible APKs. Android asks before installing each one. A family administrator can [review versions and send reminders](family.md#client-updates). Server upgrades remain manual.

## First installation

- **One Android device** — Install the verified APK, choose **Offline mode** and add your own sources in Settings. Online providers need network access.
- **Family library** — In a new private folder with the verified Server files, copy `env.example` to `.env` and restrict access with `chmod 600 .env`. Run `openssl rand -hex 32` separately for each empty value. Save the media key securely. For a TV on your home network, configure [private LAN access](deployment.md#private-lan-access-for-android).
- Run `docker compose config --quiet`, `docker compose pull` and `docker compose up -d --no-build`. Once healthy, open [the Dashboard](http://localhost:8787) on the host, use your setup code and [assign the first connection](family.md#first-connection). Enter the server address on Android and sign in or pair from Devices.

SHIELD is the reference TV. Physical phone and tablet support is experimental. Android TV channel titles and artwork are visible to everyone using the launcher. Enable only the rows you want to share. See [provider privacy](../SECURITY.md#nuvora-addons) before enabling addons.
