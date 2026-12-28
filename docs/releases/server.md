# Nuvora Server 0.2.0-beta.4

**See which family devices need an update, send a reminder and choose how each profile picks a stream.** Server, Dashboard and web still deploy together. Android now has its own signed release, so a compatible Android fix can reach the family without a server upgrade.

## What changed in the Dashboard

| Beta 3 | Beta 4 |
| --- | --- |
| Devices showed sign-ins and active playback. | See the reported Android version, build, last check, available update and installation outcome. Web sessions show whether a reload is available. |
| You had to contact each person about a new APK. | Send **Remind to update** to one eligible device or **Remind all** across the household. |
| Profiles could prioritize providers. | Keep provider priority, choose **Best match** or **Always ask**. Set quality, HDR, audio language, codec, size limits and wait time. |

### Help someone update

Open **Users → Synchronization** for the household or **Devices** for one account. A reminder appears on the next foreground Home check. Check the reported build after relaunch to confirm the installation.

![Living room TV reporting Android build 5 with an available update and a Remind to update button](https://raw.githubusercontent.com/NuvoraClient/nuvora/server-v0.2.0-beta.4/docs/images/dashboard-update.png)

*Example from a test household. The beta 5 offer is simulated.*

Android checks the signed list against its device and the server’s compatibility rules. The person using the device confirms installation. Self-hosted servers make no release checks and show no upgrade prompts. [See update and recovery options](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.4/docs/family.md#client-updates).

### Choose defaults for the household

In **Profiles → Settings → Sources**, select **Automatic source selection**. For example, choose **Best match** for one profile and leave another on **Provider first**. Use templates to apply settings across profiles. Lock individual settings when they should take precedence over device overrides.

![Applying Best match to the Kids profile in the Dashboard](https://raw.githubusercontent.com/NuvoraClient/nuvora/server-v0.2.0-beta.4/docs/images/dashboard-source-policy.png)

### Keep progress across devices

With sync version 5, hiding a title from Continue watching clears it from the profile’s row on other updated devices. The saved time and watched status stay intact. Older clients can still save playback progress.

## Upgrade from beta 3

1. Follow the [installation and backup instructions](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.4/docs/beta-4.md#upgrade-from-beta-3). Keep a verified PostgreSQL dump, the original media key, private environment and previous deployment files.
2. Verify the Server downloads against this release’s `SHA256SUMS`. The packaged `compose.yaml` pins `ghcr.io/nuvoraclient/nuvora-server:0.2.0-beta.4` for Linux amd64 and arm64. Preserve the existing Compose project, network settings and volumes.
3. Startup applies migration 51. Verify `/health` and `/api/status`, save open forms, reload the Dashboard and test sign-in and playback.

Android runs on a separate release schedule. Existing beta 3 clients can keep connecting. Install the signed APK from **android-v0.2.0-beta.4** manually over beta 3 to enable future update offers.
