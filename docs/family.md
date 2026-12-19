# Family setup

Use server schema 36 and the matching Android build. Set NUVORA_ORIGIN to the external HTTPS origin before testing relay playback. Back up the database and server media key separately. Keep request paths, provider headers, cookies and bodies out of access logs.

## Dashboard navigation

Use **Users** for sign-ins, devices and password resets. Use **Profiles** for shared access and preferences. Use **Connections** for provider assignments and credentials. Select a row to manage it. On a small screen open the menu beside **Connections** for customization and server tools.

## Users and profiles

1. Create a login in **Dashboard → Users → Add user**. Each new login starts with a matching private profile and permission to watch, change settings and manage sources. Remove that grant if a member should only see shared profiles.
2. Open **Dashboard → Profiles**. Select **Add profile** or open an existing profile and use **Details** to edit its name, avatar and optional four to six digit PIN. A new standalone profile starts without any grants.
3. Open **Access**. For each member, select **Watch**, then optionally **Change settings**, **Manage sources** for playlist imports and **Record & timeshift** for eligible channels. Migration 36 preserves recording access for existing grants. New grants have recording off by default. Apply the row. Watch grants entry and use of shared lists, history, favorites and progress. Removing Watch removes the grant. Changing a grant closes that member’s active sessions in the profile. A PIN change locks the profile for everyone.
4. Sign in or pair Android. A single unlocked profile opens automatically. Choose among multiple profiles and enter the PIN when prompted. Switch from **Settings → Profiles**. In Offline mode this opens the local picker where you can add another profile. Edit the active local profile to change or remove its PIN.

The administrator gets the same grant checks when watching. Support includes settings, connection tests, grants, device limits and stopping sessions. The Dashboard omits titles and watch history. People sharing a profile can see each other's progress. The server operator controls the underlying database and backup keys. PINs control normal entry and do not encrypt the viewing database.

## Settings

Open **Dashboard → Profiles**, choose a profile and open **Settings**. Choose a setting and inspect its saved value, inherited default and lock. Set a profile preference or choose **All profiles** for server defaults. Enforce a value at either scope. A server lock has the highest priority. Legacy group data and template records remain on the server for compatibility. Clearing a lock restores the underlying choice. Structured fields use JSON and the server validates submitted values. Use **Settings templates** for bulk changes.

Android Settings has a searchable category grid. Appearance, Home and navigation, output, track defaults, guide preferences, remote mappings and per-channel format and backup choices use the profile. Hardware must still support the chosen output. Android file grants, local wallpaper files, recordings, OS notifications and local integrations stay on their device. A file path cannot grant another device access.

**Synchronization** shows device contact times. Use **Profiles → Settings** to edit playback defaults and locks. **Settings templates** has a Delete action beside each saved entry. Deleting the template leaves previously applied settings intact.

## Managed connections

For **Streaming addon**, enter the full configured manifest URL. Only selected profiles receive the connection. In **Addon policy**, use a public host origin to allow, require or block a host across the server. Keep private manifest paths and credentials out of host rules.

Choose **Dashboard → Connections → Add connection**. Choose the provider first. The form shows its address format and login fields. Name the connection without putting credentials in the name. Assign profiles. Open **Routing and network** or **Network** for LAN access and supported routes. A member with source permission can add or replace a profile-only connection in **Settings → Sources → Server connections**. They cannot change shared credentials, enable LAN access or approve direct exposure. Members with settings access can hide the service for their profile.

Provider credentials are encrypted with the server media key. Only the administrator has an explicit reveal action. It requires the administrator password, records an audit event and clears the displayed value after 30 seconds. To change assignments and routing, open a connection and select **Edit connection**. Select **Replace address and credentials** only when replacing all saved credential fields. Removing an assignment removes that profile's managed index and associated progress. Back up before unassigning or deleting.

| Mode | Data path |
| --- | --- |
| Full proxy | Default. The server handles provider access and relays supported media through opaque URLs tied to the playback reservation. |
| API proxy | Server browsing and indexing with a direct media URL. The device must be able to reach it. |
| Direct | Android can browse approved media servers via **Browse directly** and query configured addons locally. Indexed playlists still use server refresh and the shared index. Video plays directly. |

Media servers and configured addons offer all three modes. For M3U, Xtream and downloads feeds, choose API proxy for direct playback with server indexing. Both direct options require an explicit administrator decision per connection. They can disclose credentials. A direct client can retain a link or token beyond sign-out. Rotate credentials at the provider if exposure must be revoked. Enable **Allow private addresses on the server’s LAN** when the provider or guide hostname resolves to a private address on the server, even for HTTPS. With this disabled the server blocks private destinations. LAN approval applies only to the configured origins reachable by the server. It allows private network HTTP, which is unencrypted. Use HTTPS where possible. No device network forwarding is involved.

| Provider | Configuration and current coverage |
| --- | --- |
| M3U and Xtream | Set an absolute playlist URL or the Xtream base URL with username and password. The server uses get.php and xmltv.php for Xtream. Supply a separate XMLTV URL when needed. Use final addresses without redirects. |
| Stalker Portal (MAG) | Enter the exact endpoint ending in /portal.php or /server/load.php and the MAC address registered for Nuvora Server. Optionally add an XMLTV guide. Select **Test connection**, then **Refresh now**. Live channels only, Full proxy, one stream across assigned profiles. See [portal requirements](providers.md#stalker--mag-live-tv). |
| Jellyfin and Emby | Server origin without a path, media user ID and access token. The server indexes movies and episodes for static streaming. |
| Plex | Base origin and Plex token. Indexes movie and show libraries using the first available part. |
| WebDAV | Directory URL and an optional username and password pair. Leave both blank for guest access. Full proxy only. Depth-one traversal with a 500-directory limit. |
| Debrid downloads | Select Real-Debrid and enter the API token. Alternatively choose a custom feed containing filename and download fields, with an optional bearer token. Only entries in that response are indexed. Refresh when links expire. |
| Streaming addon | Configured HTTPS manifest.json URL. A separate bearer token is optional for server requests. Direct requires a self-contained HTTPS manifest URL. Android checks URL-based movie and episode streams from Watch, subject to addon policy. |
| TMDB | Supply an API read access token. The standard API origin is automatic. A custom origin is optional. Only the server contacts the API. The first enabled assignment supplements Cinemeta details by IMDb ID on Android. |

For indexed services choose **Refresh now** after saving. Configure intervals from 1 to 24 hours, or 0 to disable the corresponding automatic task. The scheduler checks due timestamps on startup and once a minute. Test connection checks the relevant provider endpoint, such as a library query, directory listing or manifest. Stalker verifies an active registration. A successful response does not guarantee a playable item or valid guide.

Managed integrations are separate from existing Android device integrations. The latter still handle local sources, portal devices, advanced debrid flows, provider-specific features and transcoding. They are not migrated automatically. The managed index does not currently relay provider artwork. Public stream destinations require HTTPS. The full relay supports ordinary media, byte ranges, HLS and clear DASH with supported references. It rejects redirects, unsupported manifest references and unapproved network destinations. Provider compatibility needs testing with authorized services.
