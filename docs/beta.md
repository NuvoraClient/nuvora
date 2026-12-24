# Nuvora 0.2.0-beta.2

Watch your own media and live TV on Android. Use Offline mode for a local library, or run Nuvora Server for family profiles, connected services, lists and playback progress. This English-language beta includes a universal APK and one Compose deployment for Linux amd64 and arm64. Bring your own authorized media. No channels, paid accounts or provider credentials are included.

## What changed in beta 2

### Pick up where you left off

- **Continue watching** shows one card per matched movie or series. Start an episode from a playlist and resume it from a media server at the same position. Each episode keeps its own progress.
- **Next up** finds the next unwatched episode, even across seasons. It skips specials and waits for known release dates. Episodes you’ve already started stay in Continue watching.
- **Watched status** updates automatically at final credits or the end. Without credit markers, playback also counts as finished once playback reaches 95% and there are at most two minutes left in an episode or five minutes in a movie. After a seek, playback must advance before it counts. Completed titles lose their progress bars.
- Hold **Select** on a movie poster, episode or season tab to mark it watched or unwatched. On a touchscreen, press and hold. Changing the status clears the saved position.

### Skip a recap or go straight to the next episode

- The player uses named chapters and TheIntroDB markers for recaps, intros, credits and previews. In **Settings → Playback → Playback defaults → Playback segments**, choose **Show button**, **Automatic** or **Disabled** for each. The default is to show a button.
- On TV, press **Select** once to activate the visible prompt. Only one action appears at a time. If a scene follows the credits, **Skip credits** takes you to that scene. **Play next** appears during final credits or near the end. The autoplay countdown waits until the episode ends.
- **Play next** and autoplay look for the release you picked on the same provider. A single playable match starts automatically. If the check fails or there’s no unique match, the picker opens. Choose **Show sources** while the check runs to take over.
- **Pausing** keeps the player and its buffer open for movies, episodes and Live TV. With the updated server, an idle player frees capacity once transfers stop. A long pause can still outlast a live stream’s available window.

### Find the right source and subtitles

- Use **Reorder sources** in the [source picker](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/images/android-sources.png) to put your preferred providers first. Each provider keeps its own stream ranking. You can start playing while other providers are still responding.
- More results fit on screen, long descriptions wrap and available audio and video details stay visible across tab changes. Android rechecks managed Xtream episodes after a playlist refresh. Subtitle-only addons stay out of video results.
- **Audio**, **Subtitles** and **Video** scroll independently on wide screens. Subtitles are grouped by language. If you prefer English and only an addon offers it, the player can select that track automatically.

### Bring addons into Home, Search and Live TV

- Personal and Dashboard-assigned Stremio addons can supply catalogs, metadata, movie and series streams, subtitles and live channels. Use **Choose what to import** to enable the features and catalogs you want. Browse enabled rows on Home or switch catalogs in Movies and Series.
- In **Dashboard → Connections**, administrators can limit assigned addons to specific features and catalogs. Each profile can hide any of the allowed imports.
- In **Settings → Metadata → Title metadata provider**, choose Automatic, Cinemeta, a metadata addon or an assigned service. Automatic combines providers. Cinemeta can fill in missing episode lists for IMDb titles.
- **Search** covers movies and series. Search for channels and programmes in **Live TV**, where you can also find channels without guide data. Open the group picker and choose **Addon playlists** for channel catalogs, optional M3U links and compatible schedules.

### Navigate Android TV and manage family profiles

- **Who’s watching?** shows illustrated avatars, lock badges and a clearer focus ring. Movies, Series and Search fit six posters per row. Home scrolls to each row’s heading and restores the poster for Continue watching.
- Move left or right to switch seasons and source tabs. Moving vertically keeps your selection. Press Down from a source tab to reach the first result. Background updates keep the picker open and preserve focus as results arrive.
- Search and PIN prompts open the keyboard automatically. **Next** moves between form fields. Icon buttons show their labels on focus or hover.
- In **Dashboard → Profiles → Settings**, administrators can manage all 84 portable Android preferences. Use defaults, profile overrides, locks and reusable templates. Connected devices share source order, metadata provider and playback segment choices.

See the [full changelog](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/CHANGELOG.md) for additional fixes.

## Upgrade from beta 1

Download and verify the [beta 2 release files](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.2) as described below. **Update Nuvora Server before Android** for connected libraries. Offline users can skip the server steps.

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

**Addon compatibility varies by link.** On SHIELD, Play next worked with Torrentio and autoplay worked with Xtream. Some PenguPlay links failed at startup because of unsupported delivery origins, HTTP 403 responses or an unrecognized media format. Try another result or refresh the picker if a link fails.

**Review what you share.** Enabled searchable addon catalogs receive your search text. Subtitle addons can receive video identifiers and file details when playback starts, even if subtitles are off. Disable subtitle imports for that addon to stop those requests. Turn off all four playback segments to stop TheIntroDB lookups. See [addon privacy](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/SECURITY.md#nuvora-addons) and [playback markers](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/providers.md#playback-markers).

SHIELD is the reference TV. Physical phones and tablets are experimental. Video and audio capabilities depend on hardware and connected equipment. Use the browser for the Dashboard, profile tools and pairing. Playback requires Android. DRM, parental controls, two-factor authentication and automatic updates are outside this beta.

For help, include versions, a synthetic reproduction and the optional summary from **Settings → System → About Nuvora → Export**. Keep private links, pairing codes, logs and credentials out of public issues. See [security reporting](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/SECURITY.md).
