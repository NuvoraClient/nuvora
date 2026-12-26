# Changelog

## [0.2.0-beta.3](docs/beta.md)

### Android playback and navigation

- Catalog Play and Resume follow profile source priority. Higher-ranked sources get up to three seconds before the best available version starts. Choose Show sources to take over. Play next retains same-release matching.
- Android live TV and Multiview now try MPEG-TS first on Automatic across all buffer settings. Saved channel choices still take priority.
- Android TV, phones and tablets use larger title artwork, more distinct focus and progress indicators, and new layouts for pairing, search, settings, the guide and player controls.
- Android keeps the current backdrop while the next title loads. Full-width Search results are back. Descriptions no longer take focus, and Episodes appears above the season tabs.
- Home keeps the backdrop and description in place when you move from Resume to the same title in Continue watching or Next up. The Play button follows the selected episode.
- Fixed a Home screen flicker after quickly leaving Resume. Android stops looking up further Xtream matches when the picker closes and preserves focus as pending episode imports finish.
- Android keeps Home focus on the selected card during rapid directional navigation.
- The new `npm run test:tv -- priority` check exercises ranked Play, Resume across sources and Show sources on Android TV with synthetic providers.

### Schedules and account tools

- Set recurring refreshes and backups by hour, local time and weekday on Android and the Dashboard. Existing intervals remain available. Update Nuvora Server through migration 50 before configuring clock schedules.
- The Dashboard guides first-time administrators through connections, profile access and pairing. Web account tools include profile tiles and PIN cancellation.
- The Dashboard separates addon features from catalogs and gives Import content, Refresh schedule and Stream limit their own controls. Web profiles no longer show playlist upload.

### Performance and reliability

