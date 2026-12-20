# Family setup

Use server schema 39 and the matching Android build. Set NUVORA_ORIGIN to the external HTTPS origin before testing relay playback. Back up the database and server media key separately. Keep request paths, provider headers, cookies and bodies out of access logs.

## Dashboard navigation

Use **Users** for sign-ins, devices and password resets. Use **Profiles** for shared access and preferences. Use **Connections** for provider assignments and credentials. Select a row to manage it. On a small screen open the menu beside **Connections** for customization and server tools.

## Users and profiles

1. Create a login in **Dashboard → Users → Add user**. Choose existing profiles for Watch access, optionally create a profile with settings and source permissions, or leave all boxes unchecked to create a login without access. A user with no access can retry the picker after you grant access.
2. Open **Dashboard → Profiles**. Select **Add profile** or open an existing profile and use **Details** to edit its name, avatar and optional four to six digit PIN. A new standalone profile starts without any grants.
3. Open **Access**. For each member, select **Watch**, then optionally **Change settings**, **Manage sources** for playlist imports and **Record & timeshift** for eligible channels. Migration 36 preserves recording access for existing grants. New grants have recording off by default. Apply the row. Watch grants entry and use of shared lists, history, favorites and progress. Removing Watch removes the grant. Changing a grant closes that member’s active sessions in the profile. A PIN change locks the profile for everyone.
4. Sign in or pair Android. A single unlocked profile opens automatically. Choose among multiple profiles and enter the PIN when prompted. Switch from **Settings → Profiles**. In Offline mode this opens the local picker where you can add another profile. Edit the active local profile to change or remove its PIN.

### Remove a user or profile

- Select a login under **Users** and choose **Delete user** to end its sessions and remove its access grants. Profiles, settings, history and sources stay available to other members. Grant another user access through **Profiles → Access** if needed. Reusing the login name creates a new profile. Transfer ownership before removing the administrator.
- Under **Profiles → Details**, choose **Delete profile** to remove that profile for everyone. This ends its active playback and deletes its grants, settings, playlists, progress, lists, favorites and private connections. Logins and shared connections remain. Saved backup files are managed separately in **Backups**.
- In Offline mode, unlock the profile and open **Settings → Profiles → Delete profile**. Remove its recordings and schedules first. Deleting the profile removes its local data and app-storage backups. Media files in linked folders and backups in a chosen folder are kept. If you delete the last profile, choose **Add profile** to start again.

The administrator gets the same grant checks when watching. Support includes settings, connection tests, grants, device limits and stopping sessions. The Dashboard omits titles and watch history. People sharing a profile can see each other's progress. The server operator controls the underlying database and backup keys. PINs control normal entry and do not encrypt the viewing database.

## Settings

Open **Dashboard → Profiles**, choose a profile and open **Settings**. Choose a setting and inspect its saved value, inherited default and lock. Set a profile preference or choose **All profiles** for server defaults. Enforce a value at either scope. A server lock has the highest priority. Legacy group data and template records remain on the server for compatibility. Clearing a lock restores the underlying choice. Structured fields use JSON and the server validates submitted values. Use **Settings templates** for bulk changes.

Android Settings has a searchable category grid. Appearance, Home and navigation, output, track defaults, guide preferences, remote mappings and per-channel format and backup choices use the profile. Hardware must still support the chosen output. Android file grants, local wallpaper files, recordings, OS notifications and local integrations stay on their device. A file path cannot grant another device access.

**Synchronization** shows device contact times. Use **Profiles → Settings** to edit playback defaults and locks. **Settings templates** has a Delete action beside each saved entry. Deleting the template leaves previously applied settings intact.

## Managed connections

Choose individual profiles or **All current and future profiles**. The second option automatically includes each new profile, including one created alongside a login. Access still requires a profile grant. A visibility change in one profile leaves the others alone. Use **Refresh now** to populate an indexed connection when automatic refresh is off. After the first successful import, the server checks every minute for profiles missing an index. Switching back to selected profiles stops automatic assignment. Review the selection before saving because unassigning a profile removes its indexed titles.

