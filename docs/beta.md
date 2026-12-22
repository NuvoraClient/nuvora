# Nuvora 0.2.0-beta.1

Watch your own media and live TV on Android. Use Offline mode for a local library, or run Nuvora Server for family profiles, connected services, lists and playback progress. This English-language beta includes a universal APK and one Compose deployment for Linux amd64 and arm64. Bring your own authorized media. No channels, paid accounts or provider credentials are included.

## Install from a published release

1. Download the assets from the [GitHub release](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.1). On Linux, run `sha256sum -c SHA256SUMS --ignore-missing` in the download directory and check that each downloaded file is listed as OK. Compare the APK signer with a trusted copy of the maintainer's fingerprint using `apksigner verify --print-certs Nuvora-0.2.0-beta.1.apk`. Stop on any mismatch.
2. Install `Nuvora-0.2.0-beta.1.apk` on Android 7.0 or later. With an authorized TV connected by ADB, use `adb install -r Nuvora-0.2.0-beta.1.apk`. The package `io.github.nuvoraclient.nuvora` has its own data alongside the development app. Sign in again or restore an Offline backup. Keep the development app until the transfer is verified.
3. For a new server, put `compose.yaml` and `env.example` together in a private directory. Use `umask 077` and copy `env.example` to `.env` once. Generate three different values with `openssl rand -hex 32` and fill the blank settings. Protect the media key separately from the database backup.
4. Run `docker compose config --quiet`, `docker compose pull` and `docker compose up -d --no-build`. Check `curl -fsS http://localhost:8787/health`. Create the first administrator at http://localhost:8787 using `NUVORA_SETUP_CODE` from `.env`. The Dashboard opens on **Connections**. Select **Add connection**, choose a provider and assign it to your new profile.
5. For a TV, set `NUVORA_HOST` to the server's LAN IPv4 address and run `docker compose up -d --no-build` again. Allow only trusted clients through the firewall. Enter the server address and port 8787 on Android. HTTP exposes passwords and media to network observers. Remote access and TLS are managed outside Nuvora.

On Android choose **Use a password** or enter the one-time code from **Devices → Pair a device** in the browser. Add family logins in **Users** and grant each access to a profile. Members can opt into 30 days on a trusted Android device. Browser and administrator sessions last up to 12 hours. Revoke a lost device in **Devices**.

## Limitations and recovery

SHIELD is the reference TV. Physical phones and tablets are experimental. Video and audio capabilities depend on hardware and connected equipment. Use the browser for the Dashboard, profile tools and pairing. Playback requires Android. DRM, parental controls, two-factor authentication and automatic updates are outside this beta.

Before any upgrade, save the previous image, configuration and a verified PostgreSQL dump. Preserve the existing media key and volumes. Follow the [deployment and rollback guide](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.1/docs/deployment.md). For help, include versions, a synthetic reproduction and the optional summary from **Settings → System → About Nuvora → Export**. Keep private links, pairing codes, logs and credentials out of public issues. See [security reporting](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.1/SECURITY.md).
