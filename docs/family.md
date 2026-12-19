# Family setup

Use server schema 35 and the matching Android build. Set NUVORA_ORIGIN to the external HTTPS origin before testing relay playback. Back up the database and server media key separately. Keep request paths, provider headers, cookies and bodies out of access logs.

## Users and profiles

1. Create a login in **Dashboard**. Each new login starts with a matching private profile and full access to it. Remove that grant if a member should only see shared profiles.
2. Open **Dashboard → Profiles**. Create a profile or choose one to edit its name, avatar, group and optional four to six digit PIN. A new standalone profile starts without any grants.
3. For each member, select **Watch**, then optionally **Change settings** and **Manage sources**. Apply the row. Watch grants entry and use of shared lists, history, favorites and progress. Removing Watch removes the grant. Changing a grant closes that member’s active sessions in the profile. A PIN change locks the profile for everyone.
4. Sign in or pair Android. A single unlocked profile opens automatically. Choose among multiple profiles and enter the PIN when prompted. Switch from **Settings → Profiles**. In Offline mode this opens the local picker where you can add another profile. Edit the active local profile to change or remove its PIN.

The administrator gets the same grant checks when watching. Support includes settings, connection tests, grants, device limits and stopping sessions. The Dashboard omits titles and watch history. People sharing a profile can see each other's progress. The server operator controls the underlying database and backup keys. PINs control normal entry and do not encrypt the viewing database.

## Settings

Open **Dashboard → Profiles → Review settings** on the selected profile. Choose a setting and inspect its saved value, inherited default and lock. Set a profile preference or choose the profile group or server for defaults. Enforce a value at any of these scopes. A server lock has the highest priority, followed by profile and group locks. Clearing a lock restores the underlying choice. Structured fields use JSON and the server validates submitted values. Use **Settings templates** for bulk changes.

Android Settings has a searchable category grid. Appearance, Home and navigation, output, track defaults, guide preferences, remote mappings and per-channel format and backup choices use the profile. Hardware must still support the chosen output. Android file grants, local wallpaper files, recordings, OS notifications and local integrations stay on their device. A file path cannot grant another device access.

## Managed connections

Choose **Dashboard → Connections**. Enter a recognizable label without private information, select a provider and enter the complete endpoint and any required credentials. Assign profiles. A member with source permission can add or replace a profile-only connection in **Settings → Sources → Server connections**. They cannot change shared credentials, enable LAN access or approve direct exposure. Members with settings access can hide the service for their profile.

Provider credentials are encrypted with the server media key. Only the administrator has an explicit reveal action. It requires the administrator password, records an audit event and clears the displayed value after 30 seconds. Providing a replacement endpoint replaces all credential fields. Leave it blank to keep them. Removing an assignment removes that profile's managed index and associated progress. Back up before unassigning or deleting.

| Mode | Data path |
| --- | --- |
| Full proxy | Default. The server handles provider access and relays supported media through opaque URLs tied to the playback reservation. |
| API proxy | Server browsing and indexing with a direct media URL. The device must be able to reach it. |
| Direct | Android can browse approved media servers via **Browse directly** and query configured addons locally. Indexed playlists still use server refresh and the shared index. Video plays directly. |

Both direct options require an explicit administrator decision per connection. They can disclose credentials. A direct client can retain a link or token beyond sign-out. Rotate credentials at the provider if exposure must be revoked. LAN approval applies only to the configured origins reachable by the server. It allows private network HTTP, which is unencrypted. Use HTTPS where possible. No device network forwarding is involved.

| Provider | Configuration and current coverage |
| --- | --- |
| M3U and Xtream | Set an absolute playlist URL or the Xtream base URL with username and password. The server uses get.php and xmltv.php for Xtream. Supply a separate XMLTV URL when needed. Use final addresses without redirects. |
| Jellyfin and Emby | Base origin, media user ID and API token. The server indexes movies and episodes for static streaming. |
| Plex | Base origin and Plex token. Indexes movie and show libraries using the first available part. |
| WebDAV | Directory URL, username and password. Full proxy only. Depth-one traversal with a 500-directory limit. |
| Debrid | Authorized downloads feed containing filename and download fields, with a bearer token. A Real-Debrid API root uses its downloads endpoint. Only entries in that response are indexed. Refresh when links expire. |
| Addon | HTTPS manifest.json URL. Android checks URL-based movie and episode streams from Watch, subject to addon policy. |
| Metadata | TMDB API origin with a read bearer token. The first enabled assignment supplements Cinemeta details by IMDb ID on Android. |

For indexed services choose **Refresh now** after saving. Configure intervals from 1 to 24 hours, or 0 to disable the corresponding automatic task. The scheduler checks due timestamps on startup and once a minute. Test connection checks HTTP availability. It does not guarantee a playable item or valid guide.

Managed integrations are separate from existing Android device integrations. The latter still handle local sources, portal devices, advanced debrid flows, provider-specific features and transcoding. They are not migrated automatically. The managed index does not currently relay provider artwork. Public stream destinations require HTTPS. The full relay supports ordinary media, byte ranges, HLS and clear DASH with supported references. It rejects redirects, unsupported manifest references and unapproved network destinations. Provider compatibility needs testing with authorized services.