For **Streaming addon**, enter the full configured manifest URL. Treat it as a credential. Offline installations stay on the device.

Choose **Dashboard → Connections → Add connection**. Choose the provider first. The form shows its address format and login fields. Name the connection without putting credentials in the name. Assign profiles. Open **Routing and network** or **Network** for LAN access and supported routes. A member with source permission can add, replace or remove a profile-only connection in **Settings → Sources → Server connections**. They cannot change shared credentials, enable LAN access or approve direct exposure. Members with settings access can hide the service for their profile.

On connected Android devices, **Settings → Sources → Server connections → Add profile connection** groups services by purpose. Choose **Settings → Metadata → Server metadata** for just the metadata providers. Android uses Full proxy for new profile connections. For private addresses, ask the administrator to configure LAN access from the Dashboard. Connected setup for network providers is under Server connections. Device folders and Android file permissions stay local. Offline mode has its own device integrations.

Provider credentials are encrypted with the server media key. Only the administrator has an explicit reveal action. It requires the administrator password, records an audit event and clears the displayed value after 30 seconds. To change assignments and routing, open a connection and select **Edit connection**. Select **Replace address and credentials** only when replacing all saved credential fields. Removing an assignment removes access and the indexed titles. Newly indexed sources keep activity separately on removal. An unambiguous match can recover progress and favorites.

| Mode | Data path |
| --- | --- |
| Full proxy | Default. The server handles provider access and relays supported media through opaque URLs tied to the playback reservation. |
| API proxy | Server browsing and indexing with a direct media URL. The device must be able to reach it. |
| Direct | Android can browse approved media servers via **Browse directly** and query configured addons locally. Indexed playlists still use server refresh and the shared index. Video plays directly. |

Media servers and configured addons offer all three modes. For M3U, Xtream and downloads feeds, choose API proxy for direct playback with server indexing. Both direct options require an explicit administrator decision per connection. They can disclose credentials. A direct client can retain a link or token beyond sign-out. Rotate credentials at the provider if exposure must be revoked. Enable **Allow private addresses on the server’s LAN** when the provider or guide hostname resolves to a private address on the server, even for HTTPS. With this disabled the server blocks private destinations. LAN approval applies only to the configured origins reachable by the server. It allows private network HTTP, which is unencrypted. Use HTTPS where possible. No device network forwarding is involved.

