# Family setup

The client update tools require migration 51 and an Android build with the updater.

Set NUVORA_ORIGIN to the external HTTPS origin before testing relay playback, or use the [private LAN setup](deployment.md#private-lan-access-for-android) for a trusted home network. Back up the database and server media key separately. Keep request paths, provider headers, cookies and bodies out of access logs.

## First connection

1. Open Nuvora in a browser on the server. With Compose, use `http://localhost:8787` and the value of `NUVORA_SETUP_CODE` in your private `.env` file. Create the administrator. Setup creates a matching profile and opens **Connections**.
2. Select **Add connection**. Choose a provider you can access, enter its details and select your profile under **Assign to profiles**. Save the connection. For a server-indexed source, wait for the import to finish.
3. [Enable LAN access](deployment.md#private-lan-access-for-android) if you use a separate TV or phone. On Android enter the full server address, including the scheme and port. Choose **Use a password**, or open **Devices → Pair a device** in a signed-in browser and enter the one-time code in the Android app. The QR code opens a browser session.
4. Choose a title you own or open the Live TV guide. If a family member cannot see the same source, check their profile grant and the connection’s assigned profiles.

| First connection in the Dashboard | Android TV sign-in |
| --- | --- |
| ![Connections before adding a source](images/first-source.png) | ![Nuvora Connect with pairing, password and Offline mode options](images/android-connect.png) |

## Client updates

1. The server operator installs the [server package](deployment.md#backups-and-upgrades). It includes Dashboard and web. Save any open forms and choose **Reload** if the page changes. Only the operator deploys server upgrades.
2. Install the first signed updater APK manually over the existing Android app on each device. Preserve app data. Older apps cannot display the new prompts. Development builds can report their version but cannot use the official updater.
3. While Home is open, Android checks for releases about every six hours. It selects the highest build compatible with the device, release channel and connected server. Choose **Update now**, allow Nuvora as an installation source if asked, then confirm in Android. **Later** pauses offers for that build for seven days. Finish recordings and imports first.
4. Use **Settings → System → Updates → Check now** to retry. Beta builds include betas by default. Turn off **Include beta releases** to wait for a higher stable build. Offline mode has its own automatic check switch and uses device and channel compatibility only.
5. In Dashboard open **Users → Synchronization** for the household or a member’s **Devices** for one account. Refresh to see installed and offered versions, last check and reported outcome. **Remind to update** or **Remind all** queues an offer for eligible sessions, including devices that chose Later. The next foreground Home check displays it. Acknowledgement means the offer appeared. Check the reported build after relaunch to confirm installation. Signing out removes that session’s status and reminders.

If GitHub is unreachable, compatible playback continues. Last known information can be stale. A server without compatibility metadata gets no automatic connected offers. When the server rejects your version, choose **Retry**, check for a compatible upgrade when available, or choose **Change server** to return to sign-in and **Offline mode**. Contact the administrator if no supported upgrade exists. Keep the installed app and its data. Offline mode has a separate library.

## Dashboard navigation

The [first-run **Connections** screen](images/first-source-mobile.png) walks through adding a provider, choosing profiles and pairing Android. On later visits, administrators sign in to **Users**. Members open their [profile tools](images/web-profile.png) or choose a profile they can access. Administrators can open **My profile** to use the same tools. Use **Devices** for pairing. Playlist file import and playback are available in the Android app. In **Connections**, [review addon features](images/addon-features.png) to choose which streams, metadata and catalogs profiles can access.

Live TV playlist controls show imported playlists and IPTV connections. Jellyfin, Emby, Plex, cloud downloads and shares use the same internal catalog index and remain available to the playback picker. Manage them under Connections. Direct server results can show different files for the same movie or episode. Server-indexed results use the metadata stored during import.

Use **Users** for sign-ins, devices and password resets. Use **Profiles** for shared access and preferences. Use **Connections** for provider assignments and credentials. Select a row to manage it. On a small screen open the menu beside **Connections** for customization and server tools.

## Users and profiles

1. Create a login in **Dashboard → Users → Add user**. Choose existing profiles for Watch access, optionally create a profile with settings and source permissions, or leave all boxes unchecked to create a login without access. A user with no access can retry the picker after you grant access.
2. Open **Dashboard → Profiles**. Select **Add profile** or open an existing profile and use **Details** to edit its name, avatar and optional four to six digit PIN. A new standalone profile starts without any grants.
3. Open **Access**. For each member, select **Watch**, then optionally **Change settings** and **Manage sources** for playlist imports. Apply the row. Watch grants entry and use of shared lists, history, favorites and progress. Removing Watch removes the grant. Changing a grant closes that member’s active sessions in the profile. A PIN change locks the profile for everyone.
4. Sign in or pair Android. A single unlocked profile opens automatically. Choose among multiple profiles and enter the PIN when prompted. Switch from **Settings → Profiles**. In Offline mode this opens the local picker where you can add another profile. Edit the active local profile to change or remove its PIN.

### Remove a user or profile

- Select a login under **Users** and choose **Delete user** to end its sessions and remove its access grants. Profiles, settings, history and sources stay available to other members. Grant another user access through **Profiles → Access** if needed. Reusing the login name gives no access until you choose a profile. Transfer ownership before removing the administrator.
- Under **Profiles → Details**, choose **Delete profile** to remove that profile for everyone. This ends its active playback and deletes its grants, settings, playlists, progress, lists, favorites and private connections. Logins and shared connections remain. Saved backup files are managed separately in **Backups**.
- In Offline mode, unlock the profile and open **Settings → Profiles → Delete profile**. Remove its recordings and schedules first. Deleting the profile removes its local data and app-storage backups. Media files in linked folders and backups in a chosen folder are kept. If you delete the last profile, choose **Add profile** to start again.

The administrator gets the same grant checks when watching. Support includes settings, connection tests, grants, device limits and stopping sessions. The Dashboard omits titles and watch history. People sharing a profile can see each other's progress. The server operator controls the underlying database and backup keys. PINs control normal entry and do not encrypt the viewing database.

### Choose a profile on Android

The **Who’s watching?** screen uses the color saved for each profile. Select a portrait to continue. A lock badge means the profile requires a PIN. Select a locked profile to open the keyboard. Use **Done** to submit the PIN. If the PIN is incorrect, the field stays available for correction. Press **Back** to close the keyboard. On TV, press Up from the first row to refresh the list or sign out. Pause on an icon to read its label. Press Down to return to your profile.

Offline mode includes an **Add profile** tile and a separate exit action. The portraits and background are drawn on the device before any library is opened.

![TV profile chooser with sample profiles and a lock on the focused avatar](images/android-tv-profiles.png)

### Android TV Home screen

Go to **Settings → Home & navigation → Android TV channels** on a compatible TV. Every profile starts with all four rows off on each TV. Anyone with access to the TV can see titles and artwork on its launcher, even when the profile has a PIN. Only add a row if the household is comfortable sharing it.

![Android TV channels and privacy warning with all four rows off](images/android-tv-channels.png)

| Row | What appears |
| --- | --- |
| Continue watching | Movies and episodes with a saved position |
| Next up | Unwatched episodes after a completed one |
| Combined | Continue watching followed by Next up, with each series listed once |
| Watchlist | Titles saved to My list |

The three activity rows use wide artwork. The app and launcher look up the same season and episode still, including for progress synced from another device. A landscape backdrop can fill in when the still is unavailable. An episode badge such as **S2 E1** identifies the episode. Nuvora sends the title and playback position separately so the launcher can display them. The launcher controls whether it shows progress. Watchlist keeps poster artwork when available.

Select the row, choose **Add channel** and approve the request on the TV. If a channel says **Hidden**, select **Show on TV** or check the launcher’s channel settings. Some launchers do not display app channels. Empty rows need at least one title. Open Nuvora to refresh after changes on another device.

Choose a card to open details. A protected profile always asks for its PIN again. Select an episode to play it or hold **Select** for **Choose source**, list and watched controls. Hold the current episode and choose **Hide from Continue watching** to remove that checkpoint from Home and the shared activity rows while keeping the saved time. Removing a channel or dismissing a card on the launcher keeps progress and list membership. Switching profiles or signing out clears the published rows. The TV remembers each profile’s row preferences. If you return to a profile, the launcher may ask you to show its channels again.

## Settings

On Android TV and wide tablets, move through settings categories on the left and open controls on the right. Phones show a single list. Search across categories to find a setting. Hold the Settings shortcut on Home to open profile controls.

Open **Dashboard → Profiles**, choose a profile and open **Settings**. Choose a setting and inspect its saved value, inherited default and lock. Set a profile preference or choose **All profiles** for server defaults. Enforce a value at either scope. A server lock has the highest priority. Legacy group data and template records remain on the server for compatibility. Clearing a lock restores the underlying choice. Use the preview to check Home rows, navigation, remote controls and channel settings. Reset an override to inherit the default. Use **Settings templates** for bulk changes.

Under **Sources**, set **Automatic source selection** to **Provider first**, **Best match** or **Always ask**. Set a preferred resolution, dynamic range, codec, language code and wait time. An empty language follows playback defaults. Maximum resolution and file size apply to automatic choices. A file without the required metadata stays available manually. A limit of zero GB means unlimited. Settings templates accept the same values.

Android uses the same selection rules for **Play** and **Resume**. In **Settings → Playback → Automatic source selection**, members with permission to change settings can select **This device** to override individual fields locally. A lock overrides both saved profile choices and device-specific values. These are playback preferences. Use source assignments and permissions to restrict access. Anyone watching can open **Show sources** to choose a version for that session. This leaves the profile order unchanged.

Under **Sources**, choose a **Metadata provider** or edit **Source picker order**. Add providers in priority order, move them with the arrows and remove them with ×. Unlisted providers keep their relative order after the ranked ones. Only assigned and enabled sources can supply results. Each provider keeps its own stream ranking.

Under **Playback segments**, set recap, intro, credits and preview independently to **Show button**, **Skip automatically** or **Disabled**. The first sync with an updated server imports existing device choices where the profile has no saved choice. A profile lock or server lock takes priority.

**Settings templates** covers the same 84 portable preferences. Choose **Include** to edit an ordered list or a structured setting. Select a profile to browse its channels and playlists when building a layout. Applying a template leaves assignments unchanged. Each recipient needs access to referenced sources.

Android Settings has a searchable category grid. Appearance, Home and navigation, output, track defaults, guide preferences, remote mappings and per-channel format and backup choices use the profile. Hardware must still support the chosen output. Android file grants, local wallpaper files, recordings, OS notifications and local integrations stay on their device. A file path cannot grant another device access.

**Synchronization** shows device contact times. Use **Profiles → Settings** to edit playback defaults and locks. **Settings templates** has a Delete action beside each saved entry. Deleting the template leaves previously applied settings intact.

## Managed connections

Choose individual profiles or **All current and future profiles**. The second option automatically includes each new profile, including one created alongside a login. Access still requires a profile grant. A visibility change in one profile leaves the others alone. Use **Refresh now** to populate an indexed connection when automatic refresh is off. After the first successful import, the server checks every minute for profiles missing an index. Switching back to selected profiles stops automatic assignment. Review the selection before saving because unassigning a profile removes its indexed titles.

For **Stremio addon**, enter the full configured manifest URL. Treat it and any optional M3U URL as credentials. Select **Review addon features**, uncheck unwanted resources and catalogs, then save. In Android connection settings an editable profile can **Choose what to import** within that selection. Disable Search to keep global search terms away from that provider. Direct devices receive the configured credentials and can independently reach the publisher. Use Full proxy to keep those credentials on the server.

Choose **Dashboard → Connections → Add connection**. Choose the provider first. The form shows its address format and login fields. Name the connection without putting credentials in the name. Assign profiles. Open **Routing and network** or **Network** for LAN access and supported routes. A member with source permission can add, replace or remove a profile-only connection in **Settings → Sources → Server connections**. They cannot change shared credentials, enable LAN access or approve direct exposure. Members with settings access can hide the service for their profile.

On connected Android devices, **Settings → Sources → Server connections → Add profile connection** groups services by purpose. Choose **Settings → Metadata → Server metadata** for just the metadata providers. Android uses Full proxy for new profile connections. For private addresses, ask the administrator to configure LAN access from the Dashboard. Connected setup for network providers is under Server connections. Device folders and Android file permissions stay local. Offline mode has its own device integrations.

Provider credentials are encrypted with the server media key. Only the administrator has an explicit reveal action. It requires the administrator password, records an audit event and clears the displayed value after 30 seconds. To change assignments and routing, open a connection and select **Edit connection**. Select **Replace address and credentials** only when replacing all saved credential fields. Removing an assignment removes access and the indexed titles. Newly indexed sources keep activity separately on removal. An unambiguous match can recover progress and favorites.

| Mode | Data path |
| --- | --- |
| Full proxy | Default. The server handles provider access and relays supported media through opaque URLs tied to the playback reservation. |
| Server-managed | Nuvora Server handles browsing and library updates. Each device streams video directly from the provider, saving server bandwidth. |
| Direct | Android requests approved credentials, browses the provider and plays its video. Each device builds its own playlist or download index. Playback still requires a server reservation. |

M3U, Xtream, download services, media servers and supported addons offer all three modes. Direct requires an endpoint the Android device can reach. Choose Server-managed for direct playback with server indexing. Both direct options require an explicit administrator decision per connection. They can disclose credentials. A direct client can retain a link or token beyond sign-out. Rotate credentials at the provider if exposure must be revoked. Enable **Allow private addresses on the server’s LAN** when the provider or guide hostname resolves to a private address on the server, even for HTTPS. With this disabled the server blocks private destinations. LAN approval applies only to the configured origins reachable by the server. Android and the Dashboard warn when entering an HTTP address, including an explicit guide URL. Use HTTPS where possible. No device network forwarding is involved.

| Provider | Configuration and current coverage |
| --- | --- |
| M3U and Xtream | Set an absolute playlist URL or the Xtream base URL with username and password. For Xtream, **Test connection** checks the account at `player_api.php`. A successful login does not verify each catalog or guide. **Refresh now** loads selected catalogs and the guide from `xmltv.php` when live TV is enabled. Nuvora Server streams Xtream categories and titles in batches, up to 512 MiB and 500,000 rows per response. Opening or checking a series requests its episodes. Specials in season 0 are omitted. When the account API is unavailable, the check accepts a legacy `get.php` export only if it starts with playlist data. Supply a separate XMLTV URL when needed. A guide failure preserves the successful playlist update time so scheduled retries can fetch only the guide. Use final addresses where possible. Media and playlist GET requests can follow up to three validated redirects. |
| Stalker Portal (MAG) | Enter the exact endpoint ending in /portal.php or /server/load.php and the MAC address registered for Nuvora Server. Optionally add an XMLTV guide. Select **Test connection**, then **Refresh now**. Live channels only, Full proxy, one stream across assigned profiles. See [portal requirements](providers.md#stalker--mag-live-tv). |
| Jellyfin and Emby | Enter the server origin without a path, username and password. Saving signs in once. Nuvora retains the resulting media user ID, device identifier and access token and discards the password. Use **Advanced** for an existing media user ID and access token. Replace credentials if access expires. The server indexes movies and episodes for static streaming. |
| Plex | Choose **Sign in with Plex**, enter the code at [plex.tv/link](https://plex.tv/link), approve access, then **Check for servers**. Choose an HTTPS address reachable from Nuvora Server. The Dashboard can also authorize LAN access. Use **Advanced** for an existing server address and token. Nuvora indexes the first available part of each movie or episode. |
| SMB | Signed SMB 2/3 on the server’s private network. See [server SMB shares](#server-smb-shares). Full proxy only. |
| WebDAV | Directory URL and an optional username and password pair. Leave both blank for guest access. Full proxy only. Depth-one traversal with a 500-directory limit. |
| Debrid downloads | Select Real-Debrid and enter the API token. Alternatively choose a custom feed containing filename and download fields, with an optional bearer token. Only entries in that response are indexed. Refresh when links expire. |
| AllDebrid, Premiumize and TorBox | Choose the service and enter its API key. Refresh indexes videos from ready AllDebrid downloads, Premiumize folders or available TorBox torrent, Usenet and web downloads. Playback checks the file and requests a fresh HTTPS URL. These connections search files already in the account. |
| Stremio addon | Configured HTTP or HTTPS manifest.json URL. A separate bearer token is optional for server requests. Direct requires a self-contained manifest URL. Android uses enabled catalogs, metadata, movie and episode links, subtitles and Live TV. |
| TMDB | Supply an API read access token. The standard API origin is automatic. A custom origin is optional. Only the server contacts the API. Supplies a TMDB ID, summary and image paths. |
| TheTVDB | Enter a v4 API key and a subscriber PIN if required. Looks up names, year, description and artwork. |
| IMDb gateway | Enter a licensed HTTP or HTTPS gateway origin and bearer token for title, year and rating. See [gateway requirements](providers.md#android-video-metadata). |
| OMDb | Enter an [OMDb API key](https://www.omdbapi.com/). Adds a plot, title, year, rating and poster when available. |
| Fanart.tv | Enter a project API key for posters, backgrounds and logos. |

For server-indexed Jellyfin and Emby libraries, use **Refresh now** after upgrading to import catalog IDs. Android can match movies by IMDb ID or, when missing, TMDB ID. Episodes match by TVDB episode ID when available. If that field is missing, the server looks up the parent series and combines its IMDb or TMDB ID with the season and episode numbers. Season zero stays out of the episode picker. A title can be present in the index and still be absent from **Watch** if it lacks a matching ID or an unambiguous title and year.

For guide previews, Android tries the programme image first. If it is missing or fails, a connected guide can use a matching poster from the profile’s enabled, server-indexed movies or series. Nuvora skips ambiguous titles and keeps programme titles on the server. With channel logos enabled the fallback is the channel logo or a locally generated station badge.

When opening a movie or series, Android uses Cinemeta and requests extra details by IMDb ID from Nuvora Server. The server queries the first enabled connection of each metadata provider for the profile. A failed provider leaves the other results available. TMDB supplies the preferred synopsis, the licensed gateway takes precedence over OMDb for ratings, and Fanart.tv can replace artwork. Android downloads public artwork from supported image hosts. Changes from another device can take up to 15 minutes to appear on cached title pages.

For indexed services choose **Refresh now** after saving. Open **Refresh schedule** to choose separate library and guide timers. Use the [visual builder](../README.md#schedule-playlist-and-guide-updates) to choose minutes, hours, dates, months and weekdays. Select **Add rule** for another pattern, then check the next three runs. A profile with import permission can change its own connection schedules from Android **Server connections**. Shared schedules are read-only there. Choose **Time format** in Dashboard **Customization → Appearance** for this browser or Android **Settings → Appearance** for the profile. The scheduler checks due timestamps on startup and once a minute. Test connection checks the relevant provider endpoint, such as a library query, directory listing or manifest. Stalker verifies an active registration. A successful response does not guarantee a playable item or valid guide.

Local files and Offline providers remain separate. Existing device connections are not uploaded automatically. Supported private artwork is fetched through the server using a short-lived URL. Public stream destinations require HTTPS. The full relay supports ordinary media, byte ranges, HLS and clear DASH with supported references. It rejects unsupported manifest references and unapproved network destinations. Test provider compatibility with authorized services.

## Family profile settings

Use Profiles → Settings to edit the layout, theme, remote or startup choices. Select a channel by playlist and search. Setting locks override profile edits. Recording quality, timeshift buffer size and storage quota follow the profile. Recordings, schedules and storage permissions stay on the device. Lowering a quota does not remove existing files.

## Shared imports and group preferences

Select the content types for M3U and Xtream in Connections. Refresh now after changing the selection. Members with Change settings can open Live TV → Playlists → Manage groups and move groups or reset to the provider order. All includes newly discovered groups. A manual selection leaves new groups off. Changing the imported sections clears the affected indexes. Refresh to repopulate them. Source managers can refresh personal connections. Shared media servers use Nuvora progress. A personal media server can opt into best-effort reporting of saved positions and completion.

## Server SMB shares

In Dashboard → Connections choose **SMB share**, enter `smb://host/share` or a subfolder, enable server LAN access and use a read-only account. Use `DOMAIN\user` when required. The built-in Rust reader requires SMB signing and a private address on TCP 445. DFS, guest mode and reparse points are disabled. Test the connection, refresh it and check a seek before sharing it with other profiles.

## Family connections on Android

Open Settings → Sources → Server connections. Select an enabled Direct service and choose Browse directly or Refresh on this device. Choose the playlist in Live TV to view its guide. Group visibility and order use Manage groups. Android checks refresh intervals when opening the device catalog. The connection test in Settings checks reachability from the server. Browse directly checks the Android path.

Use Home rows for server libraries, indexed shares and compatible addon catalogs. An addon navigation shortcut opens its first catalog. Use the Android editor to pick a specific one. Addons with only streaming resources are available from Watch. The server does not transcode video.

An unlocked session can keep its cached Home and current guide during an outage. Pending profile edits sync when the server returns. Direct playlist and download activity retries on the next contact with the same connection revision. Reopening checks server access. New playback always requires a reservation. The player stops at most 45 seconds after the last successful renewal. Removing access invalidates reservations on the server. A device outside server contact learns of it on renewal or at expiry. A provider URL already disclosed to the device can remain valid outside Nuvora.

Keep recordings and schedules on the device and profile that created them. Anyone with Watch access can record supported live channels, including Direct playlists. A Direct booking uses the device catalog for the original connection revision. Editing the connection can require a new booking. Direct activity uses an opaque item reference and the original service identity. Restoring the encrypted connection or reassigning it preserves that identity. Recreating it from scratch creates a new identity.

## Rehearse family setup

1. Run `npm run check` and `npm run e2e` with the [development tools](../README.md#local-development). The Dashboard checks exercise an unassigned login, a later Watch grant and a new login with multiple profiles. The server tests transfer an encrypted profile between two disposable installations with independent keys.
2. Follow the [TV setup](platforms.md#android-tv-hardware-test) and run `npm run test:tv -- family` on an idle TV. The temporary app uses its own database, server and generated video. The connected checks restart the test app while a PIN profile is active. The Direct check returns HTTP 503 for test API calls while the video remains reachable. Expect the player to stop when its 45-second authorization expires.
3. On a second authorized Android device, sign in with a separate login granted the same test profile. Check that edits to Home, favorites and progress follow the profile. Confirm that a different profile stays independent and the local recording stays on the first device. For a separate Compose installation, follow the [real-data procedure](deployment.md#testing-with-real-data-via-compose).

On the configured workstation, always use the [existing Rust server accounts](local-library.md#accounts-and-private-data) for live checks. Profile sync uses one shared profile. A [watch party](watch-party.md) needs a distinct profile per viewer.