- Android keeps neighbouring posters available during D-pad movement and cancels superseded artwork. It reuses source rows and subtitle cues, limits simultaneous provider work and skips redundant listing reads when no guide is present.
- Android releases dismissed pickers and superseded Direct catalog connections sooner. Home reuses poster cards as you scroll and fetches watchlist details in small parallel groups.
- Android writes library rows incrementally into the encrypted backup payload and checks its size as it goes. The archive format and size limit are unchanged.
- Nuvora Server stages cloud files as pages arrive. The account page loads the Dashboard on demand. Production builds include Brotli and gzip assets and allow repeat visits to reuse versioned scripts and styles.
- Nuvora Server streams encrypted backup exports and Stalker channel imports. Connected devices share a single session check per sync notification. Restoring a profile clears its obsolete sync receipts.
- The Dashboard uploads each local restore file once. Nuvora Server verifies encrypted archives before staging large tables in batches and applies matching activity updates together.
- Nuvora Server logs request IDs, route templates, timings and sanitized error details. Set `NUVORA_SLOW_QUERY_MS` to adjust the 250 ms database warning threshold.
- PostgreSQL uses new indexes for source lookup and Live TV browsing. Allow time for indexing on first startup. See [upgrade notes](docs/deployment.md#upgrading-large-libraries).
- Android and Nuvora Server support sync version 4. Upgraded installations retain the last batch per writer for safe retries. Older clients remain compatible. Upgrade the server first.

## [0.2.0-beta.2](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.2) · 2026-12-24

### Playback and progress

- Matched sources share progress per movie or episode. Continue watching shows one card per movie or series with the original artwork. Next up finds the next unwatched episode, including across seasons.
- Hold Select on an episode, season tab or movie poster to change watched status. Completed videos lose their progress bar.
- Choose how to skip recaps, intros, credits and previews. Android reads named chapters and TheIntroDB markers. A single press of Select activates Skip or Play next while the controls are hidden. The player shows one prompt at a time and keeps scenes after the credits reachable.
- Play next and autoplay remember your selected release for the next catalog episode. Android checks the selected source before showing the picker. Changes to file size, bitrate and seeder counts no longer prevent a match. Select **Show sources** to choose manually.
- Connected playback keeps the buffer during a pause. Idle players release capacity on the updated server.
- Audio, subtitles and video scroll independently on wide screens. Android loads addon subtitles at playback start, groups tracks by language and can select a matching addon track automatically.

### Sources and addons

- Choose a metadata provider and reorder playback sources per profile. The picker preserves provider order and shows compatible stream addons. Subtitle-only addons remain available in Tracks.
- The picker limits lookups to the requested media kind, skips full playlist counts and displays results in batches. Longer details wrap, more results fit on screen and Down from a source tab starts at the first result as providers load.
- Source cards retain track details across tab changes and support additional Xtream response formats. Playlist labels show the group. Media server cards omit routing modes. Android checks the server for managed Xtream episodes after a playlist refresh.
- Choose which Stremio addon features and catalogs to import. Browse enabled catalogs on Home, in Movies and Series, or through the assigned addon browser. Android supports addon metadata, stream hints, in-player subtitles and paged channel lists and schedules.
- Search covers movies and series. Live TV includes addon channels, optional M3U playlists and compatible schedules. Search channels and programmes there, including channels without guide data.

### Android navigation

- **Who’s watching?** uses illustrated avatars, lock badges and a TV focus ring. Refresh and exit actions move to the header. Offline mode has an Add profile tile.
- Android TV scrolls smoothly, keeps row headings visible and restores grid positions. Movies, Series and Search display six posters per row. The sidebar overlays content. Season and source tabs switch on horizontal focus and retain selection when moving vertically.
- Background Home updates preserve the open source picker and episode focus. Settings and cards have more space, and icon actions show labels on focus or hover.
- Search, PIN prompts and dedicated text fields open the keyboard automatically. Next moves through forms. Playlist search keeps the cursor in place and the Live TV group filter no longer submits a programme search.

### Dashboard and Nuvora Server

- Dashboard manages all 84 portable Android preferences through profiles, server defaults, locks and reusable templates. Connected devices share metadata provider selection, source order and individual playback segment settings.
- Administrators can limit assigned addon features and catalogs. Each profile can hide additional imports.
- Update Nuvora Server before Android. Migrations 44–46 add series identifiers, paused playback state and addon preferences. Existing disabled addon assignments stay disabled. See the [beta 1 upgrade steps](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/beta.md#upgrade-from-beta-1).
- Server images build the SQLite library required by Node.js without the FTS5 search extension affected by CVE-2026-154739 and CVE-2026-154740. The image check verifies that FTS5 is unavailable.
- Release publication retries individual GHCR uploads when the registry reports a missing blob. Permission failures and duplicate versions remain visible.

## [0.2.0-beta.1](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.1) · 2026-12-22

- Published the first public beta with a signed universal Android APK, Nuvora Server images for Linux amd64 and arm64, Compose files and checksums. See the [installation guide](docs/beta.md) and [publication record](PROGRESS.md#2026-12-22--beta-1-publication).

- Fixed release signing and APK verification on runners where `sdkmanager` is missing from PATH.

- Verified both native server images and the SHIELD regression, family and upgrade suites on `687bcf6`. The [candidate report](PROGRESS.md#2026-12-22--beta-1-candidate-report) records retries and the earlier two-hour stability run accepted for this build.

- Switched the server runtime to Alpine with Node.js 24 and OpenJDK 17. npm stays in the build stage. AMD64 and ARM64 scans now report independently and retain package details when findings block release.

- Removed Apple simulator CI while Apple development is deferred.

- Fixed Android verification and beta builds requesting the obsolete SDK package `tools`.

- Combined preparation and publication into one manual Release workflow on `main`. It reuses CI, checks the APK and both native images, signs automatically and waits for one approval before creating the tag and publishing. Added public download checks. Existing maintainers need to [update GitHub environments and tag rules](docs/release.md#maintainer-setup) once.

- Removed the web library. Administrators open Connections at setup and Users on later sign-ins. Members keep profile tools, device pairing and authorized M3U uploads. Empty Connections now reads “No connections yet.”
- Added Android TV and Dashboard screenshots and a feature overview to the README.
- Android explains Offline mode and offers source settings to people with permission when a title has no matches.
- Regular Android members can stay signed in for 30 days when signing in or pairing. Devices shows the expiry. Administrator and browser sessions keep the 12-hour limit. Added per-account and per-profile attempt limits.
- Added a profile performance setting, bounded artwork cache and faster broad TV guide search. Added keyboard access to Dashboard content and improved Android Settings focus and sizing.
- On Android TV, closing Tracks or Playback options restores focus to the button that opened the menu, even if the movie controls timed out. Fixed intermittent missing MPEG-TS bitrate readings.
- Added a local, opt-in diagnostics export and license information under About Nuvora.
- Released the source under the MIT license and gave the signed Android app a separate application ID so it can run alongside the development build.

- Fixed an Android sign-in message after a device is revoked while the player is in the background. Returning to the player now explains that the session expired or was revoked.

- Android movie and episode source cards show separate video and audio details from Jellyfin, Emby, Plex and Xtream metadata. Missing details stay hidden. The picker never probes a stream.

- Removed the empty generic Playlist tab from the Android source picker. Matching playlists get named tabs. Cards show available provider, route, duration and group details. Direct media servers can offer separate playable versions.
- Removed media servers, downloads and network shares from Android Live TV playlist settings and Dashboard guide choices. Playlist reordering preserves other libraries.

- Jellyfin and Emby libraries can match episodes missing TVDB IDs using the series ID, season and episode. Refresh the library after upgrading. Android combines duplicate Continue Watching cards for the same IMDb movie.
- Guide previews can use a matching poster from the profile, then the channel logo or a local badge. Server migration 43 indexes poster lookups.
- Managed addon playback recognizes extensionless HLS and DASH manifests and supports separate public HTTPS delivery hosts. The picker prioritizes web-ready options and explains recognized IP blocks.

- Fixed missing Jellyfin and Emby sources in the Android movie and episode picker. Refresh server-indexed libraries to import available IMDb, TMDB movie and TVDB episode IDs.
- Fixed false Xtream connection failures when a provider supports the player API but disables playlist exports. The Dashboard now distinguishes account, HTTP and network errors without displaying private request details. Large Xtream catalogs stream in batches up to 512 MiB per response. Bulk playlist imports refresh database statistics before applying group selections.
- Managed guides accept the standard XMLTV declaration and additional timestamp formats. Guide failures keep the last successful playlist refresh time.

- Android keeps form inputs available after rejected sign-ins, PINs, provider submissions and edits. Android and the Dashboard warn about HTTP sign-in and provider connections. Compose keeps localhost:8787 available when an additional host address is configured.

- Renamed API proxy to Server-managed in connection settings. Server-managed keeps browsing on Nuvora Server and streams video straight from the provider.
- Expanded Android recording and timeshift to clear MPEG-TS, HLS master playlists, fragmented MP4 and compatible DASH. Added a profile quality preference and support for alternate audio and HLS WebVTT tracks.

- Removed recording permissions and playlist opt-in tags. Anyone with Watch access can record or use timeshift on supported channels. Added Android Direct recording and scheduling. Upgrade connected installations through migration 42.

- Added Direct device catalogs with profile activity, selective Xtream imports and lazy episode loading. Updated Dashboard source choices, recovery and playback renewal handling.

- Added signed SMB 2/3 folder indexing and seeking through Full proxy.

- Added one provider download per shared refresh, per-profile group ordering, artwork relay, and opt-in outbound media server progress for profile-only sources.

- Added visual profile settings and synchronized recording limits. Connected layouts follow the profile.

- Added reviewed profile creation and grant mapping during server restore. Preserve matching managed activity after removing a connection.

- Added optional profile creation and existing profile assignment when creating a login. Users without access can retry the profile picker.

- Added separate user and profile deletion with confirmation, session revocation and retained audit events. Deleting a login keeps every profile.
- Added shared connections for all current and future profiles with independent visibility. Server migration 37 removes addon host rules. Use Connections to share a configured addon.
- Added deletion of saved backups in the Dashboard and Android Offline mode. Android also supports removing an unlocked Offline profile and detaching its backup folder.

- Added Jellyfin and Emby password sign-in, Plex approval and server selection, and advanced token setup to managed connections.
- Added managed AllDebrid, Premiumize and TorBox downloads plus TheTVDB, licensed IMDb gateways, OMDb and Fanart.tv metadata.
- Android now groups profile connections by provider, offers a server metadata shortcut and supports OMDb for local lookups.

- Dashboard Connections now groups providers and shows their own address, credential, network and schedule controls. Connection tests use provider-specific resources.
- Added server-managed Stalker Portal (MAG) live TV with registration checks, profile assignments, optional XMLTV and fresh playback links through Full proxy. Android device imports remain separate.

- Moved profile controls into Profiles and made Synchronization a device status view. Migration 36 preserves existing recording permissions on each profile grant. The Users page manages sign-ins and devices.
- Removed appearance groups and theme templates from the Dashboard. Added a visible Delete action for each settings template and renamed Addons to Addon policy.
- Gave Backups and Audit log dedicated pages. Added restore from saved files, schedule summaries, dated searchable events and a web preview notice.

- Reorganized the Dashboard into searchable Users, Profiles and Connections pages. Added profile access and settings tabs, provider-specific forms, routing guidance and a warning before removing assignments.

- Added shared and Offline profiles, optional PINs, profile settings and grants, Dashboard support tools and searchable Android Settings categories.
- Added encrypted server-managed connections, explicit credential exposure controls, scheduled provider indexing and playback relay support. See [family setup](docs/family.md) for adapter coverage.

- Android movie posters and details now show playback progress. Completed movies keep a full bar after leaving Continue Watching.

- Android now supports editable Home rows and navigation shortcuts, custom themes, programme artwork previews and per-screen remote controls. Connected devices now share the selected profile’s layout.
- Dashboard administrators can apply saved settings templates once, lock settings and manage inherited defaults. Upgrade Nuvora Server through migration 33 for customization sync.
- Restoring a server library updates saved guide shortcuts and startup channel references to use the restored IDs.

- The live TV info card shows the playlist and group. On Android TV, the card opens with **Pause** focused. Opening or switching channels goes straight to the player, where “Opening stream…” appears until playback starts.
- A failed save to Recent channels in Offline mode no longer interrupts live playback.

- **Choose backup stream** can now browse other playlists, groups and favorites. A saved backup can take over from a different playlist if the primary channel fails.

- Android player info cards show the color format beside the codec for movies, episodes and live TV.

- Android playback statistics separate stream type, container, video codec and video format. Dolby Vision and HDR10+ profiles appear when reported. Network speed and HDR capability labels distinguish them from the playing video.
- Playback options on TV open without dimming the picture or animating the window.

- Android Offline mode can create, schedule and restore encrypted backups. Private links and provider credentials are opt-in.
- Connected devices can transfer eligible credentials with a separate passphrase, coordinate playlist and guide refreshes, sync episode progress and recover pending edits after connection loss.

- Dashboard administrators can schedule encrypted backups, export individual accounts and preview a transactional restore.

- Nuvora Connect now synchronizes Android playback defaults, row and tab order, saved titles and catalog resume cards. Dashboard administrators can enforce playback preferences and check device activity.

- Android plays clear MPEG-DASH and lets viewers switch between available MPEG-TS, HLS and DASH streams. The player remembers each channel’s selection on the device.
- The guide, mini guide and Multiview return to the selected group when reopened, including groups beyond the first page.

- Android playback statistics show the active stream type and bitrate. Continuous MPEG-TS channels now show a bitrate estimate in the live controls and statistics while the connection stays open.

- Automatic live playback in Offline mode can use continuous MPEG-TS on supported Xtream subscriptions and fall back to the saved HLS channel.
- Android Live TV now keeps more video in reserve on rolling HLS channels to reduce freezes when segments arrive late. Failed segment requests can retry without waiting for a long error response to finish. Quick start keeps the lower-delay tuning behavior.

- Android Offline mode skips rebuilding identical named playlists and TV guides after the first successful import. Changed guides retain matching listings. Playlist metadata and guide search indexing now use batch writes.

- Android shows per-episode progress below thumbnails on series pages and in the player. Update Nuvora Server for saved progress on connected playlist episodes.

- Added separate streaming addon tabs, in-memory catalog caching, Continue watching progress bars and a Home row that updates when you save a title.
- Held D-pad keys cross guide pages. Returning to Android checks overdue playlist and guide schedules. Playlist settings explain the two file import choices.
- Combined movie controls and the scrubber in one panel, added horizontal episode cards and protected audio when changing speed. Selected addon streams can follow permitted HTTPS redirects. Stalled live streams use bounded reconnection.

- Android now puts Continue watching first, links episode cards to series details and groups playable matches by source. Debrid profiles omit account IDs and usernames.
- Added compact bottom controls, stream and track details, episode selection and decoded audio for speed changes. Live TV includes programme details and playlist and group selection in the mini guide and Multiview.
- Batched playlist writes, reduced work during group edits and deletion, added independent 1–24 hour refresh intervals and kept provider errors in the setup form. Update Nuvora Server for filtered channel counts and connected episode lists.

- Added Android loading placeholders, search after typing, group filters, sidebar focus restoration and horizontal season and episode rows. Season 0 is hidden from the public catalog.
- Watch now shows individual source checks and playable matches immediately, with a 15-second deadline. Update Nuvora Server for connected group and version filters.
- Optimized standalone playlist import and episode updates. Discovered guides load in the background and retain retry schedules after an initial network error.
- Added a live playback card, D-pad and swipe channel switching and Back to hide playback controls.

- Fixed Home posters and backdrops on Android. Browsing opens the metadata catalog and lists load more on scroll. Removed the library tab, library filter and login link player. Added a gear icon and renamed standalone access to Offline mode.
- Live TV and group settings follow playlist order. Connected mode needs Nuvora Server migration 31. Offline mode upgrades to SQLite 19. Refresh existing playlists once to capture provider order.

- Added catalog browsing on Android phones, tablets and TV with key-free Cinemeta, Series, watchlists, on-demand indexing and source selection and a Settings menu. TMDB remains optional.
- Added whole-playlist imports with content choices, reversible group visibility and lazy Xtream episodes. Update Nuvora Server for migration 30. Standalone Android upgrades to schema 18 and the device index to schema 3.
- Live TV opens the guide with a playlist sidebar and automatic artwork. Supported imports can discover XMLTV. Current programmes tune fullscreen. Playback controls hide over the picture and statistics identify Dolby Vision when signalled.

- Added Android Discover in both library modes with show and season navigation, movie and episode details, cast, crew, artwork and external trailer links. Added TMDB charts, local recommendations, advanced search, watchlists and named collections. The device upgrades its unified index to version 2. Update Nuvora Server for playlist series identifiers and refresh Discover. No server migration is needed.

- Added Android Unified library with movie and episode matching, version selection, manual corrections and encrypted on-demand metadata and artwork caching. Refresh combines playlists, folders and media servers. Cloud and addon videos can be linked individually. Connected refresh requires the updated Nuvora Server without a migration. Live metadata verification remains open.

- Added Android Media folders for device storage, USB, signed SMB and HTTPS WebDAV. Both libraries support cancellable scans, browsing, playback and on-device resume after rescans. Update Nuvora Server for local, USB and SMB playback in connected mode. No migration is needed.

- Added Android debrid accounts for Real-Debrid, AllDebrid, Premiumize and TorBox. Both libraries support account checks, subscription details, cloud browsing by priority, HTTPS playback and device resume. Connected playback uses existing server reservations. Production account checks remain open.

- Added Nuvora Addons on Android with encrypted HTTPS installations, priority, catalog filtering, metadata, episode and stream selection, subtitles and local resume. Nuvora Dashboard manages required, allowed and blocked hosts. Connected mode requires Nuvora Server migration 29.

- Added personal Jellyfin, Plex and Emby connections on Android, with discovery, library browsing, direct video, server-transcoded HLS and provider resume. Connected playback shares Nuvora Server limits. No migration is needed.

- Added Android live pause and rewind, instant and scheduled recordings, TV guide bookings, storage controls and playback of saved video. Recording requires an authorized HLS channel. Server migration 28 adds an audited Dashboard permission for members. Standalone Android upgrades to SQLite 17.

- Established the Nuvora architecture, contributor workflow and ten-phase roadmap.
- Added the M3U parser, standalone mpv player and SQLite recent-file history.
- Added the Nuvora Server API, PostgreSQL migrations, roles, encrypted playlist addresses and versioned playback state.
- Added the browser player, Nuvora Dashboard, account setup, accessible library filters and cross-client resume.
- Added a PostgreSQL Compose deployment, Android Media3 player and SwiftUI AVPlayer targets.
- Added Nuvora Connect single-use codes and device session management.
- Added offline addon inspection, upgrade tests and a 100,000-channel database benchmark. Refreshing query statistics improved first searches after bulk imports.
- Added dark, light and OLED preferences with audited per-user theme locks, server-side enforcement and automatic restoration on unlock.
- Added the Kotlin HTTPS client, encrypted session storage and an Android contract test against Nuvora Server.
- Connected Android phone and TV screens to pairing, library search, favorites, managed themes and revision-aware playback progress.
- Added streamed Android M3U uploads with permission checks, destination confirmation and cancellation.
- Added audited Dashboard password resets for regular users with administrator verification and device sign-out.
- Added local owner password recovery with hidden terminal prompts, owner session revocation and an audit event.
- Added rotating device sessions, replay revocation, cross-tab coordination and encrypted Android renewal. Existing sessions retain their original expiry.
- Added local ownership transfer with password verification, atomic role changes, session revocation and an audit record.
- Added a server default theme, browser and Android inheritance controls and a confirmed administrator reset for a member’s theme.
- Added Dashboard appearance groups and independent browser and Android device themes. Administrator locks and resets cover all devices.
- Added active member sessions and audited single-device revocation to the Dashboard.
- Added locally generated browser QR pairing with account preview, explicit confirmation and protection against replacing an active session.
- Added a paginated administrator audit log with readable actions, actors, targets and redaction of unknown event data.
- Added audited per-member device limits for login and pairing. Browser and Android show managed limits. Request bodies now require the documented JSON types.
- Added versioned appearance templates with searchable member selection, review and atomic updates in the Dashboard.
- Added administrator copying of account theme preferences with a stale-source check and per-recipient audit events.
- Added server-side account search, status filters, sorting and pagination to the Dashboard.
- Added an administrator overview with process and disk usage, database size, signed-in accounts, devices and library totals.
- Added concurrent playback limits, expiring player reservations and Dashboard activity counts. Connected clients must now use `POST /media/{id}/playback` to obtain stream URLs.
- Added per-device player counts and confirmed remote playback stops for members and administrators without exposing viewing details.
- Added Android phone and TV device lists with active player counts, confirmed remote stops and sign-out of other sessions.
- Fixed Android replay after a completed stream so seeking back requires a fresh playback reservation.
- Added pairing code status and cancellation. The browser hides inactive codes and shows the remaining time.
- Added one-time pairing codes and locally rendered QR links on Android phones and TVs with countdown, replacement and cancellation.
- Added account and server confirmation before manual pairing on Android and the web. Back leaves the code unused.
- Added session names on Android and the web with read-only Dashboard labels. Restored player counts and timestamps in narrow browser device lists.
- Fixed Android HTTP 415 errors when starting and releasing playback. TV startup keeps the keyboard closed and pairing confirmation now receives focus.
- Added an opt-in Android TV hardware test with disposable accounts, generated HTTPS video and session restoration after process restart.
- Added a private Home API with recently saved resume points, favorites and recent imports.
- Added connected Android Home with TV sidebar, phone tabs, search, featured playback and favorites.
- Added playlist runtimes and Android title details with resume, favorites and restart. A failed restart preserves saved progress.
- Added a standalone Android library with local M3U import, encrypted media URLs, search, favorites, themes, history controls and playback resume across restarts.
- Added named playlists to Nuvora Server with versioned controls, staged imports, atomic refresh and shared progress for matching media URLs.
- Added Android playlist management in both modes with encrypted HTTPS refresh links, named file imports, visibility controls and confirmed removal.
- Added playlist-scoped library queries with per-source labels and shared favorites and progress.
- Added Android Xtream Codes connection testing, category and season imports, encrypted refresh credentials and browsing within individual playlists.
- Added per-playlist XMLTV and gzip guide imports on Android and Nuvora Server, with live channel matching, current and next listings and programme details.
- Added live Stalker/MAG category imports and refresh on Android, with encrypted device registration, fresh playback links and server-enforced playback reservations.
- Added a multi-day Android TV guide with D-pad and touch navigation, favorite channels, programme details and selection restoration after live playback. SQLite and Nuvora Server load bounded channel and time windows.
- Added programme title search and channel group filtering to the Android guide in both modes. Search results open the matching channel and time. Server migration 15 and SQLite schema 4 index existing schedules.
- Added per-playlist channel guide corrections on Android and Nuvora Server. Select or enter an XMLTV ID, apply a signed offset, reset to automatic matching or explicitly retain unmatched listings during import.
- Added device-local Android programme reminders, a guide bell for opening or cancelling saved listings and a schedule check before navigation in either library mode.
- Added optional Android background refresh for HTTPS playlists and XMLTV guides, separate intervals, encrypted guide links, manual guide refresh and per-source status.
- Added manual playlist ordering in standalone and connected Android with D-pad and touch controls, conflict detection and focus restoration. Server migration 17 and SQLite schema 6 preserve existing order on upgrade.
- Added personal channel groups in the Android guide with immediate membership updates, rename and removal, filtered programme search and conflict handling. Connected mode uses server migration 18 and standalone mode uses SQLite schema 7.
- Added personal names and numbers for live channels on Android. The guide, library, Home and search show saved labels. Reset restores provider defaults. Connected mode requires server migration 19 and standalone libraries upgrade to SQLite schema 8.
- Added hiding and restoring live channels and provider groups in the Android guide. Home, Library, favorites and searches respect the same choices. Connected mode requires server migration 20. Standalone libraries upgrade to SQLite schema 9.
- Added manual live channel ordering in the Android guide and Live TV. Moves survive playlist refresh and support filtered destinations and conflict detection. Connected mode requires server migration 21. Standalone libraries upgrade to SQLite schema 10.
- Added personal live channel logos from files, direct HTTPS links and provider artwork. Android previews, saves and removes thumbnails in both modes. Connected mode requires server migration 22. Standalone libraries upgrade to SQLite schema 11.
- Added CH +, CH − and Last during Android live playback in both modes. Switching follows guide filters and saved order, releases the previous playback slot and restores guide focus on exit.
- Added an Android mini guide for browsing current and next programmes during live playback. Both library modes support filtered channel selection, paging and Back without reopening the stream. Nuvora Server now supports compact guide reads with `nowNext=true`.
- Added numeric channel selection during Android live playback with remote keys and an on-screen keypad. Standalone and connected lookups use saved personal numbers and respect the current guide filters. Connected mode requires the updated Nuvora Server.
- Added Recent channels to Android Home and Library in both modes. Search or clear live history without losing favorites or resume points. Connected visits follow the signed-in account.
- Added an Info overlay for live TV on Android. Both modes show current and upcoming programmes and broadcast progress. Nuvora Server can return listings for one visible channel. No migration is needed.
- Android now refreshes the open TV guide while preserving the selected channel, time and filters. It reports missing stations and rechecks visibility before playback.
- Split Android TV hardware checks into selectable suites. Run `npm run test:tv` to list them or `npm run test:tv -- all` for a full regression.
- Added XMLTV programme artwork to Android guide details in both modes. Refresh existing guides to import images. Connected artwork uses server migration 24 and standalone libraries upgrade to SQLite schema 13.
- Added Xtream catch-up to the Android guide in both modes. Refresh live playlists to see eligible broadcasts. Replay rechecks expiry and playback limits. Connected libraries require server migration 25.
- Added Xtream radio browsing and refresh in both Android modes. The station player supports pause and retry. Refresh existing Xtream live playlists to recognize marked stations.
- Fixed Android timeouts publishing large playlists, discarded interrupted uploads and reduced unchanged media writes during refresh. Added an Xtream catalog benchmark and a focused Shield playback check.
- Added reviewed sign-out of other devices to connected Android. Nuvora Server rejects stale reviews. Signing out releases playback slots and invalidates unused pairing codes.
- Fixed Android holding a playback slot when switching away during startup. Added a focused Shield check for movie resume and remote sign-out while stopped or playing live TV.
- Added audio track and subtitle selection to the Android video player in both library modes. Choices follow the open video through pause and resume.
- Added Android playback defaults for audio and subtitle languages, forced subtitles and subtitles off. Each account and the local library keep separate choices on this device.
- Added Android subtitle size and style presets with a preview, Android caption defaults and reset for each library on the device.
- Android now opens movies and episodes with a user-selected UTF-8 SRT or WebVTT file. The file stays on the device for the current viewing.
- Added playback speed controls from 0.25× to 2× for Android movies and episodes. The open video retains its speed through pause and resume in both modes.
- Android now saves separate rewind and fast-forward intervals for movies and episodes. Connected playback resumes from the position selected while paused.
- Documented 14 [Android session goals](docs/goals.md) with reusable commands and verification steps.
- Added Android double-tap seeking with saved intervals for movies and episodes.
- Added Android audio and subtitle delays, aspect ratios, crop and zoom with per-library or account preferences and reset. Added chapter navigation and live playback, codec, network and buffer statistics.
- Added episode ordering, playback selection checks and shared watched status to Nuvora Server.
- Added previous and next episodes, cancellable autoplay with a saved delay, intro and credit skips, and watched status for Android movies and episodes. Refresh existing Xtream seasons to enable navigation. Connected Android requires server migration 26.
- Added two-channel multiview, a quick channel list, picture-in-picture on supported phones and tablets, and optional background audio for live TV and radio on Android. Live playback now offers buffer presets, automatic retry and a user-selected backup channel.
- Nuvora Server migration 27 enforces declared provider capacity across active sessions within an account. Refresh Xtream playlists or reimport [tagged lists](docs/providers.md#provider-connections) to apply the limits.
- Added Android display matching, video decoder preferences, decoder initialization fallback and audio passthrough controls. Playback statistics now show active output, advertised HDR formats and startup time. Movies and episodes need less buffered media to start.