| Provider | Configuration and current coverage |
| --- | --- |
| M3U and Xtream | Set an absolute playlist URL or the Xtream base URL with username and password. The server uses get.php and xmltv.php for Xtream. Supply a separate XMLTV URL when needed. Use final addresses where possible. Media and playlist GET requests can follow up to three validated redirects. |
| Stalker Portal (MAG) | Enter the exact endpoint ending in /portal.php or /server/load.php and the MAC address registered for Nuvora Server. Optionally add an XMLTV guide. Select **Test connection**, then **Refresh now**. Live channels only, Full proxy, one stream across assigned profiles. See [portal requirements](providers.md#stalker--mag-live-tv). |
| Jellyfin and Emby | Enter the server origin without a path, username and password. Saving signs in once. Nuvora retains the resulting media user ID, device identifier and access token and discards the password. Use **Advanced** for an existing media user ID and access token. Replace credentials if access expires. The server indexes movies and episodes for static streaming. |
| Plex | Choose **Sign in with Plex**, enter the code at [plex.tv/link](https://plex.tv/link), approve access, then **Check for servers**. Choose an HTTPS address reachable from Nuvora Server. The Dashboard can also authorize LAN access. Use **Advanced** for an existing server address and token. Nuvora indexes the first available part of each movie or episode. |
| WebDAV | Directory URL and an optional username and password pair. Leave both blank for guest access. Full proxy only. Depth-one traversal with a 500-directory limit. |
| Debrid downloads | Select Real-Debrid and enter the API token. Alternatively choose a custom feed containing filename and download fields, with an optional bearer token. Only entries in that response are indexed. Refresh when links expire. |
| AllDebrid, Premiumize and TorBox | Choose the service and enter its API key. Refresh indexes videos from ready AllDebrid downloads, Premiumize folders or available TorBox torrent, Usenet and web downloads. Playback checks the file and requests a fresh HTTPS URL. These connections search files already in the account. |
| Streaming addon | Configured HTTPS manifest.json URL. A separate bearer token is optional for server requests. Direct requires a self-contained HTTPS manifest URL. Android checks URL-based movie and episode streams from Watch. |
| TMDB | Supply an API read access token. The standard API origin is automatic. A custom origin is optional. Only the server contacts the API. Supplies a TMDB ID, summary and image paths. |
| TheTVDB | Enter a v4 API key and a subscriber PIN if required. Looks up names, year, description and artwork. |
| IMDb gateway | Enter a licensed HTTPS gateway origin and bearer token for title, year and rating. See [gateway requirements](providers.md#android-video-metadata). |
| OMDb | Enter an [OMDb API key](https://www.omdbapi.com/). Adds a plot, title, year, rating and poster when available. |
| Fanart.tv | Enter a project API key for posters, backgrounds and logos. |

When opening a movie or series, Android uses Cinemeta and requests extra details by IMDb ID from Nuvora Server. The server queries the first enabled connection of each metadata provider for the profile. A failed provider leaves the other results available. TMDB supplies the preferred synopsis, the licensed gateway takes precedence over OMDb for ratings, and Fanart.tv can replace artwork. Android downloads public artwork from supported image hosts. Changes from another device can take up to 15 minutes to appear on cached title pages.

For indexed services choose **Refresh now** after saving. Configure intervals from 1 to 24 hours, or 0 to disable the corresponding automatic task. The scheduler checks due timestamps on startup and once a minute. Test connection checks the relevant provider endpoint, such as a library query, directory listing or manifest. Stalker verifies an active registration. A successful response does not guarantee a playable item or valid guide.

Managed integrations are separate from existing Android device integrations. The latter still handle local sources, portal devices, advanced debrid flows, provider-specific features and transcoding. They are not migrated automatically. The managed index does not currently relay provider artwork. Public stream destinations require HTTPS. The full relay supports ordinary media, byte ranges, HLS and clear DASH with supported references. It rejects redirects, unsupported manifest references and unapproved network destinations. Provider compatibility needs testing with authorized services.

## Family profile settings

Use Profiles → Settings to edit the layout, theme, remote or startup choices. Select a channel by playlist and search. Setting locks override profile edits. Recording buffers and quotas follow the profile. Recordings, schedules and storage permissions stay on the device. Lowering a quota does not remove existing files.

## Shared imports and group preferences

Select the content types for M3U and Xtream in Connections. Refresh now after changing the selection. Members with Change settings can open Live TV → Playlists → Manage groups and move groups or reset to the provider order. Source managers can refresh personal connections. Shared media servers use Nuvora progress. A personal media server can opt into best-effort reporting of saved positions and completion.

## Server SMB shares

In Dashboard → Connections choose SMB share, enter smb://host/share or a subfolder, enable server LAN access, and use a read-only account. Use DOMAIN\\user when required. Only private destinations on TCP 445 are supported. DFS, guest mode and reparse points are disabled. The container includes Java. For a source install run the commands below from the repository root with Java 17 and Maven. Keep the environment variable set when starting Nuvora.

```sh
export NUVORA_SMB_CLASSPATH="$PWD/dist/share:$PWD/dist/share/*"
mvn -f packages/providers/smb/pom.xml org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies -DoutputDirectory="$PWD/dist/share"
javac -cp 'dist/share/*' -d dist/share packages/providers/smb/NuvoraShare.java
```
