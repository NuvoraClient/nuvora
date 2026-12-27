# Nuvora security

Review [profile access and managed connections](docs/family.md) before assigning providers. Keep NUVORA_MEDIA_KEY private. Direct and Server-managed can expose reusable credentials to authorized devices. Disable request and access logging of relay URLs. PINs restrict profile selection. Anyone with server storage and key access can read stored data.

Use private development environments until deployment hardening is complete. Never expose an uninitialized service publicly. Use only authorized media. Keep environment files, playlists, session material and database copies private. Direct playback discloses the selected stream URL to the playing device and the device address to the provider. Use short-lived provider URLs where possible.

Report vulnerabilities privately to the repository owner. Include affected versions and a minimal reproduction with synthetic data. Do not publish live credentials, sensitive logs or private media.

The [LAN setup](docs/deployment.md#private-lan-access-for-android) publishes port 8787 on loopback and optionally on one additional host address. Android enables cleartext networking and asks for confirmation before HTTP sign-in, pairing or adding an HTTP provider. The Dashboard warns on HTTP network sign-in and HTTP provider and guide fields. An approved session reconnects to its saved address. HTTP exposes credentials, tokens and media to interception and tampering. Use a trusted network with restricted inbound access or use HTTPS. HTTP does not grant the server access to private provider addresses. That requires separate administrator approval. Failed submissions keep masked fields in memory in the active form and exclude them from Android saved view state.

The default loopback setup assumes a trusted local machine. Set a random `NUVORA_SETUP_CODE` before first start on shared systems. Keep `NUVORA_MEDIA_KEY` or the generated media.key with protected backups, separate from database dumps. Losing it prevents playback of encrypted URLs. Use HTTPS at a trusted reverse proxy for remote access. Alongside peer IP limits, each server process caps consecutive failed sign-ins and PIN checks at ten per minute per normalized login or profile. These bounded counters are in memory. Restarting a process clears them. Two-factor authentication is tracked separately.

Standalone Android stores media addresses encrypted with a per-library key protected by a separate Android Keystore alias. Titles, groups, provider IDs, URL fingerprints, favorites and viewing history are readable inside the private app database. Keep credentials out of playlist labels. An optional PIN protects profile selection within the app. It does not isolate data from someone with access to the application’s private storage. **On device → Clear history** removes viewing history and resume points but keeps titles, links and favorites. Exiting retains local data. Android system backup excludes app data. Offline mode offers separate encrypted exports.

Android encrypts the server origin and both session cookies with an Android Keystore key in backup-excluded app storage. Managed playback requires a reachable server. If you sign out while offline, revoke the remaining session through **Devices** in another browser. Revocation blocks subsequent API requests. Already disclosed provider links may remain usable until the provider expires them.

Concurrent playback limits control new URL issuance and renewal in connected Nuvora clients. They cannot invalidate a previously disclosed direct URL. The provider controls access to the underlying stream. A lost client can hold a slot for up to 45 seconds. Standalone playback uses no server reservation.

The installation identifier selects a theme and accompanies Android’s optional longer sign-in. These headers describe client intent and cannot prove which app sent a request. Only regular members can opt into a 30-day deadline. Admin and browser sessions keep their 12-hour deadline. Do not select this option on a shared device. Keep `X-Nuvora-Installation` out of logs. Clearing browser storage or Android app data creates a new identifier at the next login. A Dashboard theme reset clears saved choices even for signed-out installations.

Keep pairing codes, QR images and scanned links private. Android requests screen-capture protection while showing a code and hides it on pause. Treat the displayed code as visible to anyone nearby. Use a trusted scanner and verify the server address and account before confirming. Avoid shared clipboard history, screenshots and request body logging. If someone else sees a code, cancel it or generate a replacement and check Devices for unfamiliar sessions. Cancelling a code leaves any completed sign-in active.

A device entry represents one session. Device limits govern new sessions. Use revocation or account disablement to stop existing access. Match the device number and sign-in time with the member. Device descriptions come from the client. If the member’s password is compromised, reset it to sign out all devices.

The Dashboard audit log is available only to the current administrator. It includes account names, policy changes and session numbers. Protect database access and backups. An operator with write access to the database can alter history.

Treat server shell and database write access as owner-level privileges. The [local owner recovery command](docs/deployment.md#recover-the-owner-password) uses that access. No HTTP route or setup code can trigger it. Restrict access to deployment credentials, database files, backups and the container runtime.

The Dashboard requires [reauthentication](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html) for member password resets. Verify the member’s identity before resetting access. Use a unique password and a private delivery channel. The application does not send notifications or force a password change on the next login.

Nuvora Server stores digests of live and spent refresh tokens. It revokes the affected device on replay and removes its token history on session deletion. A lost renewal response can require signing in again. Use a trusted HTTPS origin and preserve both Set-Cookie fields through your proxy. Never log cookie headers. Legacy sessions keep their original deadline without renewal until the next sign-in.

[Ownership transfer](docs/deployment.md#transfer-ownership) is a local maintenance operation. Stop the server to avoid in-flight privileged requests. Have each party enter their own password privately. Review infrastructure access separately, including shell access, backups and database credentials.

## External subtitles on Android

Choose a trusted UTF-8 SRT or WebVTT document. Android grants temporary access to that document. Nuvora keeps the selected subtitle track in memory for the open video and sends neither the file nor its location to Nuvora Server. A cloud document provider may download the file when you select it. Choose a local document for offline access.

## Remote playlist links on Android

Use direct HTTPS sources you trust. Android rejects redirects and embedded user info. Keep tokens out of display names. The device fetches the provider document separately from Connect. A dedicated Keystore key protects its URL with AES-GCM, bound to the local library or the server origin and username, plus a changing content handle. Stale links are discarded on the next successful playlist listing. Sign-out alone retains encrypted links for that account on this device.

The server receives the entire M3U in connected mode, including any credentials in media URLs or playlist metadata. It encrypts playable addresses and keeps searchable metadata readable. The remote playlist URL itself stays on Android unless it also appears inside the M3U. Disabling a source prevents new playback for titles with no other enabled source. It cannot revoke an address a player already received.

### Channel logos

Only preview artwork from a trusted source. Android connects to the displayed provider host or the custom HTTPS address you supply. The host sees the request and your network address. Android rejects redirects and sends no Nuvora session or portal credentials. The server never downloads the image.

Provider links in playlists can contain private tokens. They are encrypted at rest and available to the owning account through the logo editor. Personal image URLs are transient. Saved thumbnail pixels are readable inside the local app database or the connected server database and its backups. Use only artwork you can share with other devices on your account.

### Xtream credentials

The provider receives the username and password in URL query parameters during connection testing and browsing. Live and catch-up playback paths also contain both values. An archive request additionally reveals the selected broadcast time and duration to the provider. Keep request paths, queries and playback links out of logs, screenshots and support reports. Use a provider-specific password.

Android saves the encrypted account and selection after import, using the same account and content binding as refresh links. In connected mode the server and devices authorized to play a title can recover the credentials from its playback URL. Use standalone mode if that access is inappropriate. Rotate exposed credentials at the provider.

### Managed media and metadata

Use HTTPS for both the Nuvora server and provider login. If the administrator allows a private HTTP media server, the local network carries the password in clear text during sign-in. The server discards Jellyfin and Emby passwords after exchanging them for access tokens. The administrator can reveal a stored token after reauthentication. Use dedicated accounts with the required library permissions and revoke sessions at the provider when replacing them.

Treat Plex link codes and selection tickets as private. Confirm the selected host before saving. Keep request bodies, authorization headers and URL queries out of proxy logs. OMDb and TorBox require keys in some outgoing query strings. Metadata lookups share the selected title ID with enabled providers and devices may contact public artwork hosts.

### Stalker / MAG registration

Use a registration the operator explicitly authorizes for Nuvora Server when adding a Stalker connection through the Dashboard. The server encrypts the endpoint and registered MAC with the media key. Only the configured portal API receives registration cookies and session bearers. Playback devices receive a temporary relay URL. The administrator can reveal the registration with password confirmation. Encrypted backups include it only when reusable credentials are selected.

For device imports, use only provider-authorized registrations for the current Android device. The device saves the endpoint, MAC, category and random source scope with AES-GCM after import. For these imports only Android contacts the provider with the MAC and bearer. Connected imports share titles, groups, guide IDs and scoped channel references. Treat channel metadata as readable by the server.

Portal sessions, commands and resolved playback URLs are transient. Playback links can still include secrets visible to the player and media host. Keep provider requests, responses, cookies and resolved links out of logs and screenshots. Signing out leaves the encrypted registration available when the same account returns.

### TV guides

Use trusted XMLTV files and direct HTTPS links. Android does not persist the guide URL. Connected imports upload normalized channel IDs, programme times, titles and descriptions for matching on the server. Keep private information out of those fields. They are stored unencrypted and may be present in backups. Removing a playlist deletes its active guide data.

## Recordings

Recording is a viewer choice. Anyone who can watch a supported live channel can capture it on their device. Treat Watch access and sharing of Direct credentials accordingly. The connected app applies normal profile, source and stream limits.

The Android app checks the same profile, media ID and current channel access for saved playback. Sign-out hides connected recordings and stops pending work. It leaves the recording files in app-private, backup-excluded storage. Delete them before removing a channel or relinquishing a device. Clearing app data removes all local libraries, recordings and credentials.

The saved segments themselves are unencrypted. They rely on Android app isolation and device protection. Root access or a compromised device can expose them, along with programme titles and timing information. The local manifests and job metadata omit provider addresses, keys and credentials. Only the device fetches the channel and its same-origin segments.

## Personal media server connections

Verify the displayed origin before submitting credentials. Nearby server replies are unauthenticated. Android uses the password for sign-in and stores a provider access token, account label, server origin and identifiers under a separate Keystore key. Plex linking contacts Plex to obtain a server token. Do not share link codes, server tokens or login screens. Use a personal provider account with only the intended libraries.

Saved connections remain on this Android user after leaving the library or signing out. Anyone who can open the same local library or sign in to that Nuvora account on the device can use those connections. Remove a connection to forget it locally. Revoke access on the provider to invalidate existing grants. The provider controls media access. Nuvora Server receives the origin during connected reservation and can stop a Nuvora player, but cannot revoke a provider token or control other applications. Protect reverse proxy logs from authentication headers and media query strings.

## Nuvora Addons

Install only trusted addons and use authorized streams. Personal installations make direct requests. Enabled addons that match a resource can receive title and episode identifiers even when a different addon supplied the catalog. Global Search sends search text to enabled searchable movie and series catalogs. When playback opens, Android automatically requests subtitle lists from matching enabled addons, even when automatic display is off. Disable Subtitles in the addon import settings to stop these requests. Requests can include the selected filename, byte count and video hash supplied by the stream provider. Review these settings before sharing an addon. Direct media and subtitle hosts receive the device address. Full proxy uses the server address.

Addon media requests accept User-Agent, Referer, Origin and Accept-Language overrides on the selected media origin. Supported response hints include video, HLS and DASH content types. Unsafe header requests are unavailable. Profile controls on Direct connections govern app behavior. Anyone with an exposed URL can make independent requests to that provider. Only connect to an administrator you trust.

A selected addon stream may redirect to a delivery host. That host receives the media request and sees your network address. Android checks each redirect and requires HTTPS for a new delivery host, follows at most four hops and sends no application account headers. This exception applies only to addon media. Manifests, subtitle downloads, addon resources and authenticated media server requests still reject redirects.

Configured manifest paths may contain credentials. Keep them out of screenshots, logs and support reports. Android masks entry, encrypts the saved URL and manifest under a library-bound Keystore key, and keeps playback links and subtitle bytes in memory. Resume positions are in private preferences under hashed identifiers. They survive removal and sign-out until cleared. Remove the installation to forget its configuration. Revoke exposed tokens at the provider.

Managed addons use the same assignment, visibility and proxy controls as other server connections. Assigning a connection to everyone includes future profiles. Anyone with Watch access to an enabled profile can use its connections. Only approve direct exposure when every affected playback device is trusted. The server checks reported HTTP or HTTPS origins and capacity for personal addon playback. It cannot revoke access to an external provider outside Nuvora.

## Debrid accounts

Use only authorized account files. Android contacts the provider directly and encrypts the account registry with a dedicated Keystore key. The Nuvora Server origin, username and Nuvora account ID determine the connected library scope. The Android app checks the debrid identity in memory and retains a one-way binding for account verification. It omits raw debrid IDs and usernames from account records and labels. The local library has its own scope. Anyone with access to the same library on the same Android user can use its linked accounts. Signing out hides connected accounts. Remove a connection before sharing the device. Revoke the grant or rotate the key at the provider if it was exposed.

Treat API keys, approval codes and download links as secrets. Android requests screen protection while linking. TorBox requires the API key in the HTTPS query when generating a link. Protect provider and debugging logs. Media requests use the resulting URL without provider authentication headers. The hosting service can see the device address and any credentials embedded in that URL.

Connected playback sends Nuvora Server the media origin for capacity accounting. Playback requests omit file paths and provider credentials. The provider checks access on each new resolution. Revoking a grant might leave an already issued link usable until it expires. Device resume positions use hashed identifiers in app-private storage. Removing the account clears those positions.

## Media folders

Grant read access to the smallest folder you need. Android grants belong to the installed app. Removing the last library reference releases the saved tree grant. Another library on this installation may still have its own entry for that folder. Leaving a library or signing out hides its index and saved accounts. Anyone with access to that library on this Android user can use them again.

The index encrypts file names, paths, network credentials and tree URIs with keys protected by Android Keystore. Private storage also contains digests, folder relationships, item counts and resume positions. A disconnected or revoked source can still show previously indexed titles. Remove the folder to forget them. The file itself requires access at playback. An already open handle or buffered data may remain usable temporarily after a network permission change.

Use a dedicated read-only account. SMB signing protects message integrity. It does not ensure confidentiality. Use a trusted network or VPN. WebDAV sends Basic credentials to the configured origin. Use HTTPS to protect them. Never enter passwords in folder addresses. Rotate credentials at the provider if exposed. Nuvora Server receives the WebDAV origin for connection accounting. Local, USB and SMB starts reserve a session slot without identifying the folder. The server never reads the files. Optional provider transfer stores network credentials in an encrypted vault.

## Unified library and video metadata

Android separates local and connected library scopes and wraps an independent AES key for each with Android Keystore. It authenticates and encrypts the version payloads, corrections, provider settings, descriptions and artwork. SQLite retains index information such as source kind, owner reference, resolution, hashes and row counts. Removing a source can leave corrections and cached details on this device. Reset **Metadata providers** to clear credentials and cached details.

Opt-in metadata lookup sends an ID or normalized title and year to the selected service. Artwork downloads use permitted HTTPS hosts without the lookup credentials. Redirects are rejected. Use a trusted licensed IMDb gateway and a dedicated token. Changing its origin requires entering the token again. Never enter upstream cloud signing keys. Connected users still need normal account and playback authorization to open a version.

Discover stores collection names and saved title identifiers (title, match, year and episode coordinates) as encrypted records under the library key. Removing a source or resetting metadata credentials leaves these selections intact. Remove them separately if needed. The index exposes kind, release year, season and episode numbers, opaque references, list membership and insertion order. Search uses per-library keyed word digests. Equality and frequency within a library remain visible.

Opening a chart sends the selected chart and locale to TMDB. Recommendations use local selections only. The trailer action opens a fixed YouTube HTTPS address with a validated video ID in another app. That app receives no Nuvora session, playback grant or metadata credentials. Its own sign-in, privacy and playback rules apply.

## Account sync and encrypted backups

Ordinary sync exposes setting values, provider descriptions and origins, saved title metadata, progress and identifiers to the account server. The optional credential vault is encrypted on Android using the transfer passphrase. The server stores its ciphertext. Private playlist media already hosted by the server retain their existing server-side protection. Connected users cannot export configuration through the backup API or by entering Offline mode.

Use distinct passphrases for transfer and backups. Dashboard archive creation and restore send the backup passphrase to Nuvora Server over HTTPS. Exclude request bodies from application and proxy logs. Server schedules retain wrapped key material under the server media key. Android uses a dedicated Keystore key to wrap the Offline schedule key. Treat the server media key, private backup files and authorized devices as sensitive. See [recovery instructions](docs/backups.md).

## Client updates

Version headers and device reports are self-declarations. Authentication, permissions and session expiry remain mandatory. The administrator can send a reminder to an eligible session. A reminder carries no download address or installation command.

Official Android builds contact GitHub directly for the public signed release list and requested APK. GitHub receives the device network address. These requests use an independent HTTPS client without Nuvora cookies, household identifiers or provider credentials. The app verifies the catalog against a bundled public key, rejects older cached revisions, limits release URLs and redirects, checks size and SHA-256, and matches the package, version, higher build and installed signing certificate before requesting Android confirmation. A first installation has no previously observed catalog revision. Cached metadata cannot prove that a newer release has been published.

Keep the catalog signing key separate from the Android keystore. Protect the updates branch and signing environments. If the catalog key is lost or compromised, stop promotion and distribute a reviewed replacement APK with a new public key using the trusted Android signing identity. Existing installations need a manual upgrade in that case. See the [release runbook](docs/release.md).
