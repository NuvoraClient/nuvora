# Progress

[Resume here](#resume-here) for the current release and hardware checks. The dated entries below are chronological.

## 2026-12-16 · Foundation

Read the permanent specification and inspected the initial repository. Established the session protocol, architecture and acceptance gates.

Linux has Node 24, FFmpeg, mpv, Chrome and Android SDKs. Xcode, Apple hardware, Android virtual devices and KVM are unavailable here.

The standalone CLI and streaming M3U parser passed `npm run check` on Linux with Node 24.22.1. Four tests include headless mpv playback of generated WebM and SQLite persistence. The parser-only benchmark read 2.6 million synthetic entries in 3.752 s at 240,120 KiB peak process RSS. Database ingestion and device playback require separate measurements.

## Connected server

Eight server assertions and subtests passed against embedded PostgreSQL and a disposable PostgreSQL 18.7 Linux instance. Coverage includes migrations and reopen, session revocation, administrator permissions, batched import, pagination, encrypted URLs, favorites and stale progress rejection. The API has fixed-lifetime cookies. Refresh rotation, QR pairing, recovery and comprehensive settings remain open.

## Browser workflow

Section 31 passed locally with a temporary server, an administrator and two independent viewer profiles in headless Chrome. The test decoded generated HLS and WebM, resumed at eight seconds, changed playlist permissions and checked responsive views at 1280 and 375 pixels. Live classification used a synthetic HLS presentation. Real provider behavior, live-edge recovery and production load remain unverified.

## Platform and deployment checks

Built the Linux x86_64 image using Podman. Docker Compose with the Podman API and PostgreSQL 18.7 passed health, web serving, administrator setup and restart persistence. The Docker-format image passed its health check. A disposable pg_dump restore preserved the owner account. ARM64 and a full media restore are unverified.

The pinned Android wrapper built the debug APK and ran lint with zero errors and four version advisories (target SDK, Gradle, plugin and AndroidX Core). Device playback and TV navigation are untested. The Apple project YAML parses, but Swift compilation and playback need macOS. Remote CI has not run. See [platforms](docs/platforms.md).

## Nuvora Connect

API checks on both database engines verified pairing expiration, single-use redemption and owner-scoped revocation. Chrome paired the second profile and confirmed it lost access after revocation.

## Provider and performance checks

Verified a populated v1 upgrade and unknown-version rejection, offline manifest and catalog validation, source classification, clean npm install, build, local startup, graceful shutdown, Chrome workflow and both database benchmarks. See [measurements](docs/performance.md).

## Settings and current verification

All 18 tests in `npm run check` passed, with no skips. The eight server tests also passed on PostgreSQL 18.7. `npm run e2e` passed with a managed OLED theme, paired browser, device revocation and media resume. Both database adapters verified lock enforcement and preference restoration after unlock. Vite reports a lazy HLS chunk above 500 kB and client-only directives in Lucide. No browser runtime errors were observed.

## Android Connect transport

Apple work is deferred by user request. Keep the permanent platform scope intact and continue Android, desktop and server work independently.

The debug build and lint passed. Two JVM tests check address validation and the authenticated encryption format. A separate `npm run test:android` test used the actual server over temporary loopback TLS. It exercised pairing, login, 53 records over two pages, search, favorites, progress, stale-write rejection, themes, sign-out and remote revocation. The Android Keystore provider still needs device verification. All 18 repository tests and Chrome checks passed.

## Connected Android screens

Pair or sign in, browse, search, favorite and open HTTPS titles on phone and TV. The player checkpoints movies and episodes every five seconds and at pause or release. A stale write stops synchronization. Managed sessions revalidate every ten seconds in the foreground and on reopening. Network loss offers retry or explicit sign-out.

Nine JVM tests passed, including rendered phone and TV layouts, D-pad selection, dialog dismissal and revision handling. The separate HTTPS contract test verified the Android view model against a temporary server, including session restoration, an outage, retry and revocation. The debug APK built and lint reported zero errors, ten version advisories and two Kotlin style suggestions. All 18 repository tests and Chrome checks passed. Device decoding, real key storage, physical remotes and background transitions still need hardware.

## Android playlist import

The Android system picker supplies a single content URI. The client confirms the destination, rechecks permission before opening the file, streams in 64 KiB chunks and reports processed and skipped counts. Cancel takes effect between reads. Devices without a picker can use the browser.

The debug build and ten JVM tests passed. Lint had zero errors and ten version advisories. The separate HTTPS test confirmed denial before file access, rejected an HLS manifest and processed 53 titles with one skipped entry in a multi-chunk upload. Bounded copy and cancellation were tested in isolation. All 18 repository tests and Chrome checks passed. Check the real system picker and interruptions on hardware.

## Phase 2 · Member password reset

The Dashboard now requires administrator reauthentication to reset a regular user’s password. The reset clears device sessions and pending pairing codes, preserves the library and records an audit event. No migration was required.

All 19 repository tests passed. Nine server checks passed on disposable PostgreSQL 18.7 and the embedded engine, including a login interrupted between password verification and session creation. Chrome verified mismatch validation, reset, forced sign-in and library access with the replacement password. Reviewed 375 and 1280 pixel views. The Android HTTPS contract test passed against the updated server.

## Phase 2 · Local owner recovery

The operator command in [deployment](docs/deployment.md#recover-the-owner-password) resets only an existing active owner. It requires direct database access, rejects outdated schemas and never runs migrations. The password update, session revocation and audit event share one transaction.

All 20 repository tests passed, including the migration guard. Ten server checks passed on PostgreSQL 18.7 and the embedded engine. Recovery rejected mismatched entries and a member target. The owner’s encrypted media remained readable, the previous password, sessions and pending code failed, and a member session stayed active. An isolated pseudo-terminal check verified both prompts hide input in the compiled command. Chrome passed. A rebuilt Linux image passed owner setup, recovery via a one-off Compose container with piped input, restart, health and owner login on the Podman API. Remote CI has not run.

## Phase 2 · Session rotation

Migration 4 preserves legacy deadlines. New sign-ins receive 15-minute access and one-use refresh cookies with a 12-hour absolute deadline. Both database engines verified concurrent reuse, earlier-token replay, sign-out, expiry, revocation, stale account rejection and clean migration installs. The v1 upgrade fixture uses the embedded engine.

All 24 repository tests and 14 PostgreSQL 18.7 server checks passed. Chrome renewed two tabs once and repeated an authorized upload after access expiry. The Android debug build, ten JVM tests and separate HTTPS fixture passed, including rotation after reopening and a simulated storage failure. Lint had zero errors and ten version advisories. The embedded 100,000-channel benchmark completed in 3.026 s with 2.90 ms search p95. Hardware and remote CI remain unverified.

## Phase 2 · Ownership transfer

Local maintenance commands now share hidden password input. The transfer command verifies the outgoing owner, sets a fresh password for an active member and revokes both accounts’ sessions. Both libraries stay with their respective users.

All 25 repository tests, Chrome and 15 PostgreSQL server checks passed. Both engines verified rejection of a disabled target, wrong password and password reuse. A forced audit failure rolled back both roles and session changes. Compiled recovery and transfer commands passed a local pseudo-terminal test with hidden input.

## Phase 2 · Server theme defaults

Migration 5 preserves existing themes, including Dark. New users follow the server default. Users can return to inheritance in Android and the browser. The Dashboard distinguishes releasing a lock from removing the lock and preference together.

All 26 repository tests, 16 PostgreSQL 18.7 server checks and the Chrome workflow passed. Reviewed Dashboard and appearance at 1280 and 375 pixels. The debug APK, 11 JVM tests and separate Android HTTPS contract test passed. Lint reported ten version advisories and zero errors. Tested recovery, rotation, theme settings and ownership transfer in an isolated Linux Compose deployment through the Podman API. After restart, the incoming owner signed in with the expected inherited theme. The disposable containers and volume were removed.

## Phase 2 · Appearance groups and device preferences

Migration 6 supports one appearance group per member. The Dashboard manages groups and resets preferences. Browser and Android users can choose separate account and device themes under the administrator lock. Installation IDs are scoped to one server. Older sessions keep device choices only until sign-out.

All 27 repository tests and 17 PostgreSQL 18.7 server checks passed. Chrome verified different themes across two profiles, administrator enforcement and reset. Reviewed the group and device dialogs at 1280 and 375 pixels respectively. The debug APK, 12 JVM tests and separate Android HTTPS contract test passed. Lint reported ten version advisories and zero errors. Physical Android testing remains open.

## Phase 2 · Administrator device management

Dashboard now lists sessions for each regular member. Revoking a session also invalidates its refresh token and unredeemed code. Self-service and administrator views share the same list. Both support reload after a failed request.

All 28 repository tests, 18 PostgreSQL 18.7 server checks and Chrome passed. Verified denial for members and wrong account IDs, audit content, unaffected sessions and revocation. Chrome exercised retry, cancellation, confirmation, the empty list and sign-in after revocation at 375 pixels.

## Phase 2 · Browser QR pairing

Browser pairing now offers a locally generated QR code alongside manual entry. A signed-out browser previews the issuing account and asks for confirmation. Existing sessions stay intact.

All 28 repository tests, 18 PostgreSQL 18.7 server checks and the Android HTTPS contract test passed. Chrome decoded actual QR pixels, checked URL cleanup, cancellation, confirmation, replay and an already signed-in browser. Reviewed the 375-pixel confirmation screen. Physical phone camera handoff remains unverified.

## Phase 2 · Administrative history

The Dashboard audit log shows who changed an account, device or policy and when. Local recovery is labeled separately. The API filters unknown payloads and pages by event ID.

All 29 repository tests, 19 PostgreSQL 18.7 server checks and Chrome passed. Verified role enforcement after ownership transfer, redaction of malformed and unexpected fields, cursor stability during inserts, empty history and retry. Reviewed the log at 375 pixels.

## Phase 2 · Member device limits

Migration 7 leaves existing accounts unlimited. Administrators can set a positive session limit in a member’s Devices dialog. New logins and pairing serialize on the account row. A rejected redemption leaves its unexpired code available. Lowering a limit preserves existing sessions. Browser and Android show the policy. JSON validation prevents zero from being treated as an unlimited setting.

All 30 repository tests, 20 PostgreSQL 18.7 server checks and Chrome passed. Tested concurrent logins, simultaneous redemption, renewals, expiry, ownership transfer, policy enforcement and removal. Reviewed the 375-pixel member dialog. The Android debug APK, 12 JVM tests and separate HTTPS fixture passed, including denial and retry with the same code. Lint reported ten version advisories and zero errors. The synthetic 2.6-million-entry parser run took 4.394 seconds. Embedded import of 100,000 channels took 3.324 seconds with search p95 of 2.87 ms.

## Phase 2 · Appearance templates

Migration 8 stores reusable account preference and theme lock changes. The Dashboard supports creation, revision checks, editing, deletion, member search and bulk review. Applying a change keeps group membership and device choices. Each affected member has a separate audit event.

All 31 repository tests, 21 PostgreSQL 18.7 server checks, Chrome and the separate Android HTTPS contract test passed. Verified restart persistence, a forced audit failure rolling back two member changes, stale revision rejection and regular account denial. Chrome covered retry, search across selections, review at 375 pixels, locking and unlocking. Android verified enforcement and restoration on two sessions.

## Phase 2 · Copy member preferences

Administrators can copy a regular member’s saved theme preference to other members. The source is checked again on submission. Inheritance stays relative to the recipient. Locks, device choices and permissions are preserved.

All 32 repository tests, 22 PostgreSQL 18.7 server checks and Chrome passed. Verified direct role denials, invalid batches, preserved locks and device choices, null inheritance and audit history. Chrome changed the source in another session during review, verified rejection, reloaded and completed the copy.

## Phase 2 · Account directory

The Dashboard shows ten accounts at a time. It supports literal username search, status filters, creation and name order, retry and page recovery after changes. Template selection still spans all regular members.

All 33 repository tests and 23 PostgreSQL 18.7 server checks passed. Chrome checked a 15-account directory, retry, paging, sorting, editing a filtered member and template access across filters. Reviewed 375 and 1280 pixel views. Android debug build, lint and JVM tests passed.

## Phase 2 · Server overview

The administrator can open a resource and activity snapshot and refresh it manually. Aggregate counts omit identities and media details. An idle session counts as a device until revoked or expired. A failed refresh keeps the last successful reading visible with a warning.

All 35 repository tests, 25 PostgreSQL 18.7 server checks, Chrome and the Android HTTPS contract test passed. Verified role denial, expiry, disabled accounts, deduplicated media, shared concurrent reads and missing disk information. Chrome covered retry, refresh, dismissal and scrolling at 375 pixels. Reviewed the 1280 pixel view. Both stores returned the correct 100,000-channel benchmark totals in 251 ms including CPU sampling. Production load remains unverified.

## Phase 2 · Concurrent playback limits

Migration 9 adds audited per-member limits and expiring reservations bound to device sessions. Browser and Android players reserve a slot before receiving a private URL. Pausing, closing or ending playback releases it. The Dashboard counts active reservations independently of signed-in devices. Older connected clients require an upgrade. Provider URLs already revealed can remain valid.

All 37 repository tests, 27 PostgreSQL 18.7 server checks and Chrome passed. Verified concurrent starts, isolation, expiry, logout, disablement, policy changes, upgrade and ownership transfer. Chrome handed a slot between profiles, resumed after pause and stopped on forced expiry. Reviewed member controls at 375 pixels. The Android debug build, 12 JVM tests and separate HTTPS fixture passed, including denial, retry, expiry and active-session revocation. Lint reported ten warnings and zero errors. Media3 callbacks still need physical testing.

## Phase 2 · Remote playback controls

Browser users can inspect player counts and stop playback on a device while keeping its session. Administrators can do the same for regular members. The API checks the reviewed activity, rolls back stale selections and audits administrator actions.

All 38 repository tests, 28 PostgreSQL 18.7 server checks, Chrome and the Android HTTPS fixture passed. Tested multiple players, same-count replacement, permission denial, cancellation, stale selection, reload and stop. Chrome verified the player stopped at renewal and the session stayed connected.

## Phase 2 · Android device management

Android users can inspect connected devices and confirm a remote stop or sign-out. The device screen refreshes on a stale selection. It preserves the library filter on return and restores TV focus by session ID.

The debug APK and 14 JVM tests passed. Lint reported zero errors and ten dependency or toolchain warnings. The separate HTTPS test exercised stale replacement, refresh, successful stop, continued access, remote revocation and return to a filtered library. Reviewed rendered phone and TV layouts. Physical remote and device behavior remain unverified.

## Phase 2 · Android replay

Managed Android playback handles both play intent and actual playback changes after a reservation closes. Buffering keeps the current slot. End, pause and failure release it. Replay starts a new authorization once even if multiple callbacks arrive.

The debug APK and 16 JVM tests passed, including simulated pause and replay after seeking from the end. Lint reported ten warnings and zero errors. Verify actual Media3 callback ordering on hardware using [platforms](docs/platforms.md).

## Phase 2 · Pairing code controls

The issuer can check the remaining time or cancel a specific pending code. The browser displays a countdown, hides inactive codes and supports retry after failed cancellation. The device list remains available to revoke an existing sign-in.

All 39 repository tests, 29 PostgreSQL 18.7 server checks and Chrome passed. Tested same-account session isolation, stale cancellation, expiry, retry, redemption denial after cancellation and automatic removal after a successful scan.

## Phase 2 · Android pairing codes

Signed-in Android devices can issue, replace and cancel single-use codes. The QR image opens the existing browser confirmation flow. Back and backgrounding hide the code. Codes remain usable until cancellation, replacement, redemption, expiry or session revocation.

The debug APK and 18 JVM tests passed, including QR decoding on phone and TV layouts. The separate HTTPS fixture verified activity pause, no restoration, local timeout, server expiry, stale cancellation, replacement, denial at capacity, retry and single-use redemption. Reviewed synthetic renders and checked the packaged ZXing license. Physical scanning, app switching and screen capture restrictions remain unverified.

## Phase 2 · Manual pairing confirmation

The browser and Android now preview the account and server before redeeming a typed code. Back leaves the code unused. Android also dismisses a pending review on pause. The server checks the displayed username when the device confirms.

All 39 repository tests, Chrome, the debug APK, 19 Android JVM tests and the separate HTTPS fixture passed. Verified cancellation before redemption, retry with lowercase input, account mismatch, device limits and a stale confirmation. Reviewed phone and browser renders. Android lint reported ten warnings and zero errors.

## Phase 2 · Named devices

Members can name or clear their own active sessions in the browser and on Android. Migration 10 retains names across token rotation. Fresh sessions start unnamed. The Dashboard displays the chosen names alongside device numbers. The device dialog now shows player counts and timestamps at mobile widths.

All 40 repository tests, 30 PostgreSQL 18.7 checks, Chrome, the debug APK, 19 Android JVM tests and the separate HTTPS test passed. Verified migration of older sessions, isolation, invalid names, renewal, revocation, clearing names on another device and the administrator view. Reviewed mobile and Android renders. Android lint reported ten version warnings and zero errors.

## Android TV · NVIDIA SHIELD

Tested on a physical SHIELD running Android 11 (API 30). The first launch opened the keyboard over the sign-in options. TV startup now keeps it closed until selection. The pairing review takes D-pad focus. The device sent a form content type on empty POST and DELETE requests, causing HTTP 415 on playback start and leaving reservations after exit. Android now sends explicit JSON for non-upload writes.

The [hardware test](docs/platforms.md#android-tv-hardware-test) passed twice after the fixes. Media3 rendered synthetic H.264 HLS and MP4 video over HTTPS. The final run checked progress on resume with a new reservation under a one-player limit, focus restoration, zero leftover reservations, Keystore restoration after process restart, forced renewal, code creation and cancellation, and sign-out. The temporary app and port forward were removed. The installed regular debug APK matched the local build. Its final cold launch took 1,158 ms.

All 40 repository tests, 20 Android JVM tests, the separate HTTPS test and debug build passed. Android lint reported ten version warnings and zero errors. Remote CI has not run. D-pad events were automated. Audio, physical remote operation, phone camera handoff, the document picker, real live streams and background transitions remain open.

## Phase 3 · Android priority and Home API

Build the complete Android client first. Continue server, Dashboard and shared services. Preserve existing browser player, desktop and Apple clients and defer further client work on them. The permanent specification remains unchanged.

Migration 11 and the Home endpoint passed 41 repository tests and 31 PostgreSQL checks. Verified isolation, empty rows, limits, conflict rejection, reset, upgrade and ordering. One warmed in-process request on 100,000 channels took 2.1 ms.

## Phase 3 · Connected Android Home

Android Home now features an in-progress title or the latest import. Rows open title actions and the paged Library. Phone tabs, a TV sidebar, search, devices, account actions and the empty-library import flow use existing authenticated operations. Android requires the updated server. Standalone direct links remain separate.

The debug build, 22 JVM tests, HTTPS contract and physical Shield test passed. Verified the D-pad path to Library, playback, focus restoration and Continue watching after process restart. Reviewed synthetic phone and TV renders. Lint reported ten version warnings and zero errors. Physical phones and tablets remain unverified.

## Phase 3 · Android title details

Migration 12 stores optional M3U runtimes. Update the server and reimport existing playlists for runtime labels. Android details show the group, favorite action, saved position and available runtime. Restart checks for newer progress and waits for playback to begin before resetting the checkpoint.

All 42 repository tests, 31 PostgreSQL 18.7 checks, 22 Android JVM tests, the HTTPS contract and debug build passed. Lint reported ten version warnings and zero errors. Reviewed phone and TV renders. The HTTPS test covered a concurrent progress change. The Shield test verified that a movie returning HTTP 404 preserved the checkpoint and released its slot. Restoring the movie allowed restart and Back restored focus. The normal debug APK matched the installed SHA-256 and launched in 1,253 ms. The temporary app and port forward were removed.

## Phase 3 · Standalone Android library

Signed-out viewers can open a local library, choose an M3U file, browse, search and play HTTPS entries. The standalone library keeps favorites, history, resume points and its own appearance across app restarts. Clearing history requires confirmation and leaves favorites intact. Multiple imports currently merge by URL into one library. URLs are encrypted separately from the account session. See [local storage](SECURITY.md) for shared-device limitations.

The debug build, all 42 repository tests, 30 Android JVM tests and the separate HTTPS contract passed. Android lint reported ten version warnings and zero errors. Tested UTF-8 boundaries, cancellation, reimport, stale writes, address tampering, pagination, document selection and clear-history confirmation. One workstation Robolectric run imported 100,000 synthetic channels in 2,337 ms. Reading Home and searching for the final channel together took 1 ms. These timings exclude device rendering and physical storage on TV.

The physical Shield passed standalone playback, favorite and history persistence, resume after process restart and the existing connected workflow. No calls reached the account API in standalone mode. The test supplied synthetic file contents directly. The real picker still needs a manual check. The temporary app and forwarding rule were removed. The installed regular debug APK matched the local SHA-256 and launched in 1,190 ms.

## Phase 4 · Named playlists on the server

Migration 13, private staging and versioned playlist controls passed 43 repository tests and 32 PostgreSQL checks. Tests cover ownership, permissions, disabled playback, legacy migration, consumed uploads, shared progress, removal and competing edits. Android integration follows.

## Phase 4 · Android playlist management

Android supports named file and remote HTTPS sources, manual refresh, replacement, rename, enable, disable and removal locally and through server migration 13. Existing quick imports migrate to **Imported files**. Matching URLs keep progress and favorites. A saved playlist link stays encrypted on the importing device. Replacing the list elsewhere invalidates that link at the next listing. A valid import may skip unsupported entries. Accepted entries become the new membership on replacement.

All 43 repository tests, 32 PostgreSQL checks, 35 Android JVM tests and the separate Android HTTPS contract passed. Reviewed phone and TV renders. Verified legacy upgrades, malformed refresh rollback, masked input, cancellation of removal, shared URLs and a redirect rejection. The synthetic 100,000-channel quick import took 3,026 ms on the workstation. Android lint reported ten version warnings and zero errors.

The Shield fetched a synthetic HTTPS playlist in standalone mode and refreshed it from the encrypted link after process restart. Disabling and removing that list preserved the shared movie's favorite and resume point. Connected playback and session checks also passed. Verified cleanup, matching APK hashes and a 1,188 ms cold launch. The hardware test supplied file contents directly and used automated D-pad events.

## Phase 4 · Server playlist browsing

The library endpoint supports filtering by playlist ID, with each source's own metadata and the viewer's shared playback state. All 43 repository tests and 32 PostgreSQL checks passed. Verified disabled sources, other accounts, search, favorites, identical streams in different categories and cursors. No schema migration was needed.

## Phase 4 · Xtream Codes on Android

Standalone and connected Android now test an HTTPS provider account, browse paged catalogs and import a live or movie category or one season as a named playlist. The device saves the account and selection encrypted after import. Playback URLs still carry credentials, so connected use requires a trusted server and devices. **Browse titles** searches one enabled source. **Browse provider** and **Refresh** use credentials saved on the importing device.

All 44 repository tests, 32 PostgreSQL checks, 39 Android JVM tests and the separate HTTPS contract passed. The debug build passed lint with ten version warnings and zero errors. Reviewed phone and TV renders. Verified rejected and expired accounts, 51 movie categories, numeric season ordering, a malformed movie entry leaving the existing playlist intact, route-like credential values and playback links for live TV and episodes.

The Shield played a synthetic Xtream movie from the local library, returned to the playlist, refreshed it and removed it. The connected playback, pairing and restoration checks passed again. Verified cleanup, matching SHA-256 hashes for the regular debug APK and a 1,199 ms cold launch. No third-party provider, physical phone or tablet was used. Radio, catch-up, real provider compatibility and large Xtream datasets still need work.

## Phase 4 · XMLTV guide import and live listings

Android imports one XMLTV or gzip guide per playlist from a file or direct HTTPS URL. The client matches exact live provider IDs locally or sends normalized listings to Nuvora Server. SQLite schema 3 and server migration 14 preserve existing playlists. Guide imports replace listings atomically, advance the playlist revision and keep the refresh handle. Android displays current and next listings in the library and times and descriptions in channel details.

All 45 repository tests, 33 PostgreSQL checks, 47 Android JVM tests and the separate connected HTTPS contract passed. The debug build passed lint with ten version warnings and zero errors. Verified migration, playlist isolation, exact matches, cancellation, stale updates, malformed data, offsets and guide reloads. Reviewed phone and TV renders. A synthetic gzip import of 100,000 programmes for one channel took 709 ms on the workstation. Million-entry and real provider tests remain open.

On the Shield, the temporary test app fetched synthetic gzip XMLTV over HTTPS, displayed both listings, played HLS and returned to the playlist. The first run stopped during a later session check. Removed its test resources and reran the full suite successfully, including pairing and session restoration. Confirmed test cleanup, matching APK hashes and a 1,172 ms cold launch of the updated regular debug app. Device checks still exclude physical phone and tablet, real feeds, the document picker and waiting through a live schedule change.

## Phase 4 · Stalker / MAG live channels

Android supports the HTTPS MAC-registration flow described in [provider compatibility](docs/providers.md#stalker--mag-live-tv). Test the connection and import a live category on an authorized device. The device saves the registration encrypted and resolves a fresh link for each play. Nuvora Server accepts scoped channel references, enforces playlist permissions and playback limits, and keeps guide, favorite and viewing state. Other devices cannot use the importing device’s registration. Existing databases require no additional migration.

All 46 repository tests, 34 PostgreSQL checks, 50 Android JVM tests and the separate Android HTTPS contract passed. Android lint reported ten version warnings and zero errors. Verified denied, mismatched and expired registrations, restricted channels, malformed links, incomplete catalogs, manual refresh, changing playback links and releasing failed reservations. The contract test confirmed that a remote stop during link resolution prevents playback. Reviewed phone and TV renders. The Shield imported a synthetic live category and gzip guide, displayed both listings, rendered HLS video and returned to the playlist. The full pairing and session suite passed. Verified test cleanup, matching debug APK hashes and a 1,237 ms cold launch on the Shield. No third-party provider or physical phone or tablet was used. Portals requiring other login methods, signed hardware checks, VOD, series and catch-up remain outside this implementation.

## Phase 4 · Multi-day Android TV guide

Open **TV guide** from Home or from an enabled playlist. Standalone and managed libraries share the grid, day picker, favorites, programme details and live playback. The grid retains the selected channel and time while playing. Connected mode requires the new `GET /api/guide` route. The existing migration 14 and SQLite schema 3 are sufficient.

Passed 46 repository tests, 34 PostgreSQL checks, 55 Android JVM tests and the separate Android HTTPS contract. Android lint reported ten version warnings and zero errors. Reviewed TV and phone renders and tested swipes, paging, daylight saving changes, playlist isolation, missing listings and time boundaries. Using synthetic data on the Shield, the D-pad test selected tomorrow, jumped back to Now, opened the next programme and played live HLS. Back restored the channel, instant and focus. The remaining pairing, playback and restoration tests passed. Verified test cleanup and matching APK hashes after updating the regular Shield debug build. A cold launch took 1,195 ms.

The [performance guide](docs/performance.md#multi-day-guide) records measurements for 2,016,000 PostgreSQL listings and 100,000 standalone SQLite listings. Physical phones and tablets, real provider schedules, concurrent refresh and sustained frame pacing remain unverified. Guide selection lasts for the current visit. Replay of a past programme requires future catch-up support.

## Phase 4 · Programme search and channel groups

Android supports paged guide title search and group selection in both modes. Favorites and playlist scope apply to both. Search matches word prefixes across the imported dates. Choosing a result seeks to its channel and time, including on later pages. Moving up can reach earlier channels. Server migration 15 and standalone SQLite schema 4 index existing listings automatically. See [API usage](docs/api.md#tv-guides) and [search measurements](docs/performance.md#multi-day-guide).

Passed 46 repository tests, 34 PostgreSQL checks, 59 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested schema upgrades, replacement of indexed schedules, duplicate sources, disabled playlists, account isolation, tied start times, reverse paging and combined filters. Reviewed phone and TV renders. The Shield selected the News group, searched for Weather by prefix, jumped to its listing, played live HLS and restored the group and selection. The full Shield suite passed. Verified test cleanup and matching debug APK hashes after installation. The regular app launched cold in 1,259 ms. Tests used synthetic data. Physical phones, tablets and third-party schedules remain unverified. Tokenization can differ between PostgreSQL and SQLite, particularly for punctuation and accents.

## Phase 4 · Manual XMLTV assignment and time offsets

Android’s playlist guide now offers **Edit channel guide** for users with import permission. Enter an ID before import or select one from the imported listings. **Keep unmatched IDs** is optional and saves every valid listing even with zero matches. Offsets range from −1440 to 1440 minutes and apply to Now, Next, the grid and search. Stable live streams keep their settings through refresh. Connected mode requires Nuvora Server migration 16. Standalone Android upgrades to SQLite schema 5.

Passed 47 repository tests, 35 PostgreSQL checks, 63 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Verified account and playlist isolation, stale revisions, refresh, reset, removal, both offset signs and search cursors. Reviewed phone and TV renders and repeated the [large guide measurements](docs/performance.md#multi-day-guide). On the Shield the D-pad test selected a regional ID, applied −60 minutes, verified the adjusted start and searched the corrected schedule. The full playback, pairing and restoration suite passed. Verified temporary test cleanup and matching debug APK hashes after installation. Cold launch took 1,238 ms. Fixtures were synthetic. Real feeds and physical phones and tablets remain unverified.

## Phase 4 · Android programme reminders

Both modes support five-minute alerts, a guide bell for opening and cancelling reminders, and fresh checks of the channel and listing before navigation. Alerts show the saved time. The app removes stale entries when opened and clears connected reminders at sign-out or session expiry. Reminders stay on the device. No server update or database migration is needed for this milestone.

Passed 47 repository tests, 69 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested permission handling, reboot rescheduling, duplicate suppression, expiry, sign-out, cold launch and changed listings after a guide correction. Reviewed phone and TV renders. The [Shield test](docs/platforms.md#android-tv-hardware-test) saved, opened and cancelled synthetic Weather and Bulletin reminders in standalone and connected mode. It advanced the app scheduler and sent the posted notification’s content intent. The playback, pairing and restoration suite passed. Verified temporary test cleanup and matching debug APK hashes after installation. A warm launch took 1,200 ms. Background timing, launcher presentation, a physical reboot, phones and tablets remain unverified. Android can delay alarms.

## Phase 4 · Scheduled Android playlist and guide refresh

Direct HTTPS M3U and XMLTV sources now have separate opt-in intervals of 6, 12 or 24 hours. Android saves guide links encrypted on the importing device, supports **Refresh TV guide** and reuses the unmatched-ID option. Older guide links require one new import. See [schedule settings](README.md#schedule-playlist-and-guide-updates). No server deployment or schema change is required. File, Xtream and portal catalog updates remain manual.

Passed 47 repository tests, 74 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested network retries, cancellation, stale revisions, partial M3U rejection, malformed XMLTV, permission denial before download, token renewal, link encryption and independent publication. Reviewed phone and TV renders. On the Shield the D-pad selected the six-hour interval. After a process restart the harness made the playlist due and triggered the Android job. It exercised both guide modes with simulated due times. All playback, pairing and restoration checks passed. Verified test cleanup and matching debug APK hashes after installation. The app launched warm in 1,210 ms. Natural background timing, reboot, sustained concurrent playback during large imports, physical phones and tablets and real feeds remain unverified.

## Phase 4 · Manual playlist ordering

Android now supports [playlist reordering](README.md#reorder-playlists) by D-pad or touch. SQLite schema 6 stores standalone order. Nuvora Server migration 17 stores connected order per account. Both preserve existing order on upgrade and put new imports first. Save compares the full list of IDs under a write lock. A conflict reloads the latest order for review.

Passed 48 repository tests, 36 checks on PostgreSQL 18.7, 80 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested concurrent saves, account isolation, permission revocation during editing, cancellation, rollback, migrations and scrolling beyond the visible rows. Verified that ordering preserves favorites, progress, shared metadata and guide assignments. Reviewed phone and TV renders.

The [Shield test](docs/platforms.md#android-tv-hardware-test) moved a playlist and restored focus after saving in each mode. Standalone order survived a process restart and scheduled refresh. A separate API read verified connected order. Playback, pairing and restoration passed. Confirmed test cleanup and matching debug APK hashes after installation. Warm launch took 1,183 ms. Physical phones, tablets, real feeds and a 10,000-playlist library on hardware remain unverified.

## Phase 4 · Personal channel groups

Android supports [My groups](README.md#create-custom-channel-groups) in channel details and the group picker. Each library or account can have up to 100 groups. Membership survives refresh of the same stream and reactivation of a disabled source. Group changes leave provider categories intact. Server migration 18 adds per-account groups. Standalone SQLite schema 7 also prevents reuse of media IDs after deletion.

Passed 50 repository tests, 38 PostgreSQL 18.7 checks, 89 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested restricted imports, cross-account isolation, stale revisions, simultaneous writes, immediate Back, media removal during editing, name validation, limits, paging and programme search. Reviewed phone and TV renders. On the workstation, Robolectric imported 100,000 synthetic channels in 4,846 ms. Reading a group containing only the last channel took 10 ms.

The [Shield test](docs/platforms.md#android-tv-hardware-test) verified D-pad membership changes, provider categories and personal guide filtering in both modes. Playback, pairing, process restart and Keystore restoration passed. Confirmed test cleanup and matching debug APK hashes after installation. Cold launch took 1,293 ms. Physical phones, tablets, real provider feeds and large-library performance on the Shield remain unverified.

## Phase 4 · Custom channel names and numbers

Android now offers [Edit channel](README.md#rename-or-number-a-live-channel) in the TV guide. A name and unique number follow the same live stream across playlists and refreshes. Search accepts either the provider or personal name and the number. Reset restores the latest provider name. Standalone libraries upgrade to SQLite schema 8. Connected editing requires Nuvora Server migration 19.

Passed 51 repository tests, 39 checks on PostgreSQL 18.7, 94 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested migrations, permissions, concurrent edits, number conflicts, reset, guide filters, reminders and playback. Reviewed phone and TV renders. On the workstation, Robolectric imported 100,000 synthetic channels in 4,574 ms. Searching by personal name and number took 1 ms combined.

All five [Shield test](docs/platforms.md#android-tv-hardware-test) phases passed after a standby interruption and a fix to request pairing codes immediately before use. The D-pad saved a channel name and number in both modes. The guide retained focus, group membership and listings. Playback, restart, Keystore restoration and sign-out passed. Confirmed test cleanup and matching debug APK hashes. Warm launch took 844 ms. Physical phones, tablets, remote control input, real providers and large-library performance on the Shield remain unverified.

## Phase 4 · Hidden channels and provider groups

Android supports [hiding and restoring](README.md#hide-or-restore-channels-and-groups) live streams and exact provider categories. The group picker and empty guide both lead to the hidden list. Nuvora Server migration 20 stores per-account choices. Standalone libraries upgrade to SQLite schema 9. Hiding affects browsing only. Playback authorization, scheduled alerts and saved favorites are independent.

Passed 52 repository tests, 40 PostgreSQL 18.7 checks, 99 Android JVM tests and the Android HTTPS contract. Android lint reported ten version warnings and zero errors. Tested migrations, restricted imports, account isolation, stale restores, immediate Back, blank groups, overlapping choices, mixed live and movie sources, pagination and refresh. Reviewed phone and TV renders. Robolectric imported 100,000 synthetic channels in 4,884 ms. Reading a filtered group, searching and reviewing the hidden entry took 7 ms combined. See [PostgreSQL guide timings](docs/performance.md#multi-day-guide).

All five [Shield test](docs/platforms.md#android-tv-hardware-test) phases passed. Automated D-pad input hid a standalone provider group and a connected channel, restored each from an empty guide and verified focus, labels, listings and the personal group filter. Verified test cleanup and matching debug APK hashes after installation. Warm launch took 1,187 ms, above the 500 ms target. Physical phones, tablets, remote control input, real providers and large libraries on the Shield remain unverified.

## Phase 4 · Manual live channel ordering

Android supports [moving live channels](README.md#move-live-channels) across guide pages with a preview and explicit save. The guide and Live TV share one order per account or standalone library. Playlist refresh preserves it. Update Nuvora Server to migration 21 before using the connected guide. Standalone libraries upgrade to SQLite schema 10.

Passed 53 repository tests, 41 PostgreSQL 18.7 checks, 103 Android JVM tests and the separate HTTPS contract. Android lint reported ten version warnings and zero errors. Tested filtered pages, concurrent moves, upgrade paths, permissions, search jumps and refresh. Reviewed phone and TV renders. See [measurements](docs/performance.md#multi-day-guide) for 100,000 standalone channels and 2,016,000 server listings.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed. Automated D-pad input moved a channel in each mode and verified focus and order through refresh. Verified test cleanup and matching debug APK hashes after installation. Warm launch took 1,144 ms, above the 500 ms target. Physical phone, tablet and remote input, real providers and large libraries on the Shield remain unverified.

## Phase 4 · Custom channel logos

Android supports [channel logos](README.md#set-a-channel-logo) from a selected image, a direct HTTPS link or the provider’s artwork. Only explicit previews contact image hosts. The guide, Library, Home cards and channel details show saved thumbnails. Refresh older playlists to import provider links. Standalone libraries upgrade to SQLite schema 11. Connected mode needs Nuvora Server migration 22.

Passed 55 repository tests, 42 checks on PostgreSQL 18.7, 108 Android JVM tests and the separate HTTPS contract. Tested account isolation, stale saves, reset, upgrade, size limits, picker handling, synthetic provider metadata and refresh. Android lint reported ten version warnings and zero errors. Reviewed phone and TV renders. Both [large-library benchmarks](docs/performance.md#multi-day-guide) verified replacement and removal at the 1,024-image limit. Reading 50 saved logos in a 100,000-channel standalone library took 22 ms under Robolectric.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed across separate runs after interrupted test processes and a fix for Android JSON slash escaping in thumbnail uploads. Automated D-pad input previewed a generated provider image, saved it and verified guide focus and persistence after refresh in both modes. Verified test cleanup and matching debug APK hashes after installation. Warm launch took 1,225 ms, above the 500 ms target. Physical phones, tablets, remote input, system file selection and real provider images remain unverified.

## Phase 4 · Live channel switching

Android now supports [CH +, CH − and Last](README.md#switch-live-channels-on-android) during live playback. Guide filters and time survive a switch. Last tracks successful starts within the current player session. Failed streams offer retry and a return to the previous channel when available. Connected starts release the old slot first and clean up cancelled reservations. No migration is needed.

Passed 55 repository tests, 114 Android JVM tests and the separate HTTPS contract. Verified rapid presses, overlapping guide pages, hidden and missing anchors, Favorites, custom groups, one-player contention and cancellation after a slot was granted. Reviewed phone and TV control layouts. The debug build and lint passed with ten existing version warnings.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed in two runs. A failed-stream focus issue found on the Shield was fixed and retested. Both libraries rendered synthetic HLS after up, down, Last and D-pad recovery, then restored guide focus. Verified temporary package and forwarding cleanup and installed the matching debug APK. Cold launch took 1,235 ms. Physical phones, tablets, remote key mapping, sustained key repeats and production streams remain unverified.

## Phase 4 · Android mini guide

Android’s [mini guide](README.md#browse-the-mini-guide) keeps live video visible while browsing filtered channels in both modes. Guide toggles the panel and Back closes it. Selecting another station validates its current membership before switching. The optional `nowNext=true` guide query retrieves the current and next listings even across long gaps. Older servers can fall back to a three-hour window. No schema migration is required.

Passed 55 repository tests, 42 PostgreSQL checks, 117 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Reviewed phone and TV renders. Tested missing listings, previous and next pages, stale selections, focus during schedule updates, cancellation, guide time independence, account isolation and a one-player limit.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed across connected and standalone runs. With synthetic HLS, the same player advanced during browsing, Back restored button focus and D-pad selection switched stations in both libraries. Verified cleanup, installed the debug APK and confirmed matching hashes. Warm launch took 1,169 ms, above the 500 ms target. Physical phones, tablets, remote key mapping, older server fallback and production streams remain unverified.

## Phase 4 · Numeric live channel tuning

Android supports [tuning by personal channel number](README.md#tune-by-channel-number) with remote digits, the D-pad and a touch keypad in both modes. Entry requires confirmation. Closing the keypad or editing the number cancels pending work. Unknown, hidden and filtered channels leave the stream running. Connected mode requires the new `GET /guide/number` route. The existing unique number indexes need no migration.

Passed 55 repository tests, 42 PostgreSQL checks, 119 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Verified exact matching, reassignment, account isolation, filters, disabled playlists, same-channel selection, cancellation, overlong input and one-player limits. Reviewed phone and TV renders and fixed initial keypad focus. In a Robolectric run with 100,000 synthetic channels on the workstation, three exact lookups took 1.07 ms combined. The number survived moving the station and stopped matching after it was hidden.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed across connected and standalone runs after cleaning up an interrupted test and fixing keypad focus. With synthetic HLS, cancellation and an unknown number preserved the player. Injected digit events tuned to 42, Last returned to the previous channel and Back restored guide focus. Verified cleanup and matching hashes after installing the debug APK. Warm launch took 1,232 ms, above the 500 ms target. Physical phones, tablets, remote number keys and production streams remain unverified.

## Phase 4 · Recently watched live channels

Android now shows [Recent channels](README.md#revisit-a-live-channel) on Home and in Library. Media3 reports the first successful start of each live stream. Server migration 23 binds reports to the active reservation and account. SQLite schema 12 recovers existing watched channels classified as live. Both modes support search, paging and clearing all live visits while retaining favorites and resume points. Lost connected reports are not queued.

Passed 57 repository tests, 44 PostgreSQL checks, 122 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Verified restart persistence, restricted accounts, hidden channels and groups, expired reservations, repeat starts, retry after clearing, and confirmation on phone and TV layouts. Reviewed both renders. [Workstation benchmarks](docs/performance.md) measured one history result among 100,000 channels in 0.61 ms under Robolectric, 1.85 ms on PGlite and 1.15 ms on PostgreSQL.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed across connected and standalone runs with synthetic media. Both modes excluded a missing HLS stream, kept repeated starts in order and handled cancellation and clearing. The first standalone test opened Playlists from Library and expected Back to lead to Home. The corrected test returns to Home first and checks that the row is gone. The rerun passed both standalone phases. Confirmed test cleanup and matching APK hashes after updating the regular debug app. Warm launch took 1,182 ms, above the 500 ms target. Physical phones, tablets and production streams remain unverified.

## Phase 4 · Live channel information

During live playback, Android’s [Info overlay](README.md#check-whats-playing) shows the station, current and next listings, broadcast progress and minutes left. Both modes apply active guide filters at the current time. SQLite loads one station by ID and the server exposes `GET /guide/channel`. Older servers use the anchored guide with an exact ID check. No migration is required.

Passed 57 repository tests, 44 PostgreSQL checks, 124 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Verified account isolation, hidden and filtered channels, legacy fallback, one-player limits, programme changes, gaps, cancellation and touch dismissal. Reviewed phone and TV renders. The [guide benchmark](docs/performance.md#multi-day-guide) measured 1.55 ms p95 for 50 single-channel reads against 2,016,000 synthetic PostgreSQL listings. Two SQLite reads across 100,000 channels took 0.67 ms combined on the workstation.

All five [Shield phases](docs/platforms.md#android-tv-hardware-test) passed with synthetic streams after fixing a lost Info key release during focus transfer. Both modes showed current and next listings and progress while the same player advanced. Back restored focus. The injected Info key opened a channel without listings and D-pad dismissal kept playback running. Verified test cleanup and matching hashes after installing the debug APK. Warm launch took 1,161 ms, above the 500 ms target. Physical phones, tablets, remote Info key mapping and production streams remain unverified.

## Phase 4 · Guide navigation during refresh

Android now checks the [visible guide](README.md#browse-and-search-the-schedule) every ten seconds in standalone and connected mode. It keeps the channel, instant and filters through listing updates and channel moves. If the selection disappears, the viewer sees a notice and can choose another channel. Temporary failures keep the last page visible. This uses the existing SQLite and server queries without a migration.

Passed 127 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Tests cover late reads, same-pixel logos, filtered empty pages, moved stations, removal from one of two playlists and recovery after HTTP 503. The first contract run caught an extra dispatch to Main before reserving playback. Moving the scope check into the stream opening operation restored the cancellation and slot cleanup guarantees.

## Focused Shield tests

Passed 60 repository tests, including selection and invalid command checks. Both phases of `npm run test:tv -- guide-refresh` passed on the Shield using synthetic HLS. Turning the page during replacement and finishing publication took 874 ms standalone and 876 ms connected, including ADB input. New XMLTV listings appeared after 5.12 s and 4.96 s respectively. The same player advanced across updates. Back restored the current listings and a hidden station could no longer start from open details.

The regular debug APK matched the installed hash and cold launch took 1,263 ms. The temporary package and ADB forwarding were removed. The other TV suites were deliberately skipped. Physical phones, tablets, remote controls and production streams remain unverified.

## Phase 4 · Programme artwork

[Android guide details](README.md#programme-artwork) now load supported XMLTV programme icons when opened. SQLite schema 13 and server migration 24 store encrypted links. Refresh existing guides to populate them. Both modes retain the programme text and playback controls on image failure. Older servers continue to receive text.

Passed 61 repository tests, 45 PostgreSQL checks, 130 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Verified upgrade, rollback, private links, source priority, hidden channels, corrected times, older-server compatibility and cancellation. Reviewed simulated phone and TV layouts. The [large guide benchmark](docs/performance.md#multi-day-guide) measured 1.07 ms p95 for resolving an image link on PostgreSQL, excluding download and decoding.

Only `npm run test:tv -- artwork` ran on the Shield. Standalone and connected modes displayed a synthetic 640 × 360 PNG, rejected a redirect, preserved Watch live focus and returned to the selected programme. The unopened third icon received no requests and image requests contained no account credentials. Test cleanup and the installed debug APK hash were verified. Cold launch took 1,307 ms. Physical phones, tablets and production feeds remain unverified.

## Phase 4 · Xtream catch-up

[Android catch-up](README.md#xtream-catch-up) works in both modes. Refresh existing Xtream live playlists to populate SQLite schema 14 or server migration 25. Eligible past listings have a replay indicator and separate action below Watch live. Replay rechecks the corrected listing, source visibility and expiry. It shares account playback limits and keeps live visits and movie progress separate.

Passed 62 repository tests, 46 PostgreSQL checks, 134 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Reviewed simulated phone and TV layouts. The [large guide benchmark](docs/performance.md#multi-day-guide) measured 2.40 ms p95 for replay authorization over 2,016,000 listings.

Only `npm run test:tv -- catchup` ran on the Shield. Both modes opened synthetic archived HLS from the guide, rendered video, paused, resumed and returned to the selected programme. Verified test cleanup and the installed debug APK hash. Cold launch took 1,266 ms. Physical phones, tablets, production archives, MPEG-TS replay and provider-specific variants remain unverified.

## Phase 4 · Xtream radio

[Radio on Android](README.md#radio-on-android) now supports Xtream category discovery, station imports, search, favorites, playback and manual refresh in both modes. Live TV imports also recognize stations within mixed categories. Android and Nuvora Server identify station-only playlists without a migration. The audio player keeps station playback separate from channel visits and movie progress.

Passed 63 repository tests, 47 PostgreSQL checks, 138 Android JVM tests and the separate HTTPS contract. The APK built and lint reported zero errors and ten existing version warnings. Reviewed simulated phone and TV layouts. The [radio discovery test](docs/performance.md#xtream-radio-discovery) processed 100,000 synthetic live entries in 201 ms under Robolectric, excluding the network.

Only `npm run test:tv -- radio` and its standalone subset ran on the Shield. Media3 automatically retried the initial 404, so the fixture now stays offline until Try again has focus. Both modes passed import, search, failure recovery, silent AAC HLS decoding, pause, resume, return to search and refresh. Verified test cleanup and the installed debug APK hash. Cold launch took 1,280 ms. Audible output, physical phones, tablets, dedicated radio APIs and real provider streams remain unverified.

## Phase 4 · Large Xtream catalogs

The [Android catalog benchmark](docs/performance.md#android-xtream-catalogs) streams synthetic HTTPS responses through both modes. It checks three simultaneous playlists, 100,000 channels, 500,000 movies and 100,000 series. Android scans two million episodes and imports one 1,000-episode season. Both modes passed with a 160 MiB test heap. The separate guide benchmark covers XMLTV.

The original connected movie import timed out during publication. Android now allows 120 seconds for this step. Both stores skip unchanged media updates. PostgreSQL refreshes planner statistics after large named uploads, reducing measured connected title search p95 from 174 ms to 5.43–5.57 ms in two runs. The smaller PGlite benchmark exposed incomplete uploads retained after cancellation. Android now disconnects without completing the chunked body on failure. Cancellation retained the original playlist and the subsequent refresh preserved the favorite and playable URL.

Passed 63 repository tests, 47 PostgreSQL checks, 139 Android JVM tests, the separate HTTPS contract and the embedded catalog benchmark. The APK built and lint reported zero errors and ten existing version warnings. Verified the installed Shield debug APK hash and test cleanup. Android reported a warm launch of 1,230 ms.

Only `npm run test:tv -- catalog` and its connected subset ran on the Shield. Both modes played synthetic HLS through a 10,000-channel refresh, kept the same Media3 player and returned to the renamed favorite. The hardware test uses a background writer. The final connected check also verified that no temporary uploads remained. Full-size hardware memory, rendering, broad searches, real providers and physical phones and tablets remain unverified.

## Phase 2 · Reviewed sign-out of other devices

Connected Android now shows **Devices → Sign out other devices** when the current account has other active sessions and the server provides a review value. The review excludes the current device. Back and Cancel dismiss it. The [server endpoint](docs/api.md) checks the authenticated account and session, the other session IDs, their names and active playback counts and latest player IDs. A stale review changes nothing. A successful confirmation invalidates the other sessions, their unused pairing codes and playback reservations. Configuration transfer restrictions are unchanged.

Passed 64 repository tests, 48 PostgreSQL checks, 139 Android JVM tests and the separate HTTPS contract. Verified concurrent login, replacement playback, cross-account rejection, renewal and cleanup. The debug APK built and lint reported zero errors and ten existing version warnings. Inspected simulated phone and TV layouts with 24 other sessions. Physical phones and tablets remain unverified.

Only `npm run test:tv -- devices` ran on the Shield. The focused check used disposable sessions and verified D-pad cancellation, a new pairing during review, rejection of the stale action and successful sign-out after review. The Shield kept its session until explicit logout. Verified cleanup, the installed debug APK hash and a 1,258 ms cold launch.

## Phase 7 · Playback across Android app switches

The Android HTTPS contract reproduced a late reservation reaching the player after the activity stopped. Android now distinguishes pending playback from other loading screens. Back or stopping during startup cancels the request, releases any late reservation and restores browsing. The regression test holds the main thread until the server grants a slot and verifies the library returns with zero active slots.

Only `npm run test:tv -- lifecycle` ran on the Shield. With a one-player limit, the synthetic MP4 released its slot and resumed at 1.497 seconds with a new reservation. Remote sign-out while stopped returned to sign-in. After pairing again, remote sign-out during HLS playback was detected in 8,517 ms. Both paths cleared the stored login, detached Media3 and cleared the screen-on flag. Another app switch preserved sign-out. The test uses an opaque activity in the disposable APK.

Passed 64 repository tests, 139 Android JVM tests and the separate HTTPS contract. The APK built with zero lint errors and ten existing version warnings. Verified test package and forwarding cleanup, the installed debug APK hash and a 1,253 ms cold launch. Hardware coverage used synthetic streams and one Shield.

## Phase 7 · Android audio and subtitle tracks

The video player now opens **Tracks** in standalone and connected mode. Media3 supplies supported tracks, language labels and current selections. The menu distinguishes duplicate names, labels forced subtitles and offers **Off**. Choices stay in memory while the same video is open, including a fresh connected reservation after pause. Starting a new title restores defaults.

Only `npm run test:tv -- tracks` ran on the Shield. Both modes switched between silent mono and stereo AAC, received MP4 timed text, retained selections through pause and resume, turned subtitles off and handled a video with neither audio nor text. Back and selection restored focus to Tracks. Verified temporary package and forwarding cleanup, installed debug APK hash and a 1,152 ms warm launch.

Passed 64 repository tests, 141 Android JVM tests and the separate HTTPS contract. The APK built with zero lint errors and ten existing version warnings. Inspected simulated phone and TV layouts. Physical touch devices, dedicated remote keys, audible output, production streams and other subtitle formats remain unverified.

## Phase 7 · Android playback defaults

[Playback defaults](README.md#choose-audio-and-subtitles-on-android) now saves preferred audio and subtitle languages, Automatic, Forced only and Off on the Android device. The local library and signed-out direct playback share defaults. Each server and username has a separate set. Manual changes apply to the current video through pause and resume. No server update is required.

Passed 64 repository tests, 144 Android JVM tests and the separate HTTPS contract. The APK built with zero lint errors and ten existing version warnings. Inspected simulated phone and TV layouts and corrected initial TV focus. The contract checked isolation through pairing, session renewal, an outage, revocation and signing in again.

Only `npm run test:tv -- tracks` ran on the Shield. All four phases passed. Both modes loaded the saved languages after a process restart, decoded silent stereo AAC with English timed text, switched to mono, resumed, disabled captions, and restored preferences on a new play. Missing languages left playback available. Forced only selected marked Matroska cues over ordinary default captions and skipped unmarked MP4 text. Reset and cleanup passed. The test seeded the language pair and used injected D-pad input for settings and playback. The regular Shield installation was left unchanged. Physical phones and tablets, audible output, physical remote keys, Android accessibility caption settings and production streams remain unverified.

## Phase 7 · Android subtitle appearance

[Playback defaults](README.md#adjust-subtitle-appearance-on-android) now offers five sizes from 75% to 200% and four styles for text subtitles. Each field can follow Android caption settings independently. The preview uses the same Media3 renderer as the player. Choices stay on this device under the existing library or account. Reset clears appearance and language choices together. No migration or server change is required.

Passed 64 repository tests, 150 Android JVM tests and the separate HTTPS contract. The APK built with zero lint errors and ten existing version warnings. Inspected simulated phone, tablet and TV layouts, including a 320 dp wide phone with 180% text. Tests covered scroll and focus restoration, cancel, reset, legacy settings, embedded formatting and simulated Android caption preferences.

All four phases of `npm run test:tv -- tracks` passed on the Shield. In each mode, injected D-pad input selected 150% and Yellow on black. After process restart, the synthetic MP4 produced 25 rows of yellow pixels in a 640 × 360 rendering of the subtitle layer both before and after pause and resume. Verified cleanup of the temporary APK and forwarding rule. The regular installation was unchanged. Physical phones, tablets, remote buttons, platform accessibility settings on hardware and production streams remain unverified. Appearance controls do not change bitmap or burned-in captions.

## Phase 7 · Android external subtitles

Movie and episode details now offer [Play or Resume with subtitle file](README.md#play-a-movie-or-episode-with-a-subtitle-file) in both library modes. Android checks UTF-8 SRT and WebVTT before opening the stream. One file stays in memory for the current video, including a replacement connected player. Leaving the video discards the selection. No server update, persistent file grant or database migration is required.

Passed 64 repository tests, 158 Android JVM tests and the separate HTTPS contract. The APK built with zero lint errors and ten existing version warnings. Inspected simulated phone, tablet and TV layouts. Tests covered document picker cancellation across an activity stop, invalid input, reading limits, stale results, cancellation during a read, episode progress and default subtitle settings.

All four phases of `npm run test:tv -- tracks` passed on the Shield with synthetic document results and injected D-pad input. Verified focus on the subtitle action and cleanup of the temporary APK and forwarding rule. Both standalone and connected playback rendered SRT and WebVTT captions at 150% in yellow on black before and after pause and resume. Switching to embedded captions, switching back, turning subtitles off and reopening with saved defaults passed. Physical phones and tablets, the system picker on hardware, physical remote buttons, audible output and production streams remain unverified.

## Phase 7 · Android playback speed

The [speed button](README.md#change-playback-speed-on-android) beside Tracks offers eight speeds from 0.25× through 2× for movies and episodes. The current video retains its speed through pause, connected reauthorization and an activity stop. Opening a title from the library starts at 1×. Speed stays in memory. Server checkpoints continue to record the media position. No migration or server change is required.

Passed 64 repository tests, 163 Android JVM tests and the separate HTTPS contract. The debug APK built with zero lint errors and ten existing version warnings. Inspected simulated phone, tablet and TV layouts, including a 320 dp phone at 180% text size. Tests covered touch selection, TV focus, cancellation, unavailable controls, changes through Media3 and reset.

Both modes passed `npm run test:tv -- speed` on the Shield with injected D-pad input, synthetic MP4 video and silent AAC. Measured 1.49× to 1.53× for a 1.5× movie before and after pause, 0.51× for a half-speed episode and 0.98× to 0.99× after reset. Verified focus restoration, replacement of the connected player, half speed after returning from the background and cleanup of the temporary APK and forwarding rule. Physical touch devices, remote buttons, audible output, caption synchronization at different speeds and production streams still need verification.

## Phase 7 · Android seek intervals

[Playback defaults](README.md#set-rewind-and-fast-forward-intervals-on-android) now offers independent rewind and fast-forward intervals of 5, 10, 15, 20, 30 or 60 seconds. Movies and episodes use the saved choices for the current library or account. The defaults remain 5 seconds back and 15 seconds forward. Connected playback records explicit seeks while paused so the next reservation picks up at the selected position. No server update or migration is required.

Passed 64 repository tests, 166 Android JVM tests and the separate HTTPS contract. The APK built with zero lint errors and five existing version warnings. Inspected simulated phone, tablet and TV layouts, including a 320 dp phone at 180% text size. Tests covered cancel, reset, invalid intervals, account isolation, unavailable commands and unchanged controls for live TV, radio, catch-up and direct links.

All four phases of `npm run test:tv -- seek` passed on the Shield in standalone and connected modes. After a process restart, injected D-pad and media keys verified 10 seconds back and 30 seconds forward. Both movies and episodes resumed at the selected 20-second position, including through connected reauthorization. Rewind stopped at zero. The last jump targeted 44,999 ms of a 45,000 ms clip, reached the end and cleared progress. Verified reset and removal of the temporary APK and forwarding rule. Physical phones and tablets, dedicated remote buttons, audible output, real provider streams and external caption synchronization remain unverified.

## Phase 7 · Touch seeking

Android movies and episodes now accept double taps on the video background. The debug build and eight focused Robolectric tests passed, including button dispatch, single taps, cancellation, touch exploration, unavailable commands and paused command delivery. Physical touch devices remain unverified.

## Goal 1 · Advanced playback controls

The [Android player](README.md#adjust-picture-and-timing-on-android) now offers independent audio and subtitle delay, source and fixed aspect ratios, crop to fill, zoom, chapter selection and playback statistics. The statistics include active codecs, frames, buffer and measured network rates. Picture and timing changes persist immediately within the current local library or connected account. The dedicated reset keeps other preferences. No migration, server or Dashboard changes are needed.

Passed 64 repository tests, 180 Android JVM tests and the separate HTTPS contract. The Gradle run excludes the separately invoked contract and the unrelated opt-in Xtream benchmark. The debug APK built and lint reported zero errors and five existing version warnings. Inspected phone, tablet and TV renders, including 180% text at 320 dp. Fixed narrow header sizing and tested D-pad focus at the zoom limit. Tests also cover missing and stale chapters, unavailable commands, touch exploration, invalid settings, account isolation and rate calculations.

All four phases of `npm run test:tv -- seek` passed on the Shield in standalone and connected modes. A temporary touch-enabled view on the same paused episode handled injected double taps from 20 seconds to 10, zero, 30 and back to 20. Both modes resumed at the selected point. D-pad and media keys verified both title types, a final seek to 44,999 ms of 45,000 ms and cleared progress.

All four phases of `npm run test:tv -- controls` passed on the Android 11 Shield. Both libraries opened the second MP4 chapter while paused at 18 seconds, resumed, showed codec and network readings, restored focus and retained 4∶3, crop and 110% zoom after process restart. An episode without chapters disabled navigation. With ±300 ms audio delay, queued picture timestamps relative to the player clock measured +320 and −263 ms standalone and +347 and −262 ms connected. Timed text matched the expected cues with ±1,000 ms subtitle delay. Reset succeeded.

The tests used synthetic H.264 and silent AAC, injected keys and simulated touch. Verified removal of the test package and port forwarding. The regular installation was unchanged. For remaining [hardware checks](docs/platforms.md#android-tv-hardware-test), use physical phones and tablets, a physical remote and an authorized audible sync clip. Panel geometry, audible lip sync, other chapter formats and real providers remain unverified.

## Goal 2 · Server episode playback

Migration 26 adds per-membership episode order and shared watched status. The server verifies the reviewed episode and adjacency under the playback lock. The 65 repository tests and 49 checks on disposable PostgreSQL 18.7 passed, including disabled sources, order changes, the final episode and revision conflicts between two sessions.

## Goal 2 · TV series and continuous playback

Android now offers [episode navigation and autoplay](README.md#watch-episodes-on-android) in both libraries. Standalone SQLite upgrades to schema 15. Update Nuvora Server to migration 26. Refresh older Xtream season imports or reimport [tagged playlists](docs/providers.md#episode-order). The player uses available episode numbers across enabled seasons and skips only recognized chapter ranges. Autoplay defaults to ten seconds per library or server account on the device. Movies and episodes support manual watched status and completion on playback end.

Passed 65 repository tests, 49 PostgreSQL checks, the Chrome workflow, 186 Android JVM tests, the separate HTTPS contract and the small Xtream benchmark. The debug APK built with zero lint errors and five existing version warnings. Inspected phone, tablet and TV renders. Tested missing and invalid markers, post-credit scenes, cancellation, reset, account isolation and stale selections. The HTTPS fixture used two sessions and synthetic Xtream seasons 2 and 10. A newer position on the next episode survived the switch. The second session read the updated checkpoint. A restart from the wrong playlist and a restart against an outdated revision were rejected separately. A fresh restart cleared progress.

Both phases of `npm run test:tv -- series` passed on the Android 11 Shield using synthetic H.264 MP4 and silent AAC. Injected D-pad input reached the skip buttons from Tracks. Both modes cancelled a countdown, switched manually in both directions, resumed the next episode after countdown expiry, ended the final episode without advancing, and verified completion, manual reset, restart and autoplay off. The connected fixture enforced a single playback slot. Verified removal of the temporary APK and reverse forwarding. The regular installation was unchanged.

Physical phone, tablet and remote input, two physical playback devices, production providers and other chapter formats remain unverified. For follow-up checks use the [device checklist](docs/platforms.md#android-tv-hardware-test).

## Goal 3 · Provider connection limits

Server migration 27 checks imported connection limits across active reservations under the existing account lock. All 66 repository tests and 50 checks against disposable PostgreSQL 18.7 passed. The new test covers two sessions, another origin, replacement and release.

## Goal 3 · Advanced live TV

Android now supports [quick tuning, two-channel multiview, picture-in-picture and background listening](README.md#advanced-live-tv-on-android). Buffer presets and backup choices stay on the device, scoped to the library or account. Standalone upgrades to SQLite 16. Update Nuvora Server to migration 27 and refresh Xtream lists or reimport [tagged playlists](docs/providers.md#provider-connections). The existing Dashboard playback limit applies to both players. Declared provider limits cover one account and origin. Independent apps, aliases and other accounts are outside that count.

Passed 66 repository tests, 50 PostgreSQL checks, the Chrome workflow, 194 Android JVM tests, the separate HTTPS contract and the small Xtream benchmark. The debug APK built with zero lint errors and five existing version warnings. Inspected phone, tablet and TV renders. Robolectric exercised PiP callbacks and controls. The HTTPS contract checked exhausted account capacity and cancellation after a second grant. Tests covered backup eligibility, cycle prevention, retry bounds and preference isolation.

Both phases of `npm run test:tv -- advanced` passed on the Android 11 Shield with synthetic H.264 HLS, silent AAC and injected keys. Dropped stream requests triggered reconnect and playback recovered. A one-stream limit blocked multiview. Two authorized decoders advanced together and switched sound selection. The server counted two slots, one after closing the secondary, and zero on exiting both. A secondary 404 left the original playing. A primary 404 switched to the selected backup. Quick tuning, background audio with video disabled, video restoration on the same player and server stop while backgrounded passed. Verified removal of the temporary APK and reverse forwarding. The regular installation was unchanged.

No physical phone or tablet was available. Check system PiP entry, expansion, dismissal and revocation on a supported device in both modes. Physical remote input, audible output, a device-wide outage and production providers still need [hardware verification](docs/platforms.md#android-tv-hardware-test).

## Goal 4 · Hardware and playback optimization

[Android output settings](README.md#match-the-display-and-choose-decoders-on-android) now include seamless matching, optional refresh rate and resolution changes, video decoder priority and automatic audio passthrough or PCM decoding. Both libraries use device preferences with reset. The primary video can estimate a missing frame rate from presentation timestamps. Playback statistics show the display mode, decoder, AudioTrack encoding, startup and separate HDR reports for the display and decoders. No server, Dashboard or schema update is needed.

[Startup measurements](docs/performance.md#android-playback-startup) on the Android 11 Shield used six paced H.264 starts per mode before and after halving the movie and episode startup buffer. The median of five repeat starts went from 726 to 475 ms standalone and 671 to 407 ms connected. The first starts also improved. The steady-state buffer, recovery threshold and live presets are unchanged.

Passed 66 repository tests, the Chrome workflow, 202 Android JVM tests, the separate HTTPS contract and the small Xtream benchmark. The debug APK built with zero lint errors and five existing version warnings. Inspected simulated phone, tablet and TV settings, including a 320 dp phone at 180% text. Tests cover fractional rates, missing modes, decoder ordering, PCM restrictions, isolated preferences, focus, cancellation and reset.

The focused Shield test uses synthetic media and a temporary package. The original VP9 file provided no frame rate. Estimating from timestamps enabled a 25 Hz match. Android exposed a Dolby Vision decoder but the display advertised only HDR10. Unsupported AV1 initially played audio alone. It now stops with an explanation and leaves progress unchanged. Injecting an unavailable first AVC decoder in a separate standalone player exercised initialization fallback to the NVIDIA decoder.

Both phases of `npm run test:tv -- output` passed. HEVC switched from 3840 × 2160 at 59.940 Hz to 1920 × 1080 at 24 Hz. VP9 kept 3840 × 2160 and switched to 25 Hz. HDMI renegotiation initially lost the only encoded audio track. The player now avoids disruptive switches without a suitable alternative. The final test verified AC-3 on the original mode, AAC to PCM after both switches, encoded E-AC-3, DTS and TrueHD on separate titles, and restoration after all nine format checks in each mode. The server verified slot cleanup. Verified removal of the temporary APK and reverse forwarding. The regular Shield installation was unchanged.

Physical phones and tablets, other TV hardware, AV1 decoding, HDR and Dolby Vision rendering, receiver-side bitstreams, audible output and production streams remain unverified. Follow the [output checklist](docs/platforms.md#android-playback-output) with compatible hardware and authorized clips.

## Goal 5 · Recording and timeshift

[Android recording and timeshift](README.md#record-and-rewind-live-tv-on-android) now work with explicitly authorized, clear single-rendition HLS using MPEG-TS segments. Standalone upgrades to SQLite 17. Update Nuvora Server to migration 28 and grant **Allow recording and timeshift** to selected members. Reimport or refresh [marked M3U entries](docs/providers.md#recording-permission). Every enabled copy must permit capture. Nuvora Server verifies ownership, permission, source availability, account capacity and provider limits. Only Android retrieves and stores video.

The device supports a rolling pause and rewind buffer, instant capture, manual date and time scheduling, guide bookings, conflict detection, independent storage budgets, cancellation, stopping, deletion and local playback. Connected recordings require the original library and an active grant. One recording can run at a time. Android may defer or interrupt jobs. A missing sequence, lost authorization or low storage stops capture. Complete segments can remain playable.

Passed 67 repository tests, 51 checks on disposable PostgreSQL 18.7, the Chrome workflow, 214 Android JVM tests, the separate HTTPS contract and the small Xtream benchmark. The debug APK built and lint reported zero errors and five existing version warnings. The regular JVM run excludes the two separately invoked checks. Tested denied and overlapping requests, revoked access, guide changes, low space, ring eviction, provider limits, partial playback indexes and continuation at a job boundary. Inspected phone, tablet and TV renders and fixed initial D-pad focus.

All four phases of `npm run test:tv -- recording` passed on the Android 11 Shield. With synthetic H.264 video, the rolling playlist grew while paused. Both libraries rewound and resumed, recorded a finite 45-second feed, decoded the local copy, booked a future guide programme, restored the booking after a process restart and played it through Home with injected D-pad input. The first connected fixture shared a URL with an unmarked list. The client withheld recording as intended. A dedicated eligible URL passed. Verified slot cleanup, removal of the temporary APK and reverse forwarding. The regular Shield installation was unchanged.

The [hardware checklist](docs/platforms.md#android-tv-hardware-test) still needs phones and tablets, physical remote input, real providers, audio, physical disk pressure, manual date and time entry, a full reboot and long recordings under power restrictions. The job handoff test shortens the interval on the JVM. The Shield test uses actual short jobs. A final JVM regression test verified that a failed timeshift closes the player, frees the slot and allows ordinary playback.

## Goal 6 · Media server integrations

Both Android libraries now support [Jellyfin, Plex and Emby](README.md#watch-a-media-server-on-android). Open **Media servers** to discover a server or enter its HTTPS origin, sign in, browse permitted movie and episode libraries, play original or transcoded video and resume from provider progress. Android encrypts saved connections separately for each library. Update Nuvora Server for connected playback reservations and remote stop. No migration is required.

Passed 68 repository tests, 52 checks on disposable PostgreSQL, the Chrome workflow and 220 regular Android JVM tests. The debug APK built and lint reported zero errors and five existing version warnings. Ran the nine opt-in tests separately, covering two HTTPS contracts, the small Xtream benchmark and six real-server checks. Inspected phone, tablet and TV renders.

The [provider results](docs/platforms.md#android-media-server-checks) distinguish live services from fixtures. Jellyfin and Emby each passed local discovery queries over loopback, user login, movie browsing, direct video, server transcoding, progress persistence and session revocation. An unclaimed Plex Media Server passed section browsing, direct video, transcoding and timeline persistence. Plex linking, account permissions and revocation used HTTPS fixtures. All three fixtures denied access during playback and on reopen.

On the Android 11 Shield, `npm run test:tv -- servers` passed standalone and connected with injected D-pad input, including focus restoration, pause, seek, resume, revocation and slot cleanup. Separate runs against the three real servers decoded direct MP4 and resumed through server-transcoded HLS in both modes using a synthetic seven-minute film. Revoking the real Jellyfin and Emby sessions stopped playback. Removed temporary APKs, reverse ports and disposable servers. The regular Shield installation was unchanged.

Follow up with a claimed Plex account, deployed share changes, LAN discovery from Android, multi-page show libraries on hardware, physical phones and tablets, remote buttons and audible output. See [provider constraints](docs/providers.md#android-media-servers).

## Goal 7 · Stremio-compatible addons

[Android addon management](README.md#use-nuvora-addons-on-android) now works in standalone and connected libraries. Review direct or configured HTTPS manifests, change configuration, update, reorder, disable and remove personal installations. Browse catalogs, search and filter, select a video and stream, load subtitles and resume on this device. The client preserves working results when other handlers fail. Nuvora Server migration 29 adds [audited host policy and addon reservations](docs/api.md#nuvora-addons). Dashboard rules apply to connected accounts only.

Passed 70 repository tests, 53 server checks on disposable PostgreSQL and the Chrome workflow, including editing and reopening the Dashboard rules. Android built the debug APK, passed 226 regular JVM tests and reported zero lint errors and five existing version warnings. Of ten opt-in tests, three HTTPS contracts and the small Xtream benchmark ran separately. The six unrelated real media server tests were skipped. Inspected phone, tablet, TV and Dashboard renders.

The [SDK test](docs/platforms.md#android-addon-checks) used Stremio addon SDK 1.6.10 on loopback with synthetic handlers. Verified all four resource types, including catalog registration from the catalogs array and search with an encoded ampersand. Separate HTTPS fixtures checked malformed and oversized responses, timeout, HTTP 503, rejected redirects, required addon reconciliation, configuration changes and episode requests. The offline inspector still reported one accepted item, one duplicate and one rejection for the repository fixtures.

Both phases of `npm run test:tv -- addons` passed on the Android 11 Shield. With the higher-priority addon unavailable, both modes decoded a generated H.264 MP4 through the second addon and received its WebVTT cue. Verified injected D-pad navigation, pause, connected reauthorization, resume after a seek, focus restoration and reservation cleanup. The disposable package and reverse port were removed. The regular installation was unchanged.

Production publishers, physical phones, tablets, remote buttons and audible playback remain unverified. Follow the [compatibility guide](docs/providers.md#android-addon-compatibility) for the supported HTTPS subset.

## Goal 8 · Debrid integrations

Both Android libraries now support [debrid accounts](README.md#watch-debrid-cloud-files-on-android). Real-Debrid uses device approval and token renewal. AllDebrid, Premiumize and TorBox use personal API keys. The encrypted device registry separates local and connected accounts. Users can inspect plans and expiry, check access, change priority, disable or remove an account, browse cloud files and resume playback. Connected players use existing server and Dashboard playback limits. No migration is required.

Passed 70 repository tests, 231 regular Android JVM tests, four separate HTTPS contracts and one opt-in AllDebrid public demo check. The debug APK built and lint reported zero errors and five existing warnings. The unrelated Xtream benchmark and six personal media server checks were skipped. Inspected simulated phone, tablet and TV layouts. The contracts covered expired credentials, rate limits, redirects, file changes, missing sources, priority, token rotation, account isolation and separate progress. The AllDebrid demo returned account details, a ready library and file metadata.

Both phases of `npm run test:tv -- debrid` passed on the Android 11 Shield. All four adapters played synthetic H.264 MP4 through loopback provider fixtures. Injected D-pad and media keys exercised navigation, pause, connected reauthorization, resume, focus restoration and combined browsing. The server verified slot cleanup. Confirmed removal of the temporary APK and reverse port. The regular installation was unchanged.

Live credentials and authorized playback still need verification for all four providers. Use the [provider checklist](docs/platforms.md#android-debrid-checks) on a personal test account, then check physical phones, tablets, remote buttons and audible playback.

## Goal 9 · Local and network media

Both Android libraries now support [Media folders](README.md#watch-media-folders-on-android) from device or USB storage, signed SMB shares and HTTPS WebDAV collections. Android keeps read grants, encrypted credentials and a private folder index. Users can scan, cancel, browse, play, resume, update sign-in and remove a folder. Resume positions stay on the device, scoped to the library, root, document ID or relative path and reported size. Connected local, USB and SMB playback needs the updated [server route](docs/api.md). WebDAV uses the existing origin reservation. No migration is required.

Passed 71 repository tests, 54 server tests on disposable PostgreSQL 18.7 and the Android debug build. Lint reported zero errors and five existing version warnings. The Gradle run passed 240 tests including real Samba and WsgiDAV reads. The four HTTPS contracts passed separately. The unrelated Xtream benchmark, AllDebrid demo and six media server checks were skipped. Inspected simulated phone, tablet and TV screens. Verified atomic replacement, duplicate suppression, database reopening, isolation, removal, grant loss during playback, rejected credentials, malformed responses, unsafe links and ranged reads.

Both phases of `npm run test:tv -- folders` passed on the Android 11 Shield with the optional Samba fixture. The isolated APK played synthetic H.264 MP4 files through a private document provider, signed Samba 4.22.10 and a loopback WebDAV fixture. Injected D-pad and media keys verified pause, reauthorization, seeking, resuming after rescan and focus restoration. The tests cancelled an in-flight scan, simulated drive removal, revoked and restored the persistent read grant, dropped the WebDAV connection inside a subfolder, retried and updated credentials without duplicate roots. The host verified slot cleanup. Removed the test APK, reverse forwards and disposable services. The regular Shield installation was unchanged.

The [hardware checklist](docs/platforms.md#android-media-folder-checks) still needs a physical USB drive, the system picker, touch hardware, a physical remote, audible playback and a NAS over the LAN. Network and file support is limited to the [documented subset](docs/providers.md#android-media-folders).

## Goal 10 · Metadata and unified library

Both Android modes have a [Unified library](README.md#choose-a-version-on-android). Refresh indexes playlist videos, scanned folders and media server versions. Addon videos and cloud files are linked individually. Android preserves source references and progress, supports manual corrections and ranks automatic playback by the preferred resolution. Indexing connected playlists requires the [version endpoint](docs/api.md#video-versions). No migration or Dashboard setting is needed.

[Metadata providers](docs/providers.md#android-video-metadata) support on-demand TMDB, TheTVDB, Fanart.tv and licensed IMDb gateway requests. Encrypted metadata, one image per work, credentials, corrections and source preferences are scoped to this library on this device. Cross-device matching and settings sync remain open. Different ID schemes can need manual matching. A same-name, same-year collision can require **Keep separate**.

Passed 72 repository tests, 55 server tests on disposable PostgreSQL 18.7 and the Android debug build. Lint reported zero errors and five existing version warnings. The Gradle run passed 250 tests. Of 15 opt-in skips, all five HTTPS contracts passed separately. The Xtream benchmark, AllDebrid demo, two network folder tests and six live media server tests were omitted in this run. Inspected simulated phone, tablet and TV screens. Verified remakes, ambiguous searches, episode coordinates, multiple server files, removal, rollback, persistence across refresh and reopening, and isolation of credentials and corrections. The [100,000-version test](docs/performance.md#android-unified-library-paging) passed on the host.

Both phases of `npm run test:tv -- unified` passed on the Android 11 Shield. Injected D-pad keys and synthetic MP4s exercised automatic and manual playback, focus restoration, corrections and resume after refresh. Verified removal of the temporary APK and reverse port. The regular installation was unchanged.

The four metadata integrations passed synthetic HTTPS contracts. No live credentials or licensed IMDb gateway were available. Live provider responses, attribution and cache permissions for deployment, physical touch devices, physical remote operation and audible playback still need [verification](docs/platforms.md#android-unified-library-checks).

## Goal 11 · Discovery and interface

Both libraries now offer [Discover](README.md#discover-on-android) from Home. Android upgrades its private unified index to schema 2. Update Nuvora Server and refresh to include the scoped series digest for tagged playlists. No server migration or Dashboard change is required. Movie, show, season and episode pages support available artwork, synopsis, credits and external trailer links. The existing playback adapters recheck sources. Local watchlists and named collections persist independently of source availability and remain separate per library. Recommendations use these selections on the device.

The debug APK built and lint reported zero errors and five existing version warnings. Passed 72 repository tests, 55 tests on disposable PostgreSQL, 261 regular Android JVM tests and five separate HTTPS contracts. The other ten opt-in tests cover unrelated Xtream, debrid, network folders and live media servers. Reviewed simulated phone, tablet and TV layouts including 180% text at 320 dp. The [100,000-version test](docs/performance.md#discover-queries) exposed an expensive recommendation query. Replacing per-row scoring with bounded candidate reads fixed it.

Both modes passed `npm run test:tv -- unified` on the Android 11 Shield. Synthetic video and injected keys covered automatic and manual version playback, progress after refresh, a second season, episode playback, watchlist edits and return focus. Verified removal of the temporary package and reverse port. The regular installation was unchanged.

The four TMDB charts and extended metadata requests passed synthetic HTTPS tests. No authorized live TMDB token, physical phone or tablet was available. External trailer playback, live credits and artwork, physical input and audible output still need [verification](docs/platforms.md#android-discovery-checks).

## Android catalog and live TV

The pre-Goal 12 redesign covers standalone and connected Android. Home, Movies, Series and Search browse Cinemeta with no metadata key. Watch checks indexed versions, enabled streaming addons and linked cloud libraries. Settings groups account controls, playback, playlists and other sources. Playlist import now separates content selection from reversible group visibility. A custom selection excludes new groups on refresh. Xtream saves show records first and expands episodes by show. Update Nuvora Server for migration 30. Standalone Android and the device index upgrade to schemas 18 and 3.

The guide opens before playback. The playlist and group sidebar, automatic artwork, XMLTV discovery, long-press actions and one-press tuning share the existing guide and playback permissions. Fullscreen video keeps source proportions by default. Broadcast controls hide, and playback statistics distinguish signalled formats from device capabilities.

Repository checks passed all 73 tests. The Android debug build and JVM suite passed with 268 tests run and 15 fixture-dependent cases skipped in the normal run. Lint reported zero errors and five version warnings. The separate loopback Android HTTPS suite exercised whole Xtream publication, poster retrieval, lazy episode append, reversible selection and earlier provider and policy cases. Public Cinemeta probes confirmed genre, paging, year, search, metadata and poster responses. Rendered Android tests cover the empty-library series flow on phone, tablet and TV and verify that an episode has height and accepts focus. The isolated TV guide refresh suite loaded synthetic catalog artwork, focused a series poster and an episode, checked the unavailable message and restored Home in both modes. It decoded synthetic live video in both libraries. It checked automatic guide changes, fullscreen bounds, hidden controls, remote reveal, restored focus and stale playback refusal.

Live account credentials, full-size provider throughput, physical phones and tablets, supported Dolby Vision media and production addon and cloud results remain unverified. Catalog sorting is per page. Cloud discovery stops after 100 pages per account and reports partial results. A duplicate stream can belong to multiple groups and shows one enabled label at a time.

## Android catalog artwork, scrolling and playlist order

Home artwork stalled behind startup indexing and MetaHub’s new image redirect. Browsing now loads catalog art independently of source scans, and the image client accepts the same resource on the expected HTTPS host. Watch and manual refresh still check sources. Movies, Series and Search use the provider catalog. Settings holds Playback sources, Radio and Collections. The login screen offers Offline mode alongside sign-in and pairing. Lists append as touch or TV focus approaches the end, preserving the current selection. Guide updates retain listings across batches.

Live TV and group settings follow first appearance in M3U and provider category order in Xtream and portal playlists. Offline mode upgrades to SQLite 19. Connected mode needs Nuvora Server migration 31. Refresh existing playlists once to capture explicit provider positions. No production server was deployed.

Passed 73 repository tests, 270 Android JVM tests and five separate HTTPS tests. Fifteen conditional cases were skipped in the regular Android run. Debug build and lint succeeded with five version warnings. Synthetic checks covered nonalphabetical groups across batches, refresh, visibility and catalog scrolling. On an Android 11 SHIELD, verified real Home posters and backdrop, D-pad navigation past 50 series, episode details and Back focus. Installed the final debug APK in place, verified its checksum against the build and checked login and Home again. Physical phone and tablet, authenticated provider feeds and the separate isolated TV automation suite were not exercised in this pass.

## Android browsing, playback and guide recovery

Android shows loading placeholders, searches after a pause in typing, filters playlist groups and restores sidebar focus. Series uses horizontal season and episode rows and skips season zero. Watch shows each source's progress and playable matches as they arrive, with a 15-second limit and retry. Connected group filtering and narrower playback lookups require the updated Nuvora Server. No production server was deployed.

Offline mode imports new playlists with fewer database operations and recovers missing linked guides in the background. The [named playlist benchmark](docs/performance.md#android-named-playlist-import) imported 100,000 synthetic channels in 5.46 seconds on the host, excluding downloads and guide processing. On an Android 11 SHIELD, confirmed that an existing playlist recovered programme titles, times and descriptions for multiple channels. Some channels still lacked listings. Watch offered a matching playlist source within three seconds without starting playback.

Passed 73 repository tests, 274 Android JVM tests and five separate HTTPS tests. Fifteen conditional cases were skipped in the regular Android run. Debug build and lint succeeded with five version warnings. The isolated SHIELD guide checks passed in Offline and connected modes, including episode navigation, sidebar focus, guide refresh, the paused channel and group card, Back dismissal and D-pad tuning past a hidden channel. Installed the final debug APK in place and verified its checksum. Touch swipes were tested with synthetic input. Physical phones and tablets and authenticated addon and debrid playback remain unverified.

## 2026-12-19 · Android playback, resume and playlist management

Continue watching leads Home with episode stills where available. Selecting a card opens catalog details at the saved season. New checkpoints are encrypted per library. Older playlist entries can recover details from an exact title and year. Watch groups matches by source. Linked debrid accounts check personal files, and additional streaming sources use separately installed addons. Upgrades remove provider IDs and usernames from account records and rebuild old cloud labels and search terms.

Compact bottom controls show the active stream formats. Catalog episodes reopen source selection and playlist episodes use the new scoped episode query. The mini guide and Multiview can browse other playlists and groups. Guide totals reflect active filters. Update Nuvora Server for the connected API changes. Playlist and guide schedules support independent 1–24 hour intervals where a link is available. The [playlist benchmark](docs/performance.md#android-named-playlist-import) covers local import and removal with synthetic data.

Passed 73 repository tests, 281 regular Android JVM tests and five separate HTTPS tests. Fifteen conditional cases were skipped in the regular run. Debug build and lint succeeded with five existing version warnings. On the Android 11 SHIELD, isolated Offline and connected runs verified playback speed against the media clock, season selection, episode completion, guide refresh, D-pad switching, mini guide selection and live stream details. Both modes also passed Multiview selection, two simultaneous decoders, audio switching, recovery and backup playback. The local editor persisted individual and All groups changes across 1,000 channels. The reported group error could not be reproduced with these fixtures. Installed the standard debug APK in place, verified the installed SHA-256 checksum and confirmed that the welcome screen loaded.

Physical phone and tablet checks, real provider credentials, third-party addon playback, HDMI passthrough speed changes and real multi-hour background scheduling remain unverified. Goal 12 remains separate.

## 2026-12-19 · Android navigation, source selection and playback recovery

Home links saved titles to My list and shows checkpoint progress when duration is known. The separate Info action is gone. Catalog pages and details use bounded, scope-aware memory caches. The source picker keeps an All tab, independent addon tabs and per-source results while other providers finish. The guide coalesces repeated page requests. The foreground worker checks the persisted due times of the current library and shares the scheduled worker’s exclusion rules.

The video controls use one bottom layout with explicit focus paths, one playback settings menu and a horizontal season and episode picker. Unsupported audio decoding at nonstandard speeds falls back to normal playback. Addon media checks redirect destinations and can recover when a link without an extension resolves to HLS. Live playback distinguishes rebuffering from startup and retries sustained stalls at the live edge.

Passed 73 repository tests, 285 regular Android JVM tests and five HTTPS integration tests. Fifteen conditional cases were skipped in the regular run. Android debug build and lint passed with five version warnings. Synthetic Android 11 SHIELD checks covered held guide keys, season changes, AAC playback rates, redirected MP4 with subtitles, resume and redirected HLS in Offline and connected modes. The connected series check passed separately after the combined run was interrupted. Offline testing also recovered from an HLS segment that kept its socket open without delivering playable data. Installed the standard debug APK in place, verified identical installed and built SHA-256 digests and confirmed the app remained in the foreground.

Commercial provider links, actual HDMI passthrough formats, physical phones and tablets and multi-hour background scheduling still need live verification. Goal 12 remains separate.

## 2026-12-19 · Episode progress bars

The series page and in-player episode picker use the same progress bar as Home. Catalog progress persists per library, show and episode in encrypted device storage. The playing episode updates while the picker is open. Completed episodes show a full bar. Partial bars require a known duration. Playlist episodes use existing playback records, with additional fields from the updated Connect endpoint.

Passed 73 repository tests and 287 regular Android JVM tests with 15 conditional skips. Tests covered independent episode progress, clearing, reopen, scope isolation, the series card and the moving in-player bar. Android debug build and lint passed with five version warnings. The physical SHIELD had the player open, so the new hardware test and in-place update were deferred. No server deployment was performed.

## Android · Offline playlist and guide refresh

SQLite schema 20 stores feed fingerprints and counts in the publication transaction. Unchanged refreshes retain rows, changed guides reconcile listings in blocks and initial imports batch metadata and search updates. The first refresh of an existing installation seeds each fingerprint. Named playlists still publish atomically. A changed catalog still replaces membership, and provider conversion and network transfers still run.

Passed 73 repository tests, 292 regular Android JVM tests and five HTTPS tests. Fifteen conditional tests were skipped in the regular run. Android debug build and lint passed with five version warnings. Verified rollback, duplicate listings, search, manual mapping changes, changed content types, group choices, progress and favorites. The Android 11 SHIELD passed standalone `guide-refresh` and `catalog` with active playback, cancellation and synthetic feeds. See [measurements](docs/performance.md#offline-playlist-and-xmltv-refresh). A separate disposable hardware benchmark exercised a large authorized provider feed before the final metadata batching change. The installed debug APK checksum matched the build. Large changed catalogs, low-storage behavior and phone and tablet timings still need hardware coverage.

## Android · Live HLS buffering

Reproduced repeated pauses with two adjacent late segments on a synthetic rolling channel. The main player and Multiview now choose a segment farther from the live edge where the window permits. Automatic keeps the normal startup threshold and refills more after a stall. Quick start retains the original positioning. See the [SHIELD measurements](docs/performance.md#android-live-playback-under-delayed-hls-delivery) for delay and recovery tradeoffs.

Automatic now prefers continuous MPEG-TS for the primary player on supported, linked Offline Xtream channels. Verified the alternative against an authorized feed and tested automatic HLS fallback when a synthetic provider rejected TS. Existing saved URLs remain unchanged.

Passed 73 repository tests, 294 regular Android JVM tests and five HTTPS tests. Fifteen conditional JVM cases were skipped. Android debug build and lint passed with five version warnings. Standalone SHIELD `catalog`, `xtream` and `advanced` passed during development, including delayed HLS delivery, reconnect, fallback, dual video and background audio. A later authorized channel test captured a stalled segment loader reading a chunked HTTP error while the manifest kept advancing. Direct HLS now closes failed response bodies before Media3 retries. The synthetic hardware test covers that failure separately from delivery delays. Connected and mobile hardware coverage remains outstanding.

## Android · Stream type and continuous live bitrate

Playback statistics show the active stream type and reported or estimated bitrate. The live controls use the same bitrate reading. On Android 11 SHIELD, the standalone `xtream` suite identified MP4 and showed approximately 1.84 Mbps on an open synthetic MPEG-TS response and 1.82 Mbps after a rejected TS request fell back to HLS. Both live readings appeared in the controls and statistics. The debug update launched and its installed checksum matched the build.

Passed 73 repository tests, 296 regular Android JVM tests and five HTTPS tests. Fifteen conditional JVM cases were skipped. Debug build and lint passed with five version warnings. Real provider bitrate accuracy, connected playback and physical phones and tablets remain unverified for this change.

## Android · MPEG-DASH, live formats and group selection

Android plays clear DASH manifests and displays MPEG-DASH in playback statistics. The stream menu uses provider-advertised Xtream formats or [declared M3U alternatives](docs/providers.md#android-dash-and-format-selection). The device stores the selected format by library account and channel. Automatic clears that choice. Connected libraries require the updated server for alternatives. DRM is outside this change.

On Android 11 SHIELD the standalone `xtream` test rendered synthetic TS, HLS and DASH, reopened on DASH, returned to Automatic and exercised HLS fallback. The guide and mini guide focused group 78. Multiview selected group 74 and restored it separately on reopen. Installed the debug APK in place, verified the checksum and launched it.

Passed 75 repository tests, 298 regular Android JVM tests and five HTTPS tests. Fifteen conditional JVM tests were skipped. Android build and lint passed with five version warnings. Connected playback was tested at the API boundary. Connected hardware, dynamic live MPDs, commercial providers and touch devices remain unverified.

## Goal 12 · Connected sync foundation

Server migration 32 adds account change cursors, idempotent writes, deletion markers, policy and scheduled refresh leases. Android unified schema 6 stores pending operations alongside encrypted catalog data. Two Android clients with separate SQLite files connected over fixture HTTPS, queued independent edits and reopened one database before reconciling. Verified arrival order, retention of distinct edits and watchlist transfer. Repository checks passed 76 tests. Android debug build, lint (five version warnings), 298 regular JVM cases and six HTTPS tests passed. Sixteen conditional tests skipped in the regular run. Hardware and backup qualification remain separate.

Dashboard backup milestone passed the repository suite (77 tests) and Chrome end-to-end checks. A disposable embedded server verified incorrect passphrase handling, restricted routes, source restoration, daily scheduling and rollback on a missing target. Production PostgreSQL restore, large libraries and cross-host deployment need separate verification.

## Goal 12 · Provider transfer and Offline recovery

Implemented opt-in passphrase transfer, encrypted Offline archives, folder scheduling, account-scoped provider descriptions and ordering, episode progress, matching corrections and queued media updates. Server recovery includes saved lists, appearance groups, templates, playlist handles and mapped refresh preferences. Backup tests exercised permission failures, retention, recovery copies, replacement safeguards and rollback after partial database changes. No personal playlist or live provider account was used.

Passed 77 repository tests, Dashboard Chrome end-to-end checks, Android debug assembly and lint with five version warnings, 302 regular JVM tests and six HTTPS tests. Sixteen conditional tests skipped in the regular run. Two databases verified offline conflict handling, persisted edits, invalid record isolation, vault round trip, collection rename and deletion, matches and stale progress after reset.

Both isolated Android 11 SHIELD cases passed. The final Offline test restored encrypted settings, a playable fixture link and favorite. In the connected case another session observed the SHIELD edit and its change reached the TV in 128 ms over the forwarded fixture connection. This is one local observation. The regular APK was left untouched.

Open qualification includes physical phone and tablet checks, folder access and multi-day scheduling, large libraries, real credential revalidation and independent PostgreSQL migration across hosts. Offline recovery spans Android preferences and multiple databases. Use the recovery file after an interrupted import. See [backup limits](docs/backups.md).

## 2026-12-19 · Android playback statistics and TV menu

Separated stream delivery, container, video codec and source video format. Profile reporting uses Dolby Vision codec tags, Android HDR10+ frame data and bounded checks of clear HEVC keyframes. Unknown color information shows an explicit SDR assumption. The network samples and advertised decoder capabilities have clearer names. The TV playback options window no longer animates or dims the whole video.

The isolated SHIELD Xtream test verified a progressive MP4, an HLS movie with MPEG-TS segments, a DASH episode with MP4 segments, live HLS, continuous MPEG-TS, DASH and switching. Across 22 repeated opens with moving patterns, focus arrived in 80–145 ms and PixelCopy found a new picture at the first check after opening (122–125 ms). The intermittent multi-second picture freeze did not reproduce before or after removing window effects. HDMI output and real provider conditions still need verification.

The isolated standalone output suite passed. Nine more menu checks with HEVC, VP9 and synthetic HDR10+ showed motion after opening and stable display modes. The SHIELD identified HEVC with HDR10+ Profile A while Android listed HDR10 for the display and HDR10+ for a VP9 decoder. FFprobe independently confirmed ST 2094-40 in the test pattern. Profile B and Dolby Vision tags have JVM coverage.

Android debug assembly, 306 JVM tests and 77 repository tests passed. Sixteen conditional Android tests skipped. Lint reported five version warnings and no errors. The isolated APK leaves the regular installation unchanged. Physical phones, tablets and actual Dolby Vision output remain untested.

## 2026-12-19 · Player info card color format

Live and on-demand cards show the source color format next to the codec, using the same metadata and SDR fallback as statistics. The card omits profile details. Debug assembly and 307 Android JVM tests passed, with 16 conditional skips. Lint reported five version warnings and no errors. This card change has not been installed or tested on physical devices.

## 2026-12-19 · Live backup selection across playlists

Choose backup stream now uses the shared playlist and group browser. The backup picker remembers its own selection independently from Multiview and the mini guide. Saving a backup leaves playback and the guide unchanged. A successful switch follows the saved selection after rechecking visibility and authorization.

Android debug assembly, 309 JVM tests and six HTTPS tests passed. Sixteen conditional tests skipped in the regular run. Lint reported five version warnings and no errors. Robolectric verified the TV picker, check mark and focus restoration in group 74. Offline checks rejected a disabled playlist even when another list shared the feed. A connected account switched across playlists with a one-stream limit. Physical device verification of this change is pending.

## 2026-12-19 · Live TV info card

Android shows the playlist and group above the channel name. Offline and connected guide reads return the selected source name even when there are no listings. Older servers can omit the name. On TV the card opens with Pause focused. Up and Down navigate the card until Back or the timeout returns focus to the video. Channel changes from the hidden controls keep the card closed.

The debug APK built. All 77 repository tests, 310 Android JVM tests and six HTTPS tests passed. The regular Android run skipped 16 conditional tests. Lint reported five warnings and no errors. Robolectric covered shared channels, remote navigation, Back, tuning, reopening and timeout. The updated isolated TV checks compiled. The first build was installed on the SHIELD.

### Follow-up · Initial focus only

Restored the original live channel shortcuts, control timeout, panel dismissal and focus traversal. When the card is visible on a normal TV tune, its Pause button gets initial focus. Quiet channel changes still go straight to the video. The playlist and group stay on the card.

The corrected debug APK built, 310 Android JVM tests passed and 16 conditional tests skipped. Lint reported five warnings and no errors. The focus regression test also checks that the video remains eligible for focus. Installed in place on the SHIELD and verified the APK hash and retained data directories. Physical D-pad behavior still needs a hands-on check.

### Follow-up · Fullscreen live loading

Removed the intermediate channel title and on-screen exit button during live tuning. The fullscreen player and pending tune now share the centered opening message. Remote Back still cancels. Recovery controls appear only on failure. The info card keeps initial focus on Pause.

The Android regression test failed on the old loading controls and passed after the change. Debug assembly and 310 JVM tests passed, with 16 conditional skips. Lint reported five warnings and no errors. Installed on the SHIELD and verified the APK hash and retained app data directories. Live playback with the physical remote was not exercised.

### Follow-up · Restore live tuning and keep playback running

Restored the original loading view, layout and system bar behavior. A normal TV tune gives the visible card initial focus on Pause. Quiet switching and the original timeout are unchanged. The playlist and group label remains.

A forced SQLite failure while saving Recent channels reproduced the reported Offline mode error even after restoring the loading view. Live history write failures now leave playback running. Session failures still terminate playback. The original exception on the personal playlist was not captured.

The debug APK built. All 77 repository tests, 311 Android JVM tests and six HTTPS tests passed. The regular Android run skipped 16 conditional tests. Lint reported five warnings and no errors. The broader standalone live TV suite stopped in its logo and channel order setup before playback. The separate `npm run test:tv -- live-focus standalone` check passed on SHIELD using a disposable library. It verified Pause focus, Up within controls, ten seconds of video after a forced history write failure, automatic dismissal, quiet switching and history on the second station. Installed the regular APK in place, verified its hash and retained the existing data directories. Personal streams were not tested.

### Follow-up · Open live TV directly

The previous restoration still displayed a separate opening page. Removing it kept the guide visible while resolving a channel but also hid the usual player text. The follow-up below restores that text. A failed tune still offers recovery controls. The decoder releases on channel changes, and the initial card focus and quiet switching behavior remain unchanged.

The extended `live-focus` check failed on the previous build. On SHIELD it now observed only the player when opening and switching synthetic channels, verified the card and D-pad behavior, and returned to the guide. The debug build, 77 repository tests and 311 Android JVM tests passed. Sixteen conditional tests skipped. Lint reported five warnings and no errors. Installed the APK in place and verified the installed hash and retained app data directories. Personal streams and physical touch devices were not tested.

### Follow-up · Restore the normal player text

Restored the original centered “Opening stream…” status inside the player. The separate tuning page stays removed. The isolated SHIELD `live-focus` check verified the text appeared inside the player and cleared on playback for both synthetic stations. It also checked the direct transitions, initial card focus and quiet switching. The debug build, 77 repository tests and 311 Android JVM tests passed. Sixteen conditional tests skipped. Lint reported five warnings and no errors. Updated the regular SHIELD app in place and verified the APK hash and retained data directories. Personal channels and physical touch devices were not tested.

## Goal 13 · Customization

Android now offers saved themes, personal backgrounds, editable Home and navigation, guide preferences and screen-specific remote mappings. Connected devices follow the account layout or keep an independent copy. Offline settings are isolated. Existing row order remains the starting point. Continue Watching stays first when enabled. See [Customize Android](README.md#customize-android) for controls, limits and recovery.

Nuvora Server migration 33 provides versioned Dashboard settings templates, group and server defaults and sync version 2. Administrator locks override device layouts. A server library rebuild remaps member shortcuts and startup channel IDs. Template operations, conflicts, permissions, backup restore, account isolation and policy changes have automated coverage.

The debug APK built. All 77 repository tests passed, with 320 Android JVM tests passed and 16 conditional skips. Six Android HTTPS contracts passed separately. Lint reported five toolchain and dependency warnings and no errors. The Chrome Dashboard run included creating and applying a template. Editor tests exercised Apply, Cancel and Reset on simulated phone, tablet and TV layouts.

The [isolated SHIELD checks](docs/platforms.md#android-customization-checks) passed for Offline and connected sync, a custom catalog row, mapped red key, five-second Back recovery and encrypted restore. A second session changed sidebar position and playback preferences in 124 ms including the fixture request. The Live TV check retained the in-player opening text, initial info card focus and quiet switching. The disposable package was removed. The regular APK and personal playlists were left alone.

Median software draw time over seven warm draws was 32.33 ms on default Home and 4.86 ms with one shelf and no backdrop. The two-channel guide measured 1.95 ms with default styling and 1.58 ms in compact mode. These samples cover different content and exclude loading, decoding and hardware composition. Full-library performance, live provider combinations, physical touch devices, Android 12+ wallpaper blur and a production upgrade remain unverified.

### Follow-up · Movie progress bars

The Goal 13 APK was installed in place on SHIELD. The installed hash matched and the app data directories were retained. The subsequent movie bar build is local only.

Android now displays the same progress bar on movie posters, custom rows, Home features and movie details. The existing progress bar setting controls visibility. A finished movie keeps its full bar without a resume action. A partial bar requires a known runtime. The encrypted per-library fraction store also covers movies, with page-sized reads off the UI thread. Older resume entries still supply partial progress. Previously discarded completion records cannot be reconstructed locally.

The debug build, 77 repository tests, 321 Android JVM tests and six separate Android HTTPS contracts passed. Sixteen conditional tests skipped. Lint reported five warnings and no errors. Checks covered movie completion, resets, library isolation, recycled TV cards, phone visibility settings and two-client sync. Reviewed the simulated phone detail view. Physical devices were not tested for this change.

## 2026-12-19 · Family profiles and managed providers

Schemas 34 and 35 add profiles, grants, selection, PINs, policy, encrypted connections and playback routing. Server media, history and sync state are profile-owned. Dashboard supports assignment, preference review, defaults, locks, connection management and password-confirmed reveal. Android adds Offline profiles, a connected picker, a searchable full-screen settings grid and managed sources. The browser library also requires a selected profile. See [family setup and provider coverage](docs/family.md).

Verified on Node 24 with 80 passing tests in npm run check and the Chrome workflow. Browser checks include creating a protected profile, granting Watch, applying a setting, saving a connection and requiring reselection after reload. Synthetic private-network fixtures exercised Jellyfin episode indexing, full relay with authentication, addon selection, TMDB-style metadata, XMLTV, HLS, byte ranges, capacity, disabling and revocation. Direct approval, profile isolation, encrypted credential restore and exclusion from default backups are covered separately.

Android debug build and lint succeeded with five warnings and zero errors. JVM ran 338 tests with 322 passing and 16 conditional skips. All six HTTPS fixture contracts passed separately. The isolated SHIELD sync phases passed Offline and connected switching, wrong and correct PINs, watch-only rights, independent profile settings and returning to the original profile. No regular APK installation. Full TV regression, physical phone and tablet checks, external PostgreSQL, live provider accounts and production proxy load remain unverified.

Scope still open under section 29 includes complete parity for managed debrid providers and media-server features, fully device-direct IPTV indexing, managed artwork, provider-specific redirects, local-only Android sources and file-backed settings. Managed refresh uses each profile's own index. Verify memory, performance and connection limits with large authorized lists. Check remapping of saved stream preferences across server restores. Native device integrations are separate and have no automatic credential migration. The subsequent Dashboard update moved the primary profile shortcuts into Profiles.

## 2026-12-19 · Dashboard navigation and family support

Separated Users, Profiles and Connections into searchable directories with focused editors. Desktop navigation groups customization and server tools. Narrow screens expose them in the menu beside Connections. Profile settings group choices by category and display saved, default and effective values. Connection forms adapt to providers, explain private addresses and routing, and warn before removing assignments. No server API or Android changes.

Node 24 passed npm run check with 80 tests. The Chrome workflow passed with disposable accounts and media, including account and device support, mobile server tools, PIN setup, grants, profile settings, provider switching, saved credential preservation in the edit form and cancelling profile removal from a connection. Inspected dark, light and OLED layouts with phone and desktop viewports. No physical mobile browser, production deployment or real provider credentials were tested for this change.

## 2026-12-19 · Dashboard profile controls and server tools

Moved profile permissions and preferences into Profiles. Users retains account and device actions. Synchronization shows device status. Migration 36 preserves recording and timeshift permissions per profile grant. The Dashboard separates configured addon connections from server-wide Addon policy. Removed appearance groups and appearance templates from the interface, retaining stored rules and compatibility endpoints. Saved settings templates now have individual delete actions.

Backups and Audit log have dedicated pages with schedule summaries, restore previews, dated events and filters. Web screens share outer spacing and a notice about unfinished browser support.

Node 24 passed npm run check with 81 tests, including a schema 35 upgrade using embedded PostgreSQL and profile recording checks. Chrome passed the browser workflow. Verified template deletion after reopening, encrypted backup creation, restore preview, scheduling, audit filters and desktop and phone layouts with synthetic data. No production deployment, external PostgreSQL upgrade, physical phone browser or live provider tests.

## 2026-12-20 · Dashboard provider forms and managed Stalker live TV

Dashboard Connections groups ten providers by purpose and adapts the credential fields, network settings, schedules and stream limits. Sensitive entries can be checked while typing. The administrator reveal action displays labeled values after password confirmation. Provider tests contact the relevant library, feed, manifest or registration endpoint.

Managed Stalker Portal connections use a server-authorized MAC registration, Full proxy and a single playback slot per connection. Refresh reuses the portal catalog across assigned profiles, preserves group order and can publish a configured XMLTV guide. Playback requests a fresh link outside the reservation transaction and releases the slot on failure. Android device imports remain independent.

Node 24 passed npm run check with 83 tests. Synthetic provider checks covered registration verification, denied and expired profiles, incomplete catalogs, guide matching, fresh relay links, capacity, revocation and encrypted backup recovery. Chrome exercised the provider forms, switching, save, credential replacement and password-confirmed reveal at desktop and phone widths. A real operator account, large catalogs, a physical phone browser, SHIELD playback and deployment remain unverified.

## 2026-12-20 · Managed sign-in, downloads and metadata

Dashboard and Android Server connections offer Jellyfin and Emby password exchange, Plex link approval with an HTTPS server picker, and manual tokens under Advanced. Jellyfin and Emby retain encrypted provider sessions without the original password. Plex server selections are encrypted and scoped to the requesting session. Existing routing approvals and profile access checks still apply.

AllDebrid, Premiumize and TorBox index existing videos and recheck file identity before resolving a fresh playback URL. TheTVDB, licensed IMDb gateways, OMDb and Fanart.tv supplement TMDB and Cinemeta title details. Android has provider-specific settings, separate server and device metadata choices, a two-column form on wide screens and device-local OMDb movie and episode lookups.

Node 24 passed all 89 tests with npm run check. Chrome passed the Dashboard workflow. The Android debug APK built, lint reported five existing dependency and target warnings and no errors, and 327 JVM tests passed with 16 conditional skips. All six HTTPS fixture contracts passed separately, including managed sign-in, sharing and disabling metadata across two Android sessions. Reviewed phone and TV form screenshots under Robolectric. Synthetic tests covered rejected passwords, scoped Plex approvals, changed cloud files, relay and direct playback links, encrypted backup restoration and partial metadata failures.

Live provider credentials, large production cloud libraries, real service quotas, physical Android devices and deployment remain unverified. Real-Debrid and custom feed links still depend on refresh. See [managed connections](docs/family.md#managed-connections) and [managed downloads](docs/providers.md#managed-downloads).

## 2026-12-20 · Removing users, profiles and backups

Migration 37 and the Dashboard add separate deletion for regular accounts, profiles and stored backups. Removing a login revokes its sessions and leaves its profiles available for reassignment. Removing a profile ends its playback and removes profile data and profile-only connections. Audit entries retain numeric references after deletion. The current administrator must transfer ownership before removal.

Shared services can include all current and future profiles. Each assignment retains its own visibility. The updater can populate a new index without refreshing existing copies. Full provider backups preserve the assignment mode, and a single-profile restore cannot expand access. Addon host rules are retired. Older Android clients can still read an empty list. Android Settings supports removing an unlocked Offline profile, deleting an individual backup and switching back to app storage.

Node 24 passed all 90 tests with npm run check. The Chrome workflow passed at desktop and mobile widths, including confirmation cancellation, retained profiles, assignment scope and backup removal. Android assembled a debug APK. 328 JVM tests passed with 16 conditional skips, all six local HTTPS contract tests passed separately, and lint reported zero errors and five existing target and dependency warnings. Synthetic checks covered revoked login sessions, preserved progress and favorites, stale revisions, independent visibility, restore scope, missing indexes and isolation of local profiles.

Physical Android storage grants, live provider accounts, the SHIELD and an upgrade of a populated production server remain untested. No deployment or device installation was performed. Before release, rehearse deletion and restore with disposable data and check shared folders on a device using the [family guide](docs/family.md).

## 2026-12-20 · Goal 13.5 · Family logins

Dashboard user creation can grant Watch on existing profiles, create a profile with optional PIN, or omit profile access. Schema 38 associates legacy preference writes explicitly. All 90 Node tests passed with no-access and stale-grant rollback checks. Hardware validation remains open.

## 2026-12-20 · Goal 13.5 · Family recovery

New encrypted server backups include profile UUIDs, PIN requirements and grant descriptions. Reviewed mappings use existing logins. Migration 39 retains detached managed activity by content reference. All 14 focused server checks passed with PIN replacement and reassignment and reconnecting a cloud file. Production recovery remains unverified.

## Family profile settings

Visual profile controls, channel searches and recording preferences passed 90 repository tests, Chrome automation including navigation editing, Android assembly, 328 unit tests and lint with five warnings. Sixteen device or integration cases skipped. Hardware review remains.

## Shared imports and group preferences

Migration 40 covers content selection, group order and optional progress reporting. Verified single-download fan-out, per-profile visibility and ordering, private artwork, redirect and Range playback against LAN fixtures. All 90 Node checks and Android assembly, unit tests and lint passed. Live progress reporting still needs validation with provider accounts.

## Server SMB shares

Verified the Java 17 reader against an isolated Samba fixture with mandatory signing, nested directories, ranges, invalid offsets and revocation. Node checks passed with the separate fixture case skipped in the normal run. The Android HTTPS integration passed. Hardware NAS compatibility still needs review.

## Family connections on Android

Migration 41 enables device indexes for approved Direct playlists and downloads. Media server progress is scoped by profile. Server-indexed Xtream fetches selected sections and expands a show on demand. Android checks access before playing and expires disconnected streams. Verified cross-session activity, a deferred checkpoint, profile group visibility, the renewal deadline, personal progress reporting and encrypted recovery against disposable services. The Dashboard and Android source editors now use managed connections. See [Family setup](docs/family.md) for mode coverage.

Final checks passed on Node 24.22.1. The repository suite passed 94 checks and skipped the separate Samba case. The signed-share fixture passed in its own run. PostgreSQL 18.7 passed 57 server tests. Chrome passed the two-session workflow. The production container started with its Java 17 helper and passed the health check. The Android debug APK assembled and its signature verified. The JVM suite passed 328 tests with 17 skipped. All seven HTTPS contract cases passed in the separate fixture run. Lint reported five version advisories and zero errors.

The SHIELD was playing media, so the isolated TV suite was deferred and the regular APK was left untouched. Physical phone, tablet and TV behavior, large real provider catalogs and provider-specific progress remain unverified. Direct recording is unavailable. Use eligible server-indexed channels for connected recording. No parental controls or production deployment in this milestone.

## Viewer-controlled recording and timeshift

Migration 42 removes recording permissions from accounts, profile grants and playlist items. The Dashboard, API and backup previews no longer offer recording grants. Android ignores legacy playlist flags and supports capture and saved video on Direct playlists. A Direct booking checks the original device catalog, channel fingerprint, active profile and connection revision. Access to the channel and normal playback limits still apply. The recorder supports clear single-rendition HLS with MPEG-TS segments.

Verified the upgrade, watch-only capture, ignored legacy permissions in encrypted backups, lost channel access and provider limits. The repository suite passed 94 checks with the optional SMB fixture skipped. PostgreSQL 18.7 passed 57 server checks. Chrome passed the Dashboard workflow. Android passed 329 JVM tests with 17 skipped and all seven HTTPS fixture cases, including Direct capture, playback and disabled-source rejection. The debug APK signature verified. Lint reported five warnings and zero errors.

All four isolated SHIELD recording phases passed with synthetic untagged channels. Offline and connected playback covered timeshift, instant recording, guide booking, process restart and saved-file decoding. The test now dismisses visible controls before exiting the player. The temporary app was removed and the regular APK was unchanged. Direct recording on physical hardware, real providers, phones, tablets and long-running Android jobs remain unverified.

## Connection routing and adaptive Android recording

Renamed API proxy to Server-managed in Android and the Dashboard. The stored `api` mode still sends catalog requests through Nuvora Server and plays video directly from the provider. The connection details explain the data path and the Dashboard retains the exposure warning.

Android now detects continuous MPEG-TS, clear HLS including master playlists and fragmented MP4, and compatible single-period DASH. Recording and timeshift share the reader, per-track local playlists and a common byte budget. DASH continuity follows media time across sliding timelines. Added the profile quality preference under Recordings → Quality and storage, with server validation and administrator locks. The default is Best. See [supported formats and limits](docs/providers.md#android-recording-formats).

The repository checks passed 94 tests with the optional SMB fixture skipped. Android passed 335 JVM tests with 17 skipped and all seven HTTPS checks. The debug APK signature verified. Lint reported five existing warnings and zero errors. Tested rolling DASH with a synthetic sliding timeline, HLS variant selection, audio and WebVTT playlists, failed and interrupted reads, quota enforcement and restart recovery.

Chrome verified the new Server-managed label, help text and unchanged routing value. All four isolated SHIELD recording phases passed in Offline and connected modes. Synthetic transport streams, fragmented HLS and DASH with separate audio decoded through timeshift and from saved files. Playback kept audio selected and advanced after seeking. Rolling HLS pause and rewind, guide booking, restart and cleanup passed. The test APK was removed and the regular APK was unchanged. Long raw stream handoffs, real provider compatibility, physical phone and tablet playback, and multiple alternate languages on hardware remain unverified.

## Android form retries and LAN access

Android now keeps the open editor and masked input through sign-in, pairing, protected profile and provider request failures. Explicit submissions also cover playlist and file imports, guide and channel changes, device names, metadata and collection edits. Backup creation and preview keep inputs for retry. Session expiry and access loss can still close forms. Drafts are excluded from saved view state.

Added an optional Compose LAN binding alongside loopback. Connect accepts an explicit private IPv4 HTTP origin after a warning. Application checks confine plaintext relay and artwork grants to that server. Direct provider login still requires HTTPS.

Repository checks passed 95 cases with the optional SMB fixture skipped. Android passed 338 JVM cases with 17 skipped, seven isolated HTTPS cases, and lint with five existing version warnings and zero errors. Tested repeated rejected credentials, invalid pairing, consent cancellation, a rejected PIN followed by successful correction, and stale channel edits. Installed the signed debug APK in place on the SHIELD and verified its hash and original installation time. The server and database are healthy, with both server addresses responding on the host. The SHIELD could ping the machine but timed out on the TCP port. Desktop firewall authorization was dismissed. LAN sign-in and proxy playback on hardware remain unverified. No real provider tests were run.

## Single-file Compose and HTTP connections

The development server is on its LAN address at port 8787 using one Compose file. The database container and named volumes were retained. Confirmed the configured origin, health endpoint and container health and checked that port 3000 was no longer listening. See [testing with real data](docs/deployment.md#testing-with-real-data-via-compose). The operator handles UFW. Wait for explicit readiness before testing the SHIELD or using real data.

Android and Dashboard accept manual HTTP connections with warnings. Provider LAN permission and direct credential exposure remain separate controls. HTTP relay grants stay on their original server. Tested HTTP form cancellation, a loopback HTTP provider, scheme and origin restrictions, and the Dashboard warning using disposable fixtures.

Repository checks passed 96 cases with the optional SMB fixture skipped. Browser checks passed. The Android debug APK built, 339 JVM cases passed with 17 skipped, lint reported five existing warnings and seven isolated HTTPS contract cases passed. No APK installation, real-provider checks or SHIELD playback tests in this change.

## Local Dashboard alongside Android

Compose keeps localhost:8787 and 127.0.0.1:8787 available when NUVORA_HOST adds the TV-facing address. HTTP writes and synchronization check the browser origin against the requested host and port. Verified the loopback-only Compose default, the two active bindings and all three health URLs on the host. The database container stayed running. Repository checks passed 96 cases with the optional SMB fixture skipped. Browser checks passed with disposable data. UFW, SHIELD and real provider tests remain with the operator until readiness is confirmed.

## Xtream account verification

Changed server connection checks to verify the Xtream player API before considering an M3U export. Account checks and catalog imports share validation for login, status and expiry. Credential failures and access refusals stop the import. Dashboard test and refresh errors use fixed descriptions without private URLs or provider response text. Legacy checks verify a bounded M3U prefix, including split reads.

A scheduled refresh identified an oversized Xtream response. The importer now streams catalog arrays into the existing staged batches. A generated response over 64 MiB verified incremental processing. Malformed arrays, oversized entries, nested fields and fragmented UTF-8 have regression coverage. Repository checks passed 100 cases with the optional SMB fixture skipped.

The host and container resolved the reported site to the same private address and received a valid HTTPS homepage. LAN access was enabled. The automatic refresh passed the download stage with streaming enabled and reached database publication. No manual requests using a saved account, playback or forced imports were performed.

## Large playlist publication

The first large catalog reached the group selection query with statistics from a much smaller playlist. A disposable 10,000-entry reproduction took 11.6 seconds with a one-row estimate and 20 ms after updating planner statistics. Bulk imports now analyze the affected tables before applying groups. A fresh database regression covers existing group selections and verifies 1,000 visible entries out of 10,000. These query timings exclude download, staging and the rest of the transaction. The stalled publication query was canceled and its transaction rolled back. After the fix the normal retry published the complete playlist, then reported a separate XMLTV error. The repository suite passed 101 cases with one optional fixture skipped.

## Managed XMLTV retry

The server now accepts the conventional inert XMLTV declaration, minute precision and common timezone formats. It skips malformed programme intervals, preserves valid UTF-8 when truncating text and continues to reject external or internal DTD definitions. A failed guide leaves the already committed playlist timestamp intact. Repository checks passed 104 cases, including timestamp preservation, with the optional SMB fixture skipped. The deployed service’s scheduled retry completed both catalog and guide publication. Verified saved refresh timestamps, nonempty programme counts, cleared error state and service health. No playback or manual authenticated check was run.

## Family verification on SHIELD and Jellyfin source matching

The authorized SHIELD reached the Compose service over the LAN before and after the server update. All six provider checks passed. Verified guide listings, Home posters, a short server-managed Xtream channel playback near 50 fps over the measured interval, return to the guide and release of the reservation. Four out of five sampled logo requests returned images. One returned HTTP 502. The imported guide contained no programme artwork.

A Jellyfin movie present in the index was absent from the source picker. The server now requests provider IDs from Jellyfin and Emby and preserves supported movie and TVDB episode IDs. The activity key stays independent of that enrichment. The synthetic profile test reproduced the missing ID and passed after the change. Repository checks passed 104 tests with one optional fixture skipped.

Deployed the server without replacing the database or APK. Jellyfin refreshed in 2.8 seconds and the movie appeared in its own source tab. Verified playback, a saved checkpoint, resuming from the same source, an advancing checkpoint, Continue Watching first on Home and no outstanding reservations. Used the open profile. Fresh sign-in, episodes without TVDB IDs, playback through individual addons, Emby, long sessions, audio quality and other physical devices remain unverified in this run.

## 2026-12-21 · Connected playback and guide follow-up

Deployed schema 43 on the existing Compose database and updated the regular SHIELD APK in place. Verified the installed hash and health from both the host and the TV. One Jellyfin refresh took 2.1 seconds. All 56 movies and 1,930 regular episodes have catalog identifiers after adding the series ID and episode coordinates fallback. Two season-zero entries remain excluded. Physical Emby and individual episode playback still need verification.

The tested XMLTV feed supplied no programme images. Verified a poster lookup and download from the visible profile library and a populated SHIELD guide preview. Ambiguous titles are skipped. A failed provider logo can still return HTTP 502, so the guide also has a local station badge. There is no external programme title search. A live test measured 9,973 frames over 199.6 seconds with a largest observed gap of 150 ms.

Verified movie playback on the updated SHIELD with three of four managed addons. One required an alternate HTTPS result because its HLS delivery hostname resolved to loopback on the TV. Extensionless manifest detection ran, but successful playback of that split-host HLS stream remains unverified. The fourth returned an IP refusal and no playable results. Verified the refusal message in the picker. Switching sources kept one Continue Watching card and advanced the resume time. Returned to Home with zero playback reservations. No DNS or routing changes.

Repository checks passed 104 tests with one optional fixture skipped. Android passed 340 JVM tests with 17 skipped, seven isolated HTTPS cases, APK assembly and lint with five existing warnings. Audio quality, long movie sessions and a second device remain unverified.

## 2026-12-21 · Source picker and Live TV settings

The shared version search no longer creates a generic Playlist tab. Matching playlists get named tabs. Version responses now carry group, runtime and managed routing information without a schema change or another provider request. Direct media server versions include available track and size information and keep the selected file ID for playback. Live TV settings filter non-playlist libraries out of the list and reorder editor, preserving their original positions in the full order. Dashboard guide selectors also exclude these libraries.

Repository checks passed 104 tests with one optional fixture skipped. Android passed 343 JVM cases with 17 skipped, seven isolated HTTPS cases, APK assembly and lint with five existing warnings. Reviewed phone and TV source picker renders with synthetic sources. The Dashboard build passed. Interactive Dashboard checks and hardware playback of individual Direct versions remain open.

Deployed `bd588af` using Compose and an in-place SHIELD APK update. PostgreSQL stayed online. Verified the running image, APK hash, unchanged first installation time and successful launch. Both containers were healthy. The Dashboard and health endpoint returned HTTP 200 on the host and the SHIELD reached the health endpoint over the LAN. No profile playback was performed during deployment.

The user confirmed Direct routing restored the fourth addon with the PC VPN active. The other addon's HLS delivery hostname resolved to loopback on the SHIELD during the prior test. The cause of that DNS answer remains unknown.

## Video and audio metadata in the Watch picker

Android shows separate Video and Audio lines for movie and episode matches using Jellyfin, Emby, Plex and Xtream provider metadata. Managed lookups check profile visibility and return only technical fields. Direct and Offline providers use Android metadata lookups or the scanned library. No stream inspection, playback reservation or progress write occurs in the picker. Missing fields are omitted. Plain M3U has no metadata endpoint.

The authorized read-only provider check found HEVC and two audio tracks on Jellyfin. Xtream returned empty video and audio arrays for the same movie. Verified phone and TV source card renders with synthetic metadata and tested missing metadata and authorization failures. The debug build and lint passed, as did 345 Android JVM tests (17 skipped), seven isolated Android HTTPS tests and 107 repository tests (one optional SMB test skipped). No database migration.

Deployed `9d75792` to the Compose server and updated the SHIELD APK in place. Verified the running metadata modules and installed APK against the tested build, unchanged first installation time, successful app launch and HTTP 200 from the SHIELD to the LAN health endpoint on port 8787. The tracks endpoint rejected an unauthenticated request with 401. PostgreSQL stayed online. The physical picker check inside an unlocked profile is still pending.

## 2026-12-21 · Goal 13.5 · Family verification

The deployed SHIELD picker showed HEVC video and DTS 5.1 and AC-3 audio for a Jellyfin movie. The matching Xtream entry stayed selectable without track lines. Playback reservations were zero before opening and on each provider tab. Returned to Home without opening a stream. The regular APK and Compose deployment were left in place.

The new [family suite](docs/family.md#rehearse-family-setup) uses an isolated APK, HTTPS fixture and generated media. On SHIELD, a protected profile required selection after process restart and rejected a blank PIN. Removing the active Watch grant closed that profile and retained the other profile's settings. Offline restore recovered settings and favorites. Deleting the temporary Offline profile removed its database and kept the original backup.

Fixed a race when sync and foreground playback both discovered a revoked session. The later request could overwrite the expiry message with a credential error. Revocation now cancels the concurrent action and finishes local cleanup if the activity stops. The SHIELD returned to sign-in with the expiry message after background revocation and detected live revocation in 8.41 seconds. Direct M3U recording and replay passed. During simulated API outages the TV kept a favorite change, sent it after reconnection and detached playback within 0.1 seconds of the 45-second authorization deadline. Disabling the connection closed the Direct catalog.

Chrome verified delayed grants, combined new and existing profiles, device support without the movie title, backup previews, scheduling, deletion and responsive forms. A concurrent shared refresh test verified one provider read and separate published libraries. Transferred a PIN profile between independent embedded servers with different media keys, login IDs and media IDs. The new server preserved progress, favorites, a setting lock and an encrypted connection. It rejected the former session and PIN and granted access only to the selected login.

Repository checks passed 109 tests with the optional SMB integration skipped. Both SMB checks passed separately with a signed, disposable Samba share. All 59 server checks passed on disposable PostgreSQL 18.7. Android debug build and lint passed with nine warnings, 345 JVM tests passed with 17 skipped and all seven HTTPS contract checks passed. The Android fix is in the local build and has not been installed over the regular APK.

## 2026-12-21 · Goal 14 beta candidate

Added opt-in member Android sessions, sign-in and PIN failure limits, profile performance budgets, guide search improvements, local diagnostics, accessibility updates and distribution files. See [measurements](docs/performance.md#goal-14-baseline) and the [release checklist](docs/release.md).

Local checks passed for 111 repository tests with both SMB checks passing separately against a disposable Samba fixture, 59 PostgreSQL 18.7 server tests, Chrome Dashboard and playback, Android debug and release builds, 347 JVM tests with 17 optional skips, seven HTTPS contract checks and Android lint (five debug warnings, one release warning). Inspected generated layouts. Checked the release ID, manifest, APK alignment and temporary signature. No release key used.

On amd64, a disposable PostgreSQL server and generated MPEG-TS verified setup, proxy playback, revocation, restart, backup and restore. Repeated with the preceding local image, upgrading its populated database and restoring the pre-upgrade dump with the old image. Verified the saved provider endpoint was decryptable. No regular app, Compose service or operator data was changed.

## 2026-12-22 · SHIELD beta verification

On SHIELD Android TV running Android 11 (API 30), the isolated two-hour run completed 223 sessions alternating between live HLS and MP4 in 7,214,760 ms. All 669 ten-second playback intervals cleared the rendered-frame threshold. The 44 between-session PSS samples ranged from 141,869 to 175,541 KiB with a median of 159,796 KiB. This measures repeated starts and exits. Long uninterrupted streams from live providers require separate checks. The stability run preceded the final playback menu and bitrate fixes.

During regression, Tracks and Playback options could lose their opening button when the controller timed out. Restored TV focus when the menu closes. Changed the MPEG-TS bitrate meter to sample the buffered endpoint directly and tolerate one millisecond of rounding. Verified the combined audio and video fixture on SHIELD.

Installed a temporary build from 7dbd02c, saved an Offline favorite and playback position, then updated that test ID in place. Verified history, favorite and resumed video. This exercised the device database and app update path under a test identity. It does not qualify the production signing key.

All six family phases passed on SHIELD. They covered encrypted local restore, account settings, PIN, grant removal, Direct recording and playback authorization, app switches, live revocation and device sign-out. The Direct player detached 81 ms after its authorization deadline. The live player detected remote sign-out in 8.43 s. Activity starts under instrumentation ranged from 580 to 965 ms. Software Home draws measured 32,503 µs median for the default fixture and 4,548 µs for one row. Physical frame pacing, full launch and warm start targets require separate profiling.

All 51 distinct regression phases passed across isolated suites with generated media. Repeated the failed checks after correcting stale UI expectations and playlist fixture cleanup. Verified Offline and connected track selection, forced and external subtitles, restored menu focus, scheduled refresh and movie recovery. An unavailable source preserved the saved checkpoint. The final restart fixture showed MPEG-TS at about 1.85 Mbps and HLS at 1.83 Mbps. Confirmed no temporary test package or reverse port remained. The runs span development builds through player commit e2acda7.

## 2026-12-22 · Goal 14.5 first-run review

After initial administrator setup the Dashboard opens Connections. Added guidance for the setup code, assigning the first profile and reaching the server from another device. Android explains pairing and Offline mode. A completed source check with no match offers source settings to people with Manage sources access. Watch-only profiles get guidance and incomplete checks keep their separate failure state.

Chrome passed setup with a required code, invalid-code retry, desktop and narrow first-run layouts, pairing and family workflows. Reviewed generated phone and TV welcome screens. Both Android builds, the unsigned APK checks, 349 JVM tests (17 optional skips), seven HTTPS checks and lint passed with five debug warnings and one release warning. Repository checks passed 111 tests with one optional SMB skip. The generated Compose file resolved both default and LAN configurations with synthetic settings. No operator services were restarted.

Reviewed the original 185 reachable commits for author and committer identity, suspicious filenames, private-key markers, common token patterns, known local identifiers and embedded credential URLs. Checked matches against synthetic fixtures, configuration references and Kotlin identifiers. No private material was identified in that targeted review. The only binary files in that history were the Gradle wrapper JAR and two fixture screenshots. Repeat the privacy review before publishing. The pattern checks do not cover every secret format.

## 2026-12-22 · Browser entry and Android showcase

Removed the web library and its navigation. Administrators start in Connections after setup and Users on later sign-ins. Members keep profile selection, pairing, appearance and permitted M3U imports. Empty Connections reads “No connections yet.” Browser playback regression checks now use a test page built inside the disposable server directory.

The README opens with Android Home, a feature list and four additional screenshots. Screens use synthetic data and original sample posters. Reviewed the Android TV Home capture from a native-graphics JVM test and the Chrome Dashboard captures. All local links in the updated guides resolved.

Repository checks passed 111 tests with one optional SMB skip. The Chrome suite passed setup, sign-in, pairing, profile tools, permissions and isolated HLS and WebM playback checks. No change to Android application code, running services or installed apps.

## 2026-12-22 · Goal 14.5 release infrastructure

Manual Actions runs build unsigned artifacts and test the deployment package without entering signing or publication. Pushing a protected annotated beta tag requests release approval after CI. Tag checks bind the maintainer's SHIELD attestation to the checkout and package version. Publication rechecks the APK, public certificate fingerprint, deployment files, image revisions and CPU architectures. The [manual setup](docs/release.md#maintainer-setup) keeps permanent key generation, backup and secret entry with the owner. The single maintainer approves signing and publication separately.

Repository checks passed 114 tests with the optional SMB check skipped. Release tests use a throwaway Git repository and simulated Docker metadata. Both workflow files passed actionlint 1.7.12. Docker Compose 2.40.3 accepted the deployment files with synthetic loopback and LAN settings. The local amd64 Podman image passed startup, proxy playback, revocation, populated restart and PostgreSQL restore. Podman ignored the Docker healthcheck directive in OCI mode. The local unsigned APK passed packaging checks and a disposable signing rehearsal. No permanent signing key was used. No GitHub settings, tags, hosted workflows or releases were changed.

## 2026-12-22 · Android workflow setup

The owner reported completing manual setup. Both public tag rules and the reviewers and tag filters on both environments matched the guide. Signing credentials remain owner-managed. The [first public verification run](https://github.com/NuvoraClient/nuvora/actions/runs/50950376768) passed the server and PostgreSQL jobs but failed during Android SDK setup before Gradle. Both Android build jobs now provide the pinned action with explicit platform tools, API 36 and build tools 36.0.0.

The pinned action reproduced the failure against a simulated SDK manager rejecting the obsolete tools package. Both corrected workflow inputs passed that simulation and actionlint. Local debug compilation, unsigned release assembly and APK checks passed with the installed Android SDK. Repository checks passed 114 tests with the optional SMB check skipped. Hosted Android verification is still pending.

## 2026-12-22 · Independent Apple simulator checks

On commit `fc9fbe3`, Android, PostgreSQL and server verification passed in both the [push](https://github.com/NuvoraClient/nuvora/actions/runs/50951407859) and [beta rehearsal](https://github.com/NuvoraClient/nuvora/actions/runs/50952162501). Both were waiting for a macOS runner. Moved the unchanged iOS and tvOS simulator job to an independent workflow for Apple changes and manual runs. The beta continues to require all three verification jobs before building release artifacts. All three workflows passed actionlint. A comparison confirmed that every job was preserved and the Apple job left the beta dependency chain. Repository checks passed 114 tests with the optional SMB check skipped. Apple simulator builds remain unverified.

## 2026-12-22 · Reuse branch verification for beta builds

Removed Apple CI and retained the Apple sources. Verify Nuvora runs on branch pushes and pull requests. Prepare public beta reuses the latest push verification for the exact repository, branch and SHA, allowing up to 30 minutes for a pending result. Release validates protected annotated tags, calls fresh verification and the shared unsigned build jobs, then requests signing and publication approvals.

The lookup waited on [the main run](https://github.com/NuvoraClient/nuvora/actions/runs/50953459154) and accepted it after success. It rejected the previous canceled run. Tests covered missing, failed, timed-out, unrelated and inaccessible results. Compared the workflow definitions to confirm the build, verification, signing and publication steps were preserved. All three workflows passed actionlint. Repository checks passed 117 tests with one optional SMB skip. The new workflow arrangement still needs a hosted rehearsal.

## 2026-12-22 · Server image qualification

The [hosted rehearsal](https://github.com/NuvoraClient/nuvora/actions/runs/50955300488) passed preflight and Android. Grype stopped the ARM64 job and the matrix canceled AMD64. The previous workflow did not retain the ARM64 package list. Rebuilding the previous AMD64 runtime locally with Grype 0.97.1 and the 2026-12-21 database produced 140 High and 6 Critical matches in Debian packages and npm's copy of tar.

The final image now uses Alpine 3.24, distribution Node.js 24 and OpenJDK 17, retaining UID and GID 1000. Both architectures keep the High threshold, finish independently and save text reports. The local AMD64 image and a cross-installed AArch64 package inventory with the app payload showed zero High or Critical matches. The remaining Medium match links Alpine's [Ada URL library](https://github.com/ada-url/ada) to an [Ada.cx Sentry advisory](https://www.cve.org/CVERecord?id=2024-9410). It appears to be a product mismatch. No finding was suppressed. The inventory check did not run ARM64 code.

AMD64 passed startup, generated playback, revocation, restart, backup restore, upgrade from the Debian build and rollback on isolated PostgreSQL. The new runtime listed a signed Samba test share and read a byte range. Workflow lint and 117 repository tests passed with the optional SMB integration test skipped. No operator data or running services changed.

## 2026-12-22 · Beta 1 candidate report

**Tested commit** `687bcf6a2752c2338bf8b0e9829567691e7a91e3` for `v0.2.0-beta.1`. These measurements predate the change to manual releases from main.

**One-time soak exception.** The maintainer approved carrying forward the [earlier SHIELD run](#2026-12-22--shield-beta-verification) for this candidate only. It alternated 223 HLS and MP4 sessions over 7,214,760 ms. All 669 ten-second intervals exceeded 120 rendered frames. The 44 PSS samples ranged from 141,869 to 175,541 KiB, median 159,796 KiB. That run preceded the menu focus and MPEG-TS bitrate fixes. The original soak SHA was not recorded. On the candidate, the playback menus restored focus and the fixtures reported about 1.85 Mbps for MPEG-TS and 1.83 Mbps for HLS. No second soak ran. Uninterrupted long streams remain unverified.

**SHIELD Android TV, Android 11 (API 30).** Used generated media, isolated accounts and temporary app IDs. Matched the ordered phase logs against the suite definitions.

| Suite | Passed | Evidence |
| --- | ---: | --- |
| Regression | 51/51 across five runs | 24 Offline and 27 connected phases. Checked artwork, guide updates, playback, tracks, recording, pairing, revocation and resume after an unavailable source. |
| Family | 6/6 | Encrypted local restore, PIN after restart, grant removal, Direct recording and sign-out. Direct playback detached 94 ms after authorization expired. Live revocation took 8.48 s. |
| Upgrade | 2/2 | Updated a test install from `7dbd02c` in place. The favorite, history and playback position survived. The movie resumed and saved progress. |

The full regression did not pass in a single invocation. The first run passed two phases before the artwork check timed out after an empty catalog had been served at the same URL. Restarting with fresh fixtures at `local-guide-refresh` passed 22 phases before the runner's 15-minute access cookie expired at pairing. Resuming at `connected-guide-refresh` passed three phases before a radio import error. Resuming at `connected-radio` passed 19 before an automatic guide refresh timeout. Starting at `pair` passed the last five phases. Each retry used `npm run test:tv -- remaining ID` with unchanged code. The radio and refresh failures need investigation if they recur. No test package or reverse port remained. The regular installation was untouched.

**Build and deployment.** [Verify Nuvora](https://github.com/NuvoraClient/nuvora/actions/runs/50958244906) and [Prepare public beta](https://github.com/NuvoraClient/nuvora/actions/runs/50958276538) passed on the tested SHA. Both native Linux images passed startup, proxy playback, revocation, restart, restore and the Grype High severity gate. The local unsigned APK passed release lint and packaging checks for `io.github.nuvoraclient.nuvora`, version code 2.

A clean packaged Compose deployment with PostgreSQL 18 and the local amd64 image served video to a second container on an isolated network. FFmpeg decoded the received video on the host. Revocation blocked playback and the settings survived a server restart. The generated playlist benchmark processed 2.6 million entries in 5.288 s with 251,276 KiB peak RSS.

Reviewed all six hosted artifacts from the earlier rehearsal. The unsigned APK and deployment files matched the local build byte for byte. Verified both image architectures, commit labels, configuration and layer digests, notices and SPDX inventories. Both Grype reports listed one Medium match for `ada-libs`. The images identify it as the [Ada URL parser](https://github.com/ada-url/ada). [CVE-2024-9410](https://www.cve.org/CVERecord?id=2024-9410) describes Ada.cx’s Sentry configuration. This looks like a product mismatch. No match was suppressed.

The SHIELD played generated audio and video from an isolated candidate deployment over the physical LAN. It rendered 624 frames with zero drops and the viewer confirmed that the picture and sound were clear and synchronized. Verified the original server was healthy after restoring it. Reviewed synthetic Home, Search and guide captures on the SHIELD. Light, dark and OLED themes, larger text, disabled motion, keyboard search and held D-pad paging passed. The first navigation check expected Home too soon. The retry allowed Back to dismiss the keyboard and return to the sidebar first.

## 2026-12-22 · Single manual release

Combined the unsigned build and Release workflows. A manual run on `main` reuses the successful push verification for its exact commit. Signing follows Android packaging and both native image checks. The sole approval belongs to `beta-publication`. After approval, the workflow creates the version tag, publishes the images and prerelease, and checks anonymous pulls and downloaded files before promoting `beta`. SHIELD testing now follows changes during development. No mandatory full regression or soak is attached to publication.

Repository checks passed 119 tests with the optional SMB integration skipped. Both workflows passed actionlint and the shell scripts passed syntax checks. Local tests used a disposable Git remote and simulated GitHub, registry and download commands. They covered missing CI, incorrect environments, tag conflicts, failed public access and a corrupted download. No live signing or publication was exercised.

## 2026-12-22 · Android tools in release jobs

The hosted Release run reached signing on `e719a17` and stopped with exit 127 before reading the signing credentials. The signing and publication runners each assumed `sdkmanager` was on PATH. Both now set up Temurin 17 and explicitly install Android Build Tools 36.0.0 using the pinned Android action. Signing still runs without a repository checkout.

Both job configurations passed a local simulation of the pinned action using a stub SDK manager outside PATH. The installed Build Tools passed the unsigned APK checks. Both workflows passed actionlint. No signing credentials were used.

## 2026-12-22 · Registry upload recovery

The hosted run on `11834ae` passed Android signing and reached the approved publication step. The first architecture push reported its layers as pushed, then failed with `unknown blob`. At inspection time there was no public beta tag or prerelease. Anonymous access could not establish the state of private registry data.

The publication script now retries the affected image or manifest upload after 5, 10 and 20 seconds on explicit missing-blob responses. Local simulations covered temporary and persistent failures, denied access and single creation of the Git tag and release. A missing version during the initial availability check now prints a normal status message.

## 2026-12-22 · Beta 1 publication

Goal 14.5 is complete. [Release attempt 3](https://github.com/NuvoraClient/nuvora/actions/runs/51123926213/attempts/3) succeeded on `11834ae`. The approved workflow published [v0.2.0-beta.1](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.1) at 18:16 UTC with the signed Android APK and deployment files. It pulled both Linux images anonymously and verified the public downloads before promoting `beta`.

An independent anonymous check matched the APK, `compose.yaml` and `env.example` against the published `SHA256SUMS`. Both `ghcr.io/nuvoraclient/nuvora-server:0.2.0-beta.1` and `:beta` listed amd64 and arm64 with the same manifest digest, `sha256:04c3c7c7d0ecbeb1fdeeb2f58c40a3189669ebd8389fa939d01995665de7c909`.

The [SHIELD candidate checks](#2026-12-22--beta-1-candidate-report) ran on `687bcf6`. The registry retry change in `73947d7` [passed CI](https://github.com/NuvoraClient/nuvora/actions/runs/51167563996) separately. The successful release used the earlier upload script.

## 2026-12-23 · Android playback and navigation

Implemented Android catalog progress by movie and episode across matched sources, season actions, near-end completion, TheIntroDB and chapter controls, Play next, idle connected pauses, TV rail and grid changes, focus-driven tabs and a larger source picker. Server migrations 44 and 45 add series provider IDs and paused reservations. Refresh older Xtream playlists after upgrading to populate provider IDs. Existing beta installations remain unchanged.

On the installed SHIELD beta, seven of eight assigned connection checks passed. One managed addon was unavailable and two expected Xtream providers were absent from the sample picker. No private playback was started. The updated picker was checked with fixtures, including ordering, long results, yearless titles, ID matching and pagination. A public TheIntroDB v4 sample returned intro and terminal credits timestamps. Full playback with that service and reproducing the private picker on an upgraded server remain unverified.

Node 24 passed `npm run check` with 119 tests passing and the optional SMB fixture skipped. The Android HTTPS contract suite passed all seven tests including two-installation checkpoint conflict handling. Reviewed phone, tablet and TV layouts with synthetic Android screenshots. On the SHIELD, temporary packages with synthetic media passed `series` in both modes and `speed connected` and `live connected`. The updated connected series check confirmed Play next before countdown. The live test initially exposed missing hardware Play and Pause key handling on the custom overlay. The corrected test resumed the same live player. The first seek run was interrupted after saving defaults. Cleaned up the temporary package and ADB forwarding and reran `seek connected` successfully. The movie and episode each resumed on their original player after a paused seek. Confirmed no TV test package or forwarding remained and the installed app was still beta 1.

The debug APK and lint passed with five toolchain and dependency warnings. The JVM suite passed 357 tests and skipped 17 environment-dependent cases. Coverage includes a schema 6 upgrade with an existing encrypted episode checkpoint, manual season changes, per-profile skip preferences, range continuity and a 61-result picker. Physical phone and tablet checks, long live-window expiry and provider-specific buffering remain open.

## 2026-12-23 · Android TV catalog follow-up

Updated [Continue watching](docs/images/android-continue.png), [episode controls](docs/images/android-episode.png) and the [source picker](docs/images/android-sources.png). TV and wide landscape tablets show six posters per row. Vertical navigation restores the selected season or source. Next up reads completed catalog checkpoints separately from partial progress. The picker shares each track lookup while open and recognizes more provider response formats.

Node 24 passed `npm run check` with 121 tests passing and one optional SMB test skipped. The Android debug build, lint (five dependency and toolchain warnings), 360 JVM tests and seven HTTPS contracts passed. Seventeen environment-specific JVM tests skipped. A synthetic connected series run on SHIELD passed season navigation, progress, completion and autoplay. Robolectric verified the six-column grids, focus restoration, repeated source changes, restored hero art and the transition from a watched episode to Next up.

Updated the local Compose server without replacing PostgreSQL and upgraded the debug package in place on SHIELD. The original beta remains installed separately. Both services reported healthy, the SHIELD received HTTP 200 from the health endpoint and the updated app opened the profile chooser. No profile was selected for private provider checks. Physical phone and tablet navigation, remote scrolling feel and per-provider availability of track metadata remain unverified.

## 2026-12-23 · Android TV focus and watched menus

Down from a provider tab enters at the first result. Late arrivals preserve a deliberately focused source. Home brings the selected row’s heading into view in both directions. [Episode cards and season tabs](docs/images/android-episode.png) now open watched menus on a long press. Movies support the same gesture. Only partial progress draws a bar. The completion record still drives the check mark, season count and Next up.

The Android debug build and lint passed with five toolchain and dependency warnings. The JVM suite passed 362 tests and skipped 17 environment-dependent cases. Coverage includes 108 results arriving out of order, returning to Continue watching, marking and unmarking an episode and canceling a season change. Node 24 passed 121 tests with one optional test skipped. The initial concurrent checks were interrupted and passed when run separately.

The connected guide-refresh suite on SHIELD verified both long-press menus, moving Up to the selected season, returning to the episode and opening sources with a short press. The temporary test app and forwarding were removed. The debug app was updated in place and reopened with its original installation time. The signed beta and healthy Compose services were left in place. Home heading alignment and late source arrivals were tested in Robolectric. Physical phone and tablet navigation and the private provider list remain unverified.

## 2026-12-23 · Picker stability during Home sync

Reproduced the reported problem twice on the SHIELD with Better Call Saul (2015), season 3 episode 1. The source picker closed without input and focus jumped back to Episodes. The first run reached 141 sources before dismissal. No stream was selected. A background Home replacement detaches the title view and closes its picker. Android now defers same-member shelf and layout updates during catalog navigation and source selection. A profile or permission change can still replace the screen immediately.

The connected guide-refresh test on SHIELD forced a refresh during episode source selection, verified that Back returned to the original episode and confirmed that Home received the pending update. The Android debug build, lint (five toolchain and dependency warnings), 364 JVM tests, seven HTTPS contracts and 121 repository tests passed. Seventeen environment-specific JVM cases and one optional Node case skipped.

Updated the debug APK in place and verified that it reopened with the original install time. After the viewer unlocked the same profile, the picker for S3E1 (Mabel) stayed open for over 80 seconds, including after checks finished. It listed 136 sources with some provider checks unsuccessful. Down entered the results. Back returned to Mabel at the original scroll offset. Moving right to Witness and left to Mabel retained the row position, and focus stayed on Mabel through the next refresh interval. No private playback was started. Physical phone and tablet checks remain open.

## Resume here

Check the [release audit](docs/release-audit.md) before promotion. The [development server and SHIELD](#2027-01-02--development-server-and-shield-update) now run the audited checkout. The persistent library uses schema 65.

Choose the [Android test device](docs/platforms.md#choosing-an-android-test-device) for the change. Use Android Studio for mobile layouts and repeatable multi-client checks. Use the SHIELD for physical remote behavior, TV playback, performance and hardware output. See [watch parties with real providers](#2027-01-01--watch-parties-with-real-providers) for LAN results and [paired emulator tests](#2027-01-01--paired-watch-party-tests) for controlled buffering and runtime mismatch checks.

Always use the existing accounts on [the persistent Rust server](docs/local-library.md#accounts-and-private-data) for signed-in device and provider checks. Run `npm run test:live` to check account and catalog access. Verify provider playback separately. Keep all connection details private. See [the restart verification](#2026-12-31--persistent-local-library).

See [Visual schedule builder](#2027-01-01--visual-schedule-builder), [Cron schedules and player cleanup](#2027-01-01--cron-schedules-and-player-cleanup), [Multiview audio and scheduling](#2027-01-01--multiview-audio-and-scheduling), [refresh timestamps](#2027-01-01--refresh-timestamps), [Multiview picture checks](#2027-01-01--multiview-picture-checks) and [playback and refresh jobs](#2027-01-01--playback-and-refresh-jobs) for the latest checks and open release work. The user deferred further import tuning and resumed feature work. Review the [schema 60 results](docs/catalog-performance.md#schema-60-measurements) and [rollout](docs/catalog-performance.md#deployment). Verify the current candidate on native arm64 and physical Android hardware before publication. The beta 3 and beta 4 checklist below is historical.

[Beta 3](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.3) is the published baseline. [Server and Android 0.2.0-beta.4](docs/beta-4.md) are prepared locally. Keep the signed `updates` branch at `4df9b25` until publication promotes the catalog. After pushing `main`, check **Verify Nuvora** and run [Release](docs/release.md#publish-a-beta) with **combined**. Review both native image scans and test the signed `beta-apk` over beta 3 before approving `beta-publication`. Record the release result and check the next Android-only update on TV and phone. Continue [Goal 14 · Production readiness](docs/goals.md#goal-14--production-readiness).

Goal 13.5 passed focused checks on SHIELD, Dashboard and disposable servers. Only one physical Android device was available. Follow the [second-device checks](docs/family.md#rehearse-family-setup) on a phone or tablet with the same test profile and a second login. Verify that playback progress syncs between devices. Repeat the [provider checks](ROADMAP.md#family-verification-after-beta-1) with authorized services, including a real NAS, Emby, Plex, cloud downloads, Stalker, multi-version Direct playback and the split-host addon HLS case.

The [browsing and artwork measurements](docs/performance.md#vertical-browsing-and-artwork-reuse) cover SHIELD and synthetic full-HD media. Verify episode holds and startup on virtual phones and tablets. On a test TV profile check the launcher’s own permission prompt, badge crop and native progress display. Keep the household app and its data intact during testing.

For each milestone, run only the [TV checks](docs/platforms.md#android-tv-hardware-test) covering the change. Use `npm run test:tv` to list options and add a focused case if needed. Use `-- all` for an explicit full regression.

1. With authorized credentials, follow the [metadata checklist](docs/platforms.md#android-unified-library-checks) for one movie, a remake and one episode. Verify the licensed IMDb gateway separately. Keep live debrid checks separate.
2. With authorized TMDB access, follow the [Discover checklist](docs/platforms.md#android-discovery-checks). Keep this separate from synchronization development.
3. Follow the [Goal 12 device checklist](docs/platforms.md#android-synchronization-checks) with disposable credentials and storage before release. Follow the [customization checklist](docs/platforms.md#android-customization-checks) on target hardware and rehearse a migration from schema 32 to 33.
4. Track additional portal compatibility and full-size hardware benchmarks separately. Continue server and Dashboard work alongside Android. Defer feature development on all other playback clients.

## 2026-12-23 · Stremio addon integration

Android now integrates personal and Dashboard-assigned catalogs, Search, metadata, movie and episode streams, subtitle selection and Live TV. Dashboard imports can restrict individual resources and catalogs. Profiles can hide more. Schema 46 adds the two settings arrays. See [setup](README.md#use-nuvora-addons-on-android), [protocol coverage](docs/providers.md#android-addon-compatibility) and [server contract](docs/api.md#nuvora-addons).

- Node 24 `npm run check` passed with 121 tests passing and one optional SMB fixture skipped. Tests cover assigned filters, stale selections, M3U and guide responses, subtitle ticket isolation, unsafe headers and HLS segment handling.
- Debug APK assembly, unit tests and lint passed. Of 383 unit tests, 366 ran and 17 conditional cases skipped. The separate HTTPS contract run with the official Stremio SDK passed all seven tests. A synthetic TV catalog and M3U link exercised the Android guide index, UTC programme import and channel resolution.
- The SHIELD passed both temporary `npm run test:tv -- addons` phases after waking the device and restoring initial Install focus. These covered synthetic playback, subtitles, pause, reauthorization, resume and HLS. Installed the regular debug APK in place. The device was at Nuvora Connect after opening. The signed-in source picker and Direct addon still require local sign-in. Three enabled server-routed addons returned selectable episode results for the requested check. No private stream was played.
- Built the local image with Podman in Docker format and replaced only the Compose server container. Schema 45 migrated to 46. Connection, assignment and playlist counts were unchanged. Server and database reported healthy.

Remaining checks include the signed-in TV flow, a physical phone and tablet, a real publisher schedule and switching subtitle tracks during playback on hardware. Direct routing requires trusted clients. Existing debrid behavior is unchanged.

## 2026-12-23 · Compact source picker and addon checks

The picker uses a compact header and variable-height rows. Wide layouts align provider, size, title and technical details in columns. Narrow layouts stack the same information. Large lists support page and channel keys. External links and source ranking are unchanged.

The TV fixture at 960 × 540 dp showed six complete rows including a three-line filename. Phone and TV track previews retained both video and audio. The tests cover paging, tab focus, metadata reuse and late results.

Gradle assembled the debug APK and 367 Android tests passed with 17 skipped. Android lint reported zero errors and six warnings. The APK signature verified. `npm run check` passed including the four suites previously blocked by the sandbox, with 121 tests passing and one skipped.

Checked configured manifests and supported handlers without changing imports. The one declared catalog returned entries, pagination and metadata with inline videos. Movie and episode metadata, subtitles, movie and series links, and a Kitsu anime lookup returned data. No configured manifest supplied searchable or TV catalog entries, schedules or linked M3U feeds. In the signed-in SHIELD check before the layout change, three providers presented video frames. One Direct provider was unavailable and a server-side comparison returned an IP refusal. No private provider responses were saved in the repository.

Installed the debug APK in place on the idle SHIELD. The installed APK checksum matched the tested build, the original install time was unchanged and Nuvora opened successfully. The compact layout with a long list still needs a physical remote check.

## 2026-12-23 · Provider selection, live catalogs and player tracks

Added profile and device preferences for title metadata and the source picker. Assignments are checked server-side for a selected metadata service. Automatic is the default. Source order preserves each provider's ranking. Wide player layouts have independent audio, subtitle and video lists. Verified the narrow and wide layouts in UI tests.

The Dashboard review shows published capabilities and linked playlist availability. Android includes default TV and custom catalogs on Home, searchable feeds in Search and an assigned catalog browser. Large live lists load one page per group. The schedule follows visible channels. Live stream lookups allow 20 seconds. At startup Android can try two more supported links from the same response, releasing the previous slot first.

A signed-in SHIELD reproduced an empty managed playlist match. Android had reused an expansion marker after a server refresh, and read the last year of a series range. After both fixes the requested episode appeared and the index contained 63 episodes in six seasons. All six TV groups appeared on hardware, with 1,000 channels on the first channel page and a populated programme grid. The publisher returned 1,296 programmes for 200 sampled channels. Two stream lookups that exceeded the old timeout returned selections with the extended deadline. Stream delivery was intermittent, including upstream HTTP 502 and 503 responses.

The Compose server was replaced in place and passed its health check. The installed debug APK matched the signed local build. The repository checks passed with 121 tests passing and one skipped. Android build and lint passed with eight warnings, 372 unit tests passed and 17 conditional cases skipped. The separate HTTPS contract run passed seven tests including the official SDK, paged schedule, linked M3U and ranked alternate links. Physical phone and tablet checks remain open.

The updated SHIELD attempted all three ranked links on the sampled channel. Each initial HLS playlist loaded over HTTPS and redirected segment requests to plain HTTP. The HTTPS equivalents had self-signed certificates. A separate event showed a similar downgrade. Playback of these samples remains blocked pending valid HTTPS delivery. No trust or redirect policy was relaxed. Returned the SHIELD to Home.

## 2026-12-23 · Source lookup latency and search scope

The picker requests ordered playlist metadata without entry counts, loads assignments concurrently and checks only the requested media kind. Version 3 clients negotiate these filters with the server. Older servers retain the full lookup. Android can reuse a matching addon declaration within the existing directory lifetime. Direct credentials and restrictions are checked again. Results are published in batches without holding the option lock during UI updates. A fixture verifies that 100 unique links arrive in rank order in one callback.

On the configured PostgreSQL library, read-only query comparisons measured 286 ms versus 0.1 ms for playlist metadata. A missing episode query scanned 1,321,902 candidate rows in 921 ms before filtering by kind, compared with 4,500 rows in 4.6 ms after filtering. These are isolated query timings. External providers and network conditions still affect the full picker.

Global Search targets movie and series catalogs only. Live TV searches the active guide for channel names, numbers and programmes. Channel hits jump to the guide even when the channel has no listings. Addon search in the guide covers loaded channels and imported schedule data.

The repository checks passed with 121 tests passing and one skipped. Debug assembly and lint passed with eight warnings. Android ran 374 unit tests with 17 conditional skips. All seven separate HTTPS contract tests passed, including scoped channel navigation and the official addon SDK. Replaced only the Compose server, verified both containers healthy and verified the signed debug APK checksum after in-place installation on the SHIELD. The same episode returned 153 choices before and after the change. All eight provider tabs returned results without a reported timeout on the updated build. Tested title search, channel search, a channel jump and programme results on the TV. Returned to Home without starting playback. Physical phone and tablet checks remain open.

## 2026-12-23 · Android subtitle discovery and language groups

Movie and episode playback requests enabled subtitle lists in the background using the selected video ID and available stream hints. Inline choices and individual responses appear as they arrive. The Tracks menu groups matching embedded and addon languages, wraps long provider labels and keeps the focused release when late results arrive. A matching full embedded track takes priority. The player can try up to three addon files for the preferred language. Manual files, selected tracks, Off and Forced only take precedence over automatic loading. Active addon cues use the player timing controls and remain in memory through reauthorization of the same title.

An assigned addon returned 183 subtitle entries across 38 languages for one episode, including 22 English options. The first English file had 558 timed cues. Another assigned manifest timed out on two checks. A timeout does not block list queries for other providers. No private URLs, subtitle files or account details were saved in the repository.

Debug assembly passed. Lint reported zero errors and eight warnings. Android tests passed with 381 executed and 17 conditional skips. All seven HTTPS contracts passed, including a subtitle lookup alongside a failing provider. Phone and TV layout tests used 183 entries, a long release name and a late addition to the open language list. Physical phone and tablet checks remain open.

Repository checks passed with 121 tests and one optional SMB skip. The disposable SHIELD package verified manual subtitle playback, pause, resume and automatic English selection on generated HLS in both standalone and connected modes. The connected fixture uses the same settings scope as Playback defaults. Installed the signed debug APK in place, verified its checksum and left the SHIELD at the protected profile chooser. The tests used synthetic media and separate accounts. Playback with the viewer’s own settings remains unverified.

## 2026-12-23 · Stream eligibility in the Android source picker

The source picker reserves addon order while provider checks run. It shows an addon tab and reorder control only after a compatible stream declaration or a supplied stream result. Personal and assigned checks respect media type, ID prefixes and visibility settings. Saved catalog matches cannot create subtitle-only tabs. Compatible streaming providers can still report no matches.

A read-only check of the assigned OpenSubtitles manifest confirmed episode subtitle support and no stream resource. The connected HTTPS fixture checked subtitle-only and series-only providers, nonmatching IDs, profile restrictions and continued subtitle discovery. UI tests checked late results, reordered tabs and saved matches. Android ran 383 tests with 17 conditional skips. All seven HTTPS contracts passed. Debug build and lint passed with eight warnings. Repository checks passed with 121 tests and one optional SMB skip. Updated the SHIELD APK in place, verified the checksum and left it at the protected profile chooser. The profile lock prevented an additional picker check with the viewer’s own library.

## 2026-12-23 · Android preference controls in Dashboard

All 84 portable settings are available in profile policy and reusable templates. Sync version 3 adds metadata provider, source picker order and individual recap, intro, credits and preview modes. Android seeds existing choices on upgrade, applies inherited values and enforces locks. Standalone preferences remain separate. Templates include theme, language, resolution preference and legacy row and tab order. Source selectors use authorized assignment labels and check addon capabilities without returning connection credentials.

Repository checks passed with 122 tests and one optional SMB skip. The browser suite exercised template edits, inheritance, provider ranking, subtitle-only filtering and profile policy using synthetic data. Android debug assembly and lint passed with eight warnings. Android ran 384 tests with 17 conditional skips. All seven HTTPS contracts passed, including source preferences and skip mode exchange between two installations.

Rebuilt the local Compose server and verified health, the unchanged database container, the version 3 build and anonymous access rejection. Updated the SHIELD debug APK in place, verified the installed checksum and reached the protected profile chooser. The viewer’s PIN-protected profile and physical phones and tablets remain unverified. Next check the synced settings on an unlocked profile, including a lock and release across two devices.

## 2026-12-24 · Android profile chooser

The new Who’s watching screen gives each of the six profile colors an original portrait, drawn locally before a library is opened. A badge and accessibility label mark protected profiles. The header offers refresh and sign-out actions with focus hints. Offline mode retains its own Add profile and exit actions. The grid balances rows, scrolls for large families and respects motion preferences. The [TV preview](docs/images/android-tv-profiles.png) uses synthetic profiles.

Debug assembly and lint passed with eight warnings. Android tests passed with 389 executed and 17 conditional skips. Render checks covered TV, tablet, portrait and landscape phones, increased text size, long names, the empty state, offline controls and PIN correction. Repository checks passed with 122 tests and one optional SMB skip.

Installed the signed debug APK on the SHIELD in place and verified the checksum. On the protected chooser, focus started on the profile. D-pad Up reached Refresh profiles and Down returned to the same profile. No personal PIN was entered. Physical phone and tablet checks remain open.

## 2026-12-24 · Android keyboard and text entry

Dedicated text entry requests the system keyboard once after the window gains focus. Search, PIN unlock, setup and editing forms share keyboard actions and validation recovery. Moving through controls with the D-pad keeps optional inputs quiet. Touches outside activity fields dismiss the keyboard while taps between fields keep it open. Playlist filtering updates the existing results list and resets pagination. The Live TV group filter stays separate from programme search.

Debug assembly and lint passed with eight warnings. Android tests passed with 392 executed and 17 conditional skips. Focused checks covered delayed window focus, Next and Done, PIN correction, touch dismissal, opening Search versus returning to it, and cursor stability across empty and matching results. Seven Android API contract tests passed. Repository checks passed with 122 tests and one optional SMB skip.

Updated the SHIELD debug APK in place and verified the installed checksum. Selecting a locked profile opened the keyboard. Back closed it while the PIN field stayed visible. The next Back returned to the locked profile. No PIN was entered. Physical phones, tablets and external keyboards remain unverified.

## 2026-12-24 · Android playback prompts

With controls hidden, Select activates the current Skip or Play next action before Media3 can reveal its controls. An open control panel retains its focused action. A press that spans two different prompts cannot trigger the second one. Left and Right move between Play next and its dismiss button. Episodes with a successor use Play next for terminal credits. Bounded credits and previews keep their skip actions. Automatic skipping and the end-of-episode countdown retain their existing settings.

On the SHIELD, a disposable test build used synthetic Media3 chapters and a counted next-episode callback. Remote key events skipped an intro, landed on a scene after credits, skipped a preview, called Play next once and dismissed the prompt. The playback panel stayed hidden throughout. Removed the test package. The check did not play a provider episode or change watch history. Physical touch devices remain untested.

Debug assembly and lint passed with eight warnings. Android tests passed with 400 executed and 17 conditional skips. Repository checks passed with 122 tests and one optional SMB skip. Updated the SHIELD debug APK in place and verified the installed checksum.

## 2026-12-24 · Beta 2 candidate

Prepared `0.2.0-beta.2` for the manual release workflow. The unsigned universal APK reports `io.github.nuvoraclient.nuvora`, version code 3 and minimum SDK 24. The [release notes](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/beta.md) cover upgrades from beta 1, including server migrations 44–46. The packaged Compose file pins the beta 2 server image and passed configuration checks with loopback and LAN addresses.

Node 24.22.1 passed locked installation, formatting, dependency audit, repository checks (122 passed, one optional SMB skip) and browser end-to-end tests. Android release assembly, APK checks and release lint passed with eight warnings. Android tests passed with 400 executed and 17 conditional skips. Seven HTTPS contract tests passed with the addon SDK fixture.

Rehearsed the upgrade in disposable PGlite storage populated from the 43 migrations at beta 1 commit `11834ae`. Verified preserved permissions, progress, favorites, series and playlist records, playback state defaults and addon defaults after migration and reopen. Production data was untouched.

The maintainer still needs to push the candidate. Verify Nuvora must pass on that commit. Signing, image builds and scans, approval, tagging and public download checks belong to the [Release workflow](docs/release.md#publish-a-beta). Testing an in-place update with the signed release APK and testing physical phones and tablets remain open.

## 2026-12-24 · Match the selected release for Play next

Play next and autoplay remember the selected catalog release in the active playback session. A fresh lookup must return exactly one matching playable result on the same source. The lookup compares available release details and addon binge groups, scopes playlists by series and category, and distinguishes server accounts, libraries and track variants. It waits for the relevant provider to finish without waiting for unrelated providers. Missing, ambiguous, unsupported, cached-only or incomplete results leave the normal picker available. Navigating the picker stops late matches from taking control.

Synthetic Android checks covered changed result order, a different episode title and size, changed video and audio formats, a missing release, duplicate matches, playlist and series isolation, a new manual choice and D-pad interaction. Debug and release builds and lint passed with eight warnings per variant. Android ran 404 tests with 17 conditional skips. Seven HTTPS contract tests and 122 repository tests passed with one optional SMB skip. The unsigned beta 2 APK and packaged Compose checks passed.

Updated the SHIELD debug APK in place and verified the installed checksum. Live next-episode matching with personal provider accounts and physical touch devices remains unverified.

## 2026-12-25 · Check the selected source before showing alternatives

The previous implementation displayed the full picker before the selected provider returned. Play next and autoplay now keep results off screen until that provider finishes. A unique match starts automatically. The picker opens on a miss, an incomplete lookup or a manual **Show sources** action. It retains the results already received and blocks any late automatic choice.

Compared source descriptions for two consecutive episodes on the signed-in SHIELD. Reproduced changing addon details and missing indexed series IDs in synthetic tests. Android now uses the structured release filename when available and normalizes changing episode names, bitrates and seeder counts. The TV regression test starts a second episode from the chosen playlist, then shows alternatives when that playlist lacks the third episode.

Debug and release builds passed. Lint reported zero errors and eight warnings per variant. Android passed 407 tests with 17 conditional skips. All seven HTTPS contract checks passed. Repository checks passed 122 tests with one optional SMB skip. The unsigned beta 2 APK and packaged Compose checks passed.

Installed the debug APK on the SHIELD in place, verified the checksum and confirmed startup at the locked profile chooser. After profile unlock, a single press on **Play next** advanced an authorized Torrentio stream to the next episode in 4K Dolby Vision without the picker. On an Xtream playlist, the countdown appeared at the actual end and the next episode started automatically in 1080p AVC with Dolby TrueHD. Returned the SHIELD to Home after playback.

Four PenguPlay links failed before the first episode played. Two had unsupported delivery origins, one returned HTTP 403 and one produced an unrecognized media format. No delivery rules changed. A live handoff with that addon, missing and ambiguous results on hardware and physical touch devices remain unverified.

## 2026-12-25 · Beta 2 release review

Compared the candidate with the published beta 1 commit. Expanded the [release notes](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/beta.md#what-changed-in-beta-2) with Android controls, addon data sharing, the order for upgrading connected installations and known playback limitations. Updated the TV source picker screenshot from a synthetic fixture. Verified the release links against local files and headings.

A new embedded database test built schema 43 with synthetic data, applied migrations 44–46 and reopened the database. Playback progress, a series entry, profile permissions and a disabled addon assignment survived. The new pause and addon columns received their expected defaults. This check covers embedded PostgreSQL. The native image and signed Android upgrade checks remain open.

Node 24 passed formatting and repository checks with 123 tests passed and one optional SMB skip. The browser workflow and three Android source picker tests passed. npm audit reported no vulnerabilities. The unsigned APK identified version 0.2.0-beta.2, code 3 and minimum SDK 24. Packaged Compose validated for loopback and LAN configurations.

The remote still had beta 1 and no beta 2 tag at review time. After the maintainer pushes, verify the exact commit on main. Check the signed upgrade before publication approval and confirm public downloads after release. See the [release guide](docs/release.md#publish-a-beta).

## 2026-12-25 · Server image scan

The [beta 2 release run](https://github.com/NuvoraClient/nuvora/actions/runs/51685685725) passed preflight and Android on `0e4fb65`. Both Linux architectures failed the server scan before signing or publication. Alpine 3.24 still offered sqlite-libs 3.54.1-r1 on both architectures. Node.js links this library even when the server uses PostgreSQL. Grype 0.97.1 with the 2026-12-24 database reproduced the two High and four Medium findings locally.

The build temporarily packages the checksum-pinned SQLite 3.55 maintenance snapshot from 2026-12-24 without FTS5. The [runtime check](infrastructure/check-image.sh) failed on the old image and passed on the replacement. It checks the compile option and confirms FTS5 is unavailable in a fresh in-memory database. See [release maintenance](docs/release.md#server-sqlite-package) for the return to Alpine packages.

The native AMD64 image and a cross-built AArch64 package inventory with the server payload passed the same Grype High threshold. Syft reported `sqlite-libs` version `3.55.1_pre20261224-r0` on both. Only the Medium ada-libs match remained. No scan exclusions were added. QEMU ran the AArch64 Node/SQLite check. Native ARM64 server execution and the hosted scans remain pending.

AMD64 passed disposable PostgreSQL 18 startup, proxy playback, revocation, restart, backup and restore, including an upgrade and rollback rehearsal with a local beta 1 image. Node 24 repository checks passed 123 tests with one optional SMB skip. The beta 2 tag was still absent. A fresh Release run is required on the verified replacement commit.

## 2026-12-25 · Memory and performance review

Fixed retention of dismissed Android dialogs, recycled Home poster rows, removed a duplicate artwork buffer and bounded parallel watchlist lookups. Opening a new Direct catalog revision closes the superseded profile-specific SQLite helper. Android debug assembly and the full host suite passed with 411 tests and 17 conditional skips. The local HTTPS contract run then passed all seven server contract tests. A focused follow-up checked directional focus across recycled cards.

Nuvora Server streams encrypted exports into a private temporary file, validates sync sessions in one batch and discards obsolete receipts on profile restore. Active-epoch receipts remain necessary for duplicate detection. Managed Stalker reads the full current channel response incrementally and passes library entries directly to staging. Late errors or count mismatches still block publication and playback. Node 24 repository checks passed 128 tests with one optional SMB fixture skipped. See [measurements and limitations](docs/performance.md#2026-12-25-memory-review).

Next, profile sustained Home browsing on physical Android TV and Fire TV devices. Check backup export and restore memory on a NAS with external PostgreSQL. Restores still buffer the archive. Keep the pending release checks from the preceding entry.

## 2026-12-26 · Browsing, backup restore and sync retries

The physical SHIELD reproduced lost Home focus during rapid horizontal scrolling. The revised rail passed 480 directional moves across ten repeated passes with 11 cards created. Added a focused browsing suite and a host assertion for detached artwork cancellation. The two-hour playback test was excluded at the user's request. The fixture reused a fixed catalog, so distinct-page retention remains unmeasured.

Dashboard preview and restore now reference a saved file or a single private upload. Server restore authenticates the archive before parsing it, stages encrypted batches and maps library IDs in temporary SQLite. The 100,000-row PostgreSQL 18 activity restore used 335 MiB peak Node RSS and took 4.845 seconds. A 126.7 MiB archive also passed. See [measurements and reproduction](docs/performance.md#2026-12-26-browsing-restores-and-sync).

Server migration 47 supports version 4 sync retries. Android drains older UUID edits and persists one encrypted batch across restarts. A local PostgreSQL run applied 100,000 edits with one writer row. Older clients still need their receipts. Upgrade the server first.

Node 24 repository checks passed 129 tests with one optional SMB fixture skipped. The Dashboard browser workflow passed saved and uploaded preview and cancellation. Android debug assembly and 411 host tests passed with 17 conditional skips. All seven local HTTPS contract tests passed separately, including a lost reply and an edit replaced before restart.

Next, measure unique catalog pages and images on lower-memory Android TV and Fire TV hardware, and repeat backups on a representative NAS. The separate beta release checks remain open.

## 2026-12-26 · Server diagnostics and PostgreSQL browsing

5xx logs now correlate request IDs with sanitized causes, source locations and database statement identifiers. Background backup and refresh failures have separate events. The default cumulative database warning threshold is 250 ms. See [Docker diagnostics](docs/deployment.md#debugging-requests-in-docker).

Migrations 48 and 49 add Live TV and source lookup indexes with optional PostgreSQL trigram support. Guide groups seek one qualifying channel per group. Normal playlist pages start from live membership, and broad programme searches can cross a time boundary without sorting all matches. The [PostgreSQL 18 comparison](docs/performance.md#postgresql-source-picker-and-live-tv) covers the picker, paging and group filters. A restricted PostgreSQL role upgraded from version 47 to 49 without the optional extension.

Node 24 checks passed 133 tests with the private SMB fixture skipped. Dashboard browser tests and validation of source and packaged Compose files passed. No live installation was changed. Verify CPU, memory, import cost and index space on an operator-approved representative deployment. The previous hardware and release checks remain open.

## 2026-12-26 · Application-wide performance review

The [performance checklist and measurements](docs/performance-audit.md) cover Android, server, integrations, storage, Dashboard and distribution against `8c6be17`. All 21 entries have a disposition. No integration or release milestone is closed by synthetic testing.

- [x] Audited all components and collected control measurements, including a 100,000-channel SQLite library, PostgreSQL 18 workloads, a 100,000-file cloud walk, Chrome visits and SHIELD Android 11 launch, focus and output samples.
- [x] Implemented focused Android browsing, artwork, provider, guide, subtitle and archive changes. Streamed cloud results, bounded relay checks, split Dashboard loading and precompressed versioned assets.
- [x] Ran repository gates, browser workflows, PostgreSQL, container upgrade and recovery, Android builds, unit suites and lint. Both Android variants passed 412 tests each with 17 conditional skips. Separate HTTPS, WebDAV, Samba and Xtream fixtures passed.
- [x] Corrected excess artwork starts and Home focus loss exposed by delayed responses. The SHIELD completed all 900 paged moves with 193 requests compared with 979 before. A separate 30-minute test passed 56 play and release cycles. Output settings and codec selection are unchanged.
- [x] Completed targeted regression reruns. Both restart paths, unified browsing, guide refresh, catalog refresh, addons, live, advanced playback, recording and restore passed. Connected lifecycle and standalone focus checks passed. Fresh installs created 11 versus 13 cards during 480 moves. The revised run used 2.2% more median PSS. No disposable TV package remained.
- [ ] Deferred release shrinking due to unresolved JVM references. Measure app-specific profiles, low-memory hardware, transition jank, physical HDMI output, external services and sustained NAS loads separately. See the report for the remaining risks and test procedure.

## 2026-12-26 · Cinematic Android and web redesign

- [x] Refreshed Android TV, phone and tablet browsing, title artwork, progress, D-pad focus, episode actions, search, guide previews, settings, pairing and playback controls. Existing destinations, defaults and custom layouts remain in place. See [TV Home](docs/images/android-continue.png), [phone details](docs/images/android-phone-title.png) and [wide settings](docs/images/android-tv-settings.png).
- [x] Play and Resume now use profile priority and fresh playable matches. A three-second grace period starts at selection. The first playable result after an empty deadline can still start. Manual takeover prevents a late automatic start. Play next keeps its unique same-release check. Recovery requests reopen the current title in the same profile. Leaving offline mode frees the active stream slot.
- [x] Updated the Dashboard, profile chooser and web account tools with locally bundled typography, original artwork, first-connection guidance, PIN cancellation, import feedback, keyboard focus and responsive forms. See [mobile setup](docs/images/first-source-mobile.png) and [profile tools](docs/images/web-profile.png). No API or schema changes.
- [x] Node 24.22.1, locked npm install, format and check passed with 135 tests and one skipped private SMB fixture. Chrome end-to-end checks passed. Both Android variants built and passed 415 tests each with 17 conditional skips. Lint passed on both variants with nine warnings each after rerunning the release analysis in a fresh Gradle process. All seven HTTPS server contract tests passed separately.
- [x] On an Android 11 NVIDIA SHIELD, `guide-refresh` passed in Offline and Connected modes, including poster focus, episode menus, deferred updates, guide selection and live channel changes. The new Offline `priority` test decoded the preferred release after a 900 ms provider delay. With a six-second delay, Resume opened the other source at the saved position. Select to Playing took 3,497 ms including key dispatch and setup. Show sources kept the picker open until both providers responded and the lower-ranked selection decoded.
- [x] `series` passed in both modes on the same SHIELD. The test now checks Play next during terminal credits and changes autoplay through the synced settings path. Verified countdown cancellation, automatic resume, autoplay off, watched flags and season navigation. The device returned to the installed Nuvora app with no test package or reverse port left behind. `npm run check` passed with 135 tests and one skipped private SMB fixture.
- [ ] Verify on additional TVs, phones and tablets with a physical remote, touch, large text, reduced motion and authorized providers. Confirm decoder failure recovery and time to first frame. The SHIELD checks used simulated D-pad input, synthetic local media and a disposable test app. Real provider accounts, network shares, the optional Xtream benchmark, physical output and a signed release were outside this run.

## 2026-12-26 · Navigation fixes and recurring schedules

- [x] Android retains backdrop artwork while another title loads. Full-width Search results, plain descriptions and an [Episodes shortcut above seasons](docs/images/android-episode.png) passed focused tests. The artwork test checks the in-flight frame with synthetic media.
- [x] Separated [addon features and catalogs](docs/images/addon-features.png), import choices, [refresh schedules](docs/images/refresh-editor.png) and stream limits in the Dashboard. Removed the browser profile uploader while retaining Android import. Chrome tested weekday selection, backup and guide schedule persistence and scoped account tools.
- [x] Server migration 50 adds independent clock schedules and next-run times to connections. Android and server backup jobs, device refresh sync and Direct refresh checks support clock schedules. Existing intervals remain valid. Node checks passed 138 tests with one private SMB skip. Android debug tests passed 416 with 17 conditional skips. Debug and release APKs built. Lint found zero errors and nine warnings per variant. All seven Android HTTPS server contracts passed separately.
- [x] The SHIELD standalone restart suite saved a daily 03:05 schedule via D-pad, restored it, then exercised an overdue interval with JobScheduler. The temporary package and port forwarding were removed. The installed debug APK matched its checksum. Verified the local database backup catalog before migration, retained the running database and volumes, and verified the deployed LAN assets and both health endpoints.
- [ ] Physical phones and tablets, real provider artwork under rapid focus changes, timed overnight delivery under Android power management and recovery from the deployment backup remain unverified. Network and power constraints may delay Android background jobs.

## 2026-12-26 · Automatic live stream selection

- [x] Android tries an offered MPEG-TS stream first in Automatic, independently of live buffer settings. Both Multiview panes can recover to the original channel link. Direct channel overrides stay local to their catalog. Import identity, capture and replay keep their existing behavior.
- [x] Host tests covered saved choices, unavailable formats, M3U alternatives after reopening the library, the fallback URL and HLS capture. Android passed 418 tests with 17 skipped. Both APK variants built and lint reported zero errors and nine warnings each. Repository checks passed 138 tests with one skip.
- [x] Updated the installed debug APK on the Android 11 SHIELD, matched its checksum and verified that the activity resumed.
- [ ] Verify sustained playback and Multiview fallback on real provider feeds. The update cannot guarantee availability of either provider format. No physical phone or tablet was exercised.

## 2026-12-26 · Quick Back after Resume

- [x] The Android resolver checks cancellation between successful series matches and interrupts managed episode lookups on dismissal or timeout. A server import already accepted can finish. Home keeps focus when the only change is unplayed episodes prepended to Recently added. The next Home load or another meaningful update includes the latest entries.
- [x] The host regression tests stopped a cancelled lookup after the first of 55 matches, preserved Home across 55 updates and applied a new resume point. Android passed 420 tests with 17 conditional skips. Debug and release APKs built with zero lint errors and nine warnings each. Repository checks passed 138 tests with one private SMB skip.
- [x] The Android 11 SHIELD passed the extended Offline `priority` test with synthetic media. Resume opened in 3,511 ms. Quick Back from Home retained focus through three simulated cache updates and a late provider reply. Verified the installed debug APK checksum and foreground activity. No temporary test package or reverse port remained.
- [ ] The SHIELD check used a disposable library. Cancellation during an actual managed provider import and physical phone and tablet behavior remain unverified.

## 2026-12-27 · Home artwork on matching cards

- [x] Reproduced a second backdrop request when moving from Resume to the same series in Continue watching. Home now retains the loaded artwork, synopsis and pending requests while the episode action follows focus. The regression test switches between Continue watching and Next up for one series and checks the image, request, description and episode label.
- [x] On the Android 11 SHIELD, the disposable `priority` fixture paired a poster-only checkpoint with full banner artwork. Two D-pad Down and Up cycles retained the same image and request. Verified the installed debug APK checksum, resumed activity and test cleanup. No server changes were needed.
- [x] Android passed 421 tests with 17 conditional skips. Both APK variants built. Lint reported zero errors and nine warnings per variant. Repository checks passed 138 tests with one private SMB skip.
- [ ] The hardware test used synthetic media and simulated remote input. The Next up transition was checked in Robolectric. Real provider artwork, physical phones and tablets remain unverified.

## 2026-12-27 · Beta 3 release preparation

- [x] Confirmed the [beta 2 prerelease](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.2), tag and published AMD64 image revision at `3d7ea75`. Prepared [beta 3](docs/beta.md) with Android version code 4 and migrations 47–50. Release checks also verify the top-level lockfile version, Android user agent and APK version code.
- [x] Node 24 passed `npm ci`, formatting, `npm run check` (139 passed, private SMB skipped), browser end-to-end tests and Android HTTPS integration. npm audit reported zero vulnerabilities. All 59 server tests passed on disposable PostgreSQL 18. The embedded beta 2 upgrade preserved connection intervals and addon settings after reopening.
- [x] Android passed 421 unit tests with 17 conditional skips. Debug and release builds each had zero lint errors and nine warnings. The unsigned release APK passed package, version, minimum SDK 24, TV launcher, license and alignment checks. The earlier SHIELD checks used a development build.
- [x] Packaged Compose validated with loopback and LAN bindings. The AMD64 image passed clean proxy playback, revocation, restart and restore checks. A separate rehearsal upgraded a populated database from the published beta 2 image and restored the pre-upgrade dump under beta 2. Both rehearsals used disposable storage.
- [x] Alpine 3.24 still listed `sqlite-libs` 3.54.1-r1 for both architectures. Kept the [pinned build](docs/release.md#server-sqlite-package) and verified the FTS5 check. Grype 0.97.1 with the December 26 database reported one Medium match for `ada-libs` on AMD64 and no High or Critical findings.
- [ ] Run hosted verification after push, then review both native scans and the signed beta 2 to beta 3 Android upgrade before approving publication. Check public downloads and image manifests afterward. No physical phone or tablet was tested for this candidate.

## 2026-12-27 · Series navigation and beta 3 release notes

- [x] Removed the extra Episodes shortcut inside series details. Kept the Home entry point, the season tabs and the watched count. Updated the [series screenshot](docs/images/android-episode.png) using the synthetic TV fixture.
- [x] Compared [beta 3 changes](CHANGELOG.md) with the published beta 2 revision. Expanded the release notes and removed the intermediate Search layout change. The GitHub comparison link will resolve when the release workflow creates the beta 3 tag.
- [x] Both Offline and Connected `guide-refresh` suites passed on the Android 11 SHIELD. Verified Down from a season into the episode row, Up to the selected season, episode and season menus, picker focus after sync, and Back. Replaced the installed debug APK in place, verified its checksum and confirmed that Nuvora launched. No disposable package or reverse port remained.
- [x] Android passed 421 tests with 17 conditional skips. Both variants built with zero lint errors and nine warnings each. Release APK metadata and repository checks passed with 139 Node tests and one private SMB skip.
- [ ] Phone and tablet navigation ran under Robolectric. Physical touch input, the signed upgrade and publication remain unverified.

## 2026-12-27 · Client compatibility and independent releases

- [x] Prepared Server 0.2.0-beta.4 with Dashboard and web in one image. Migration 51 records per-session client reports and pending reminders. Server rules accept Android build 4 or higher on Connect protocol 4. The server has no release feed or upgrade notifications. Administrators can review clients and queue audited reminders.
- [x] Prepared Android 0.2.0-beta.4 (build 5) with signed catalog verification, channel and compatibility filtering, release offers and Android-confirmed installation. Unsupported connections have recovery options and a separate Offline library. Older APKs need a manual first upgrade.
- [x] Added independent Server and Android tags, release notes and publication jobs with a combined dispatch option. Tested the catalog CLI and publisher with temporary keys and simulated GitHub responses. Verified duplicate version rejection, concurrent update failure, APK integrity checks and pinned deployment packaging. Actionlint, shell syntax and both loopback and LAN Compose validation passed.
- [x] Node 24 passed formatting and `npm run check` with 142 passes and one private SMB skip. Browser tests verified device reports, a reminder and preserving an unsaved form during a deployment change. Disposable PostgreSQL 18 passed 59 server tests and the client compatibility and reminder test.
- [x] Android built debug and release, passed 426 host tests with 17 conditional skips and passed the local HTTPS integration including paired version reporting. Lint had no errors, 26 debug warnings and nine release warnings. Unsigned APK checks passed, including a separate build with an ephemeral public key embedded.
- [ ] No live catalog, hosted workflow, production signatures, image publication or deployment was performed. Verify the [catalog setup](docs/release.md#4-bootstrap-the-android-catalog), both native image builds and a signed upgrade on actual TV and touch hardware. Confirm the Android permission screen, installer cancellation, successful replacement and new version report on relaunch before closing release verification.

## 2026-12-28 · Android navigation and motion

- [x] Updated the navigation rail, mobile tabs, Settings and shared motion timings. Explicit focus links retain the current category and last available control across Settings redraws. Added a dedicated TV navigation suite.
- [x] Debug APK, 174 Cinema and Screens tests including all ten categories, and TV suite selection passed. A baseline SHIELD run before edits finished three 300-move traversals with p95 frame times of 11.039, 10.216 and 10.111 ms. Compare against the completed browsing changes.
- [ ] Repeat navigation on physical hardware including locked categories, touch, large text and reduced motion.

## 2026-12-28 · Android artwork and details

- [x] Home shows a passive backdrop and title or provider logo. Continue watching and Next up carry episode coordinates into details. Changed artwork scaling, focus dwell, episode scrolling and Back restoration. Added repeatable sample artwork to the Android tests.
- [x] Built debug and passed 178 Cinema, Managed Providers and Screens tests plus a focused test of cached Back and disabled logos. All 12 profile tests passed including managed TMDB logo selection. Type checking and lint passed with existing diagnostics.
- [x] SHIELD passed navigation across all ten Settings categories, explicit Resume, manual override, late-reply cancellation, same-title artwork continuity and 900 poster moves. [Measurements](docs/performance.md#2026-12-28--android-tv-artwork-and-focus) include all three passes.
- [ ] Verify touch input and real high-resolution, multilingual artwork with authorized providers. Finish expanded title actions, source preferences and TV launcher support.

## 2026-12-28 · Android title actions

- [x] Added touch and TV menus for catalog posters, activity cards, watchlist and library entries. Existing collections and watched state use the same profile store. Dismissals preserve playback data. Server sync version 5 exchanges only checkpoint fingerprints for this choice and clients keep older-server changes local until a compatible snapshot.
- [x] Debug assembly, 185 Cinema, Screens and Discover tests, three server sync tests and the local HTTPS Android contract passed. A third client seeded a pre-upgrade dismissal without overwriting another device’s choice. Type checking and lint passed with existing warnings. The SHIELD priority run verified poster and Continue watching holds, explicit playback and focus recovery.
- [ ] Verify menu accessibility and touch input on physical phones and tablets. Continue with automatic selection, launch icons and opt-in TV rows.

## 2026-12-28 · Automatic source preferences

- [x] Settings → Playback offers Provider first (default), Best match and Always ask, preferred and maximum resolution, dynamic range, language, codec, file-size ceiling, provider order and wait. Manual takeover stays final. Only fresh candidates with known values meeting the configured limits qualify.
- [x] Sync v5 accepts these fields in member settings, templates and Dashboard locks. A device override changes only that device and yields to locks. The HTTPS two-installation test retained the first device’s local override while the second received its profile values.
- [x] Debug assembly and 191 Android tests passed. The 15 focused server tests, type checking, lint, production build and browser workflow passed, with existing diagnostics. SHIELD verified default priority, 3,494 ms to the Resume fallback, Best match selection via the remote and manual fallback for two over-limit options.
- [ ] Test real provider track labels and file-size coverage. Finish adaptive launcher artwork, opt-in TV channels and remaining browsing checks.

## 2026-12-28 · Android launcher assets

- [x] The gradient ribbon, adaptive foreground and background, themed silhouette, startup theme and five legacy densities share the Nuvora mark. A separate 16∶9 banner includes the full app name. [Reproduction instructions](docs/platforms.md#android-launcher-artwork).
- [x] Debug APK and 185 launcher, Cinema and Screens tests passed. Reviewed actual rendered icons and banners. AAPT reported both banner entries. The Android 11 SHIELD navigation run resolved the wide banner and adaptive icon and passed all ten Settings categories.
- [ ] Verify launcher-specific cropping, icon caching and user theme tints on physical phones and tablets. Continue with opt-in Android TV channels.

## 2026-12-28 · Private Android TV channels

- [x] Added Continue watching, Next up, Combined and Watchlist as four per-profile, per-TV choices. Each starts off. Protected links use the existing PIN and grant checks before opening details. Private posters use limited read grants. Clearing a channel invalidates its links and sign-out clears published rows.
- [x] Debug assembly, Android lint and 188 focused host tests passed. Type checking, repository lint and TV suite selection passed with existing diagnostics. On SHIELD, `npm run test:tv -- channels` passed both modes, including watch-only access, cancelled requests, real preview provider inserts and private poster reads, dismissal, both PIN outcomes, a fresh activity, no autoplay, opt-out, revocation and sign-out.
- [ ] The fixture intercepted Android’s approval dialog and kept rows unlisted. Verify launcher display, physical remote dismissal, reboot and OEM behavior manually on a designated test profile. Continue with Android library layouts and final regression checks.

## 2026-12-28 · Android catalog, Search and Media

- [x] Added passive title previews to wide grids, adaptive [phone](docs/images/android-grid-phone.png) and [TV](docs/images/android-grid-tv.png) controls, independent paging for Search providers, and Media artwork limited to visible rows. Back can retain Home while optional rows and images finish. A discarded Home cancels pending work.
- [x] Debug assembly, 188 Android tests, lint (zero errors), TypeScript, repository lint and TV suite selection passed. SHIELD ran the standalone and connected unified-library checks. Both priority runs kept the original selection when the delayed result arrived and preserved focus after a quick Back. [Timings](docs/performance.md#search-with-a-slow-catalog).
- [ ] Check source ranking when late track data contradicts a release label, the remaining provider-specific title actions and final Android and server regressions. Check physical phone and tablet layouts when available.

## 2026-12-28 · Source corrections and deadlines

- [x] The picker compares late track corrections against the remaining choices. A pending resolution check with a ceiling cannot trigger early playback. After a timed search, a first late result outside the limits offers manual selection. First match continues to wait for an eligible result.
- [x] Debug assembly, lint and 192 Android host tests passed, including out-of-order corrections, ties, the 720p label with a 2160p track, manual takeover and the late-reply paths.
- [ ] Exercise personal provider metadata when available. Continue with secondary title cards and final integration checks.

## 2026-12-28 · Saved and indexed titles

- [x] Added a [Watchlist and Collections preview](docs/images/android-watchlist.png), full catalog pages for saved titles without local copies and an updated list on Back. Indexed titles expose the same actions. An original playlist lookup verifies identity before adding progress controls.
- [x] Debug assembly, lint (zero errors) and 214 focused Android tests passed. The SHIELD unified suite passed in standalone and connected mode, including long presses on indexed movies and saved episodes, returning to the selected row and removing saved titles.
- [ ] Check direct provider cards and run final client and server regressions. Test touch and accessibility with physical phones and tablets when available.

## 2026-12-28 · Provider title actions

- [x] Added long presses inside movie and series addon catalogs, personal media server lists and custom server shelves. A direct provider choice rechecks the video and lists current editions. Personal editions reuse scanned identities. Xtream series expand on request with results limited to the selected playlist. Leaving a lookup cancels it.
- [x] Debug assembly, lint and 236 focused host tests passed. SHIELD `servers` passed standalone and connected with Jellyfin, Plex and Emby fixtures, including title actions, moving to the alternative 1080p cut, resuming HLS and revoking access. Both `addons` runs passed with focus, captions and resume.
- [ ] Confirm provider-specific fields and interactive controls against authorized household sources. Run full Android and repository gates and final SHIELD regression tests.

## 2026-12-28 · Android release regression checks

- [x] The file picker and history test now opens the phone’s account settings icon by its accessibility label. Back navigation runs on explicit regular and low-memory TV configurations. It verifies view reuse in one and a fresh row with the same title focused in the other.
- [x] The full host suite passed twice with 458 tests and 17 environment-dependent skips. All seven HTTPS contract tests then passed with their fixture. Debug and release assembly, both lint tasks and `bash infrastructure/check-apk.sh` passed. The local release APK is unsigned. The browser end-to-end test passed. The SHIELD repeated priority and server edition selection successfully.
- [ ] The private service, WebDAV, Samba, AllDebrid demo and scale benchmarks need their own fixtures. Continue with full-size TV artwork and the final gate summary.

## 2026-12-28 · Full-HD TV browsing and launcher verification

- [x] Added `npm run test:tv -- pages-hd` and verified all 900 SHIELD moves. Visible backdrops decoded at 1920×1080, 1280×720 in Low memory and 1920×1080 again. [Frame times, requests and memory](docs/performance.md#full-hd-artwork-on-shield). Added [phone](docs/images/android-home-phone.png) and [tablet](docs/images/android-grid-tablet.png) renders.
- [x] The adaptive icon now declares all layers together. APK validation verifies the app icon, launch entries and banners. Full host tests, assembly, both lint tasks, the release APK check, SHIELD navigation and all ten categories passed. Both SHIELD channels runs passed, including connected grant revocation. Repository checks passed with the optional SMB fixture skipped.
- [ ] Check physical launcher cropping and permission UI with a consenting profile. Address the Home header waiting for a public response when it already has a saved title.

## 2026-12-28 · Home with delayed or unavailable catalogs

- [x] Home uses the first saved title immediately. Empty public catalogs leave Continue watching usable with a separate retry. Default and custom layouts share a stable header slot. Returning from details reuses the selected card while pending rows wait for Home. Tests use generated fallback posters for synthetic IDs.
- [x] Android debug and release assembly, both lint tasks, 459 host tests and the unsigned release APK check passed. Lint reported 15 debug and nine release warnings with no errors. Seventeen host tests require optional fixtures. Node 24 passed `npm run check` with 142 passes and one optional SMB skip.
- [x] SHIELD passed `priority` with the catalog reply held until details opened. Back reused the original card and showed the late row. A repeat of `pages-hd` kept focus for all 900 moves with p95 frame times of 9.085–9.950 ms. The isolated test packages were removed.
- [ ] Verify the signed upgrade, touch devices and visible launcher prompts as described under [Resume here](#resume-here).

## 2026-12-28 · Local title logos on resume

- [x] New resume points keep the available title logo URL, rating, runtime and genres in the encrypted local library. Activity exports and the initial and incremental sync records use a shared set of portable fields. Older checkpoints still load with text fallback.
- [x] A saved episode showed its cached logo when both public catalogs were empty and the detail response omitted that logo. The storage test reopened the database and checked the backup, watch and episode fields. All seven Android HTTPS contract tests passed against the disposable server. The final host run passed 460 tests with 17 conditional skips. Both builds, lint tasks and unsigned release APK validation passed.
- [x] Rechecked the final Dashboard and provider changes with `npm run check` and `npm run e2e`. All 142 enabled tests passed. The SMB integration skipped without its share. The browser verified Best match, a 2.75 GB source limit and the existing family administration flows. No production release was dispatched.
- [ ] Verify the installed release with household metadata providers and physical touch devices. The next entry covers SHIELD checks after the local logo change.

## 2026-12-28 · Android browsing, episode controls and TV artwork

- [x] First entry covers the real page with a loading circle while the header and visible cards settle. Slow artwork has a two-second deadline. Subsequent focus changes switch the landscape, logo and details together, with a stable fallback until the title is revisited. The sidebar keeps its icon positions. Nearby rows load in the background and distant artwork is released. Encrypted, profile-scoped disk storage reuses originals across decode sizes.
- [x] Series headers are passive. Select plays the focused episode and a hold offers episode and season actions, series list controls and visibility for the matching checkpoint. Host tests cover the wrong-episode case, immediate hide and restore, held input during startup, late images, cache replacement, removal and isolation. TV, tablet and phone renders use synthetic data.
- [x] On Android 11 SHIELD, `pages-hd` verified all six visible posters and both header images on each reveal, 108 vertical and 900 horizontal moves, rapid sidebar reversals and Back. The two repeat passes made zero image requests. The separate 500-item `browsing` check kept focus across 480 moves with 13 card views. See [frame times and limitations](docs/performance.md#vertical-browsing-and-artwork-reuse).
- [x] SHIELD passed `priority`, including episode holds, manual source fallback and Back, and `navigation` for all ten Settings categories. Offline and connected `guide-refresh`, `unified` and `channels` passed. The four unlisted launcher rows covered PIN checks, 640×360 activity artwork, native progress, dismissal and grant revocation. After testing, the temporary packages and ADB forwarding were gone. The existing SHIELD installations remained unchanged.
- [x] Both APKs built. The debug signature and unsigned release package checks passed. Lint found no errors and reported 15 debug and nine release warnings. Android passed 473 host tests with 17 optional skips and all seven HTTPS contract tests against a disposable server. Node 24 passed `npm run check` with 142 passes and one optional SMB skip.
- [ ] Check touch interaction, physical launcher approval and cropping, authorized providers and the signed beta upgrade under [Resume here](#resume-here). No production release was dispatched.

## 2026-12-28 · Android TV focus, transitions and episode artwork

- [x] One animation drives the backdrop and title layers. A host test stepped through rapid reversals and compared opacity on each frame. TV sidebar outlines span each icon and label on either edge. Movies and Series group catalog, genre, year, sort and reset under Filters. Updated the phone, tablet and TV renders.
- [x] SHIELD `priority` used D-pad events to enter results, return to the query, keep the selection through a delayed response, open Filters and return to the grid. An old checkpoint with a series background and no image URL resolved the correct episode still in Continue watching.
- [x] SHIELD `channels` checked the actual images in the TV provider on Offline and connected profiles. Continue watching and Next up matched different synthetic episode colors. Combined retained each image. Both poster and thumbnail fields described the same 640×360 card. PIN, hide, sign-out and grant revocation checks passed. The isolated app and temporary forwarding were removed after testing.
- [x] Both Android builds, the debug signature, release package check and 476 enabled host tests passed with 17 conditional skips. Lint reported no errors, 15 debug warnings and nine release warnings. Node 24 passed `npm run check` with 142 passes and one optional SMB skip. Updated the existing SHIELD debug app in place, matched the installed APK digest and verified startup. The signed beta 3 installation stayed intact.
- [ ] Check visible launcher scaling on consenting household profiles and touch interaction on physical phones and tablets. The SHIELD test used unlisted rows. Exact episode stills depend on provider availability.

## 2026-12-28 · Combined beta 4 release preparation

- [x] Updated the [upgrade guide](docs/beta-4.md), changelog, both release descriptions and the Android catalog summary. Server and Android remain at 0.2.0-beta.4, migration 51 and build 5. Both tags and the GHCR image version were available at preflight.
- [x] Extended the active GitHub rule against moving or deleting tags to `android-v*` and `server-v*`, retaining `v*-beta.*`. Verified main-only environment policies, required publication review, presence of the expected secret names and both certificate fingerprint variables against beta 3. The configured public key verified the signed catalog. Release lint, unsigned APK validation with that key, actionlint and packaged Compose checks passed for loopback and LAN.
- [x] Node quality checks passed (142 tests, one conditional skip), along with npm audit, browser E2E, PostgreSQL 18 server and client-version tests and the Android HTTPS contract. The local Linux amd64 build passed proxy, revocation, beta 3 upgrade and rollback checks. Grype reported one Medium finding in ada-libs and no High or Critical findings. Both Alpine package indexes still offered SQLite 3.54.1-r1. Kept the pinned build.
- [ ] Hosted verification, native scans, signing, the signed in-place upgrade and public download checks remain pending. The workflow verifies the private catalog key against the public key after approval and before publication. The repository reports no branch protection on `main`. Review [maintainer access](docs/release.md#1-configure-main-and-the-approval) separately.

## 2026-12-28 · Illustrated beta 4 comparison

- [x] Compared the 24 commits from the last push (`4c1af22`) through `e86e2ff`. Verified the public beta 3 Home screenshot matches the previous branch version byte for byte. Added [side-by-side changes](docs/beta-4.md#what-changed-since-beta-3), a source selection example and illustrated GitHub release notes for both components.
- [x] Browser E2E passed with `NUVORA_SCREENSHOTS` enabled. The two Dashboard captures use disposable sessions, a simulated future offer and a sample profile. Node quality checks passed with 142 tests and one conditional skip. Publication remains pending.

## 2026-12-29 · Rust server foundation

- Created `rewrite/rust-server` from `d10573c`. The [migration matrix](docs/rust-migration.md) tracks the independent beta 5 candidate. Node remains the default. Do not publish or use the operator database.
- Verified the 174-operation OpenAPI reference and 51 SQL scripts. One unconstrained beta 4 PostgreSQL 18 benchmark imported 100,000 channels in 5.504 s with search p95 3.67 ms and peak Node RSS 278,412 KiB. This is not a paired cutover measurement.
- Installed Rust 1.101.0. Three Rust tests passed including beta 4 Argon2id and media vault fixtures. Disposable PostgreSQL 18 checks passed for 12 HTTP operations, restart, rotation replay, owner recovery, future and gapped schemas. A separate synthetic PGlite transfer preserved row counts, sequences, passwords and media and refused a populated destination.
- Continue with profile and user administration, owner transfer, and cross-runtime tests. No hardware, live provider, ARM64 or publication checks performed for Rust.

## 2026-12-29 · Rust family access and administration

- Compared 55 registered HTTP operations against the current beta 4 server using the same black-box assertions on separate disposable PostgreSQL databases. Both passed. Coverage includes profile PINs, grant changes, session rotation, owner transfer, device limits, player revocation, reminders, stale templates, theme inheritance, overview and audit authorization. Some routes have only rejection coverage. Complete behavior parity remains open.
- Four Rust tests passed. TypeScript checks passed. The previous full Node run passed 144 tests with one conditional skip. Clippy still reports unused vault code pending library integration.
- Continue with the connected library and encrypted streaming ingestion. Profile option queries, synchronized settings, settings templates and remaining parity gates are tracked in [the matrix](docs/rust-migration.md).

## 2026-12-29 · Rust library and playlist publication

- Rust now registers 79 HTTP operations. The paired PostgreSQL 18 runs passed with synthetic channels, movies, episodes and shows. Verified the reference vault can open Rust addresses, an interrupted quick import preserved 250 rows, a stale upload left the published list intact, and progress survived reimport and removal of a second playlist.
- Six Rust tests passed. TypeScript and Clippy with warnings denied passed. The portal test only staged an opaque reference. No external endpoints were contacted. Managed artwork and provider progress reporting await provider integration.
- Continue with channel editing, guide import and playback. The memory and cutover gates remain open.

## 2026-12-29 · Rust guide and channel controls

- Rust registers 101 operations. Paired beta 4 and Rust HTTP checks passed for locked profile writes, labels and numbering, thumbnails, channel moves, hidden channels, custom groups and guide publication. The guide fixture checks 56 simultaneous titles, cursor ties, invalid end markers, unmatched rollback, manual offsets and encrypted artwork. TypeScript and Clippy passed.
- Manual imports accept the beta 4 programme record stream. Provider XMLTV parsing, managed artwork, playback and large guide benchmarks remain. No remote services were used.

## 2026-12-29 · Rust direct playback

- Both PostgreSQL contract runs passed with 117 Rust operations registered. A simultaneous pair of starts on a capped source yielded one reservation and one conflict. Resume rechecked capacity, expired slots remained expired, repeated start reports respected history clears, and episodes, local recordings, addon and folder reservations were exercised. Replay has rejection coverage. TypeScript and Clippy passed.
- Rust serializes competing provider checks per profile. Managed addresses are blocked pending the provider and relay work. Continue with synchronization, settings and provider integrations.

## 2026-12-29 · Rust sync, templates and Dashboard serving

- Paired PostgreSQL 18 scenarios passed with 130 Rust HTTP operations and the authenticated sync WebSocket. Checked legacy receipts, version 5 JS fingerprints and restart retries, locked edits, stale records, leases, profile controls, section locks, admin templates and WebSocket revocation. The candidate batches socket authorization and tracks slow queries without forwarding SQL text.
- Built the release binary on Linux amd64. Verified production assets with gzip, Brotli, immutable hashed bundles and HTML revalidation. Seven Rust tests, Clippy, TypeScript and the repository checks passed (145 passing, one conditional skip). No Android device or full Dashboard browser run for Rust yet.
- Remaining HTTP coverage is concentrated in managed connections, streaming relays and backup tooling. Continue on isolated infrastructure. The compatibility suite checks selected behavior, not exhaustive parity.

## 2026-12-29 · Paired import measurement

- The Linux cgroup harness verified two CPUs and 1 GiB per process. At `05c5a3e`, one warm-up pair followed by five measured pairs of 100,000 channels showed 90% lower idle RSS, 82.27% lower high-water RSS, 14.17% lower median import time and 15.01% lower median search p95. See [method and results](docs/rust-migration.md).
- This early sample cannot qualify an incomplete server. Repeat with the full suite after provider and backup integration.

## 2026-12-29 · Rust provider controls

- Both beta 4 and Rust HTTP runs passed with 147 Rust operations registered. Tested connection visibility, assignments, reauthentication for reveal, redacted pickers, direct limits, layout and activity revision checks, stale updates, addon filters, and revoking a running direct player. The generated provider validation fixture matches the reference. Clippy, type checks and the provider unit test passed.
- These are synthetic configuration tests. Password exchange, live network access, scheduled indexing, metadata, managed playback and SMB remain unqualified. Continue with the provider transport and integration fixtures.

## 2026-12-29 · Native signed SMB

The Rust candidate now tests and indexes read-only private shares, stages one catalog for assigned profiles and issues opaque playback links. Bounded ranges recheck the slot and assignment while streaming. Both HTTP suites passed with 152 operations registered by Rust. Nine workspace tests, strict Clippy and TypeScript passed. An isolated signing-required Samba fixture passed nested scanning, stable IDs, full reads, range and suffix seeks, 416, disabled-link revocation, wrong password and prohibited hosts. NAS hardware, IPv6 and long streams remain untested. Next implement pinned provider HTTP, managed feeds and manifest relaying.

## 2026-12-29 · Managed HTTP and relay

Rust now pins provider DNS results, confines credentials to the configured origin, reads compressed M3U and several media catalogs, rewrites HLS and DASH and guards temporary artwork links. The private fixture passed denied LAN access, blocked redirects, failed-refresh preservation, range forwarding, Jellyfin sign-in, Plex, WebDAV, relay template checks, and artwork revocation. Eleven Rust tests, strict Clippy, type checking and both HTTP suites passed. Rust registers 153 operations. Real provider accounts, DASH variants, remote TLS redirects and replay devices remain unverified. Next cover scheduled catalog and guide refresh, provider-specific APIs and backups.

## 2026-12-29 · Scheduled guides

Implemented bounded streaming XMLTV, one-stage publication to assigned playlists, independent refresh clocks, retries and startup polling for ported provider kinds. Twelve Rust tests, strict Clippy, TypeScript and isolated provider tests passed. The one-minute scheduler published corrected guide data after a malformed feed without another catalog fetch. The fixture advanced the failed guide's retry time in its disposable database. Real-world feed variants, multi-hour runs and high-volume guide benchmarks remain open. Next port Xtream and Stalker.

## 2026-12-29 · Indexed provider catalogs

The candidate registers 154 operations. Added streamed Xtream and Stalker catalogs, lazy episode caching, registration checks, temporary playback resolution and existing-file browsing for AllDebrid, Premiumize and TorBox. Both HTTP suites, strict Clippy, type checking and 13 Rust tests passed. The isolated provider fixture rejected invalid logins and truncated catalogs, verified a single fetch across concurrent episode requests and blocked portal credentials on media requests. Cloud identity encoding was tested locally. Live accounts, signed download responses and hardware remain unverified. Next cover Plex linking, track and progress APIs, addons, metadata and backup interoperation.

## 2026-12-29 · Media server integration

Rust registers 159 operations. Added scoped Plex PIN and server selection, bounded track metadata and opt-in progress reporting. The beta 4 ticket test exposed a missing device check in Rust. Both services now accept a valid synthetic selection and reject expired, wrong-scope and malformed device tickets. The Jellyfin fixture returned only technical track fields. Fourteen Rust tests, paired HTTP checks, strict Clippy and type checking passed. Live PIN authorization and reporting to provider accounts remain unverified. Next implement addon and metadata contracts, followed by archive and restore.

## 2026-12-29 · Managed addon resources and metadata

The Rust candidate registers 165 of 174 operations. Added manifest, resource and filter checks, stream selections and header restrictions, subtitle and playlist support and metadata merging. Both HTTP suites, strict Clippy, TypeScript and the isolated provider fixture passed. The fixture checked TMDB-shaped results, manifest and catalog sanitization, relay headers, policy revocation, and legacy selections. External services, caption URLs and all metadata providers still need wider coverage. Next port archive creation, validation, scheduling and restore.

## 2026-12-29 · Rust archive interoperability

All 174 beta 4 operations on 145 paths are registered. Added encrypted manual, automatic and recovery files, session-bound streaming uploads, preview, grants and PIN mapping, transactional restore and sync epoch invalidation. Rust uses anonymous encrypted files and in-memory numeric mappings. Beta 4 remains the default.

The four original backup scenarios passed against Rust and disposable PostgreSQL 18 databases. They decode Rust exports in Node and submit Node-encrypted v1 and v2 archives to Rust. A Rust unit test replaces the JavaScript-only clock mock. The workspace passed 16 unit tests and strict Clippy. npm run check passed 147 tests with one conditional skip. The Rust contract matched the entire captured paths object and the PGlite copy test passed. Full scale, multi-architecture packaging, client validation, rollout and soak remain open.

## 2026-12-29 · Candidate image, clients and rollback

Built a separate version-matched Dashboard, tested in Chrome, and ran all seven Android ServerContractTest cases through the local TLS proxy against the debug Rust provider fixture. A separate Linux amd64 Alpine image with distribution OpenSSL and musl passed signed SMB, HTTP providers and scheduled XMLTV retry. The runtime excludes Node, Java and SQLite. The release workflow and default Compose image remain on beta 4. Added a separate native amd64 and arm64 candidate workflow. It has not run remotely.

The Grype image scan and separate CycloneDX Cargo scan passed the High and Critical gate locally with the December 28 database. Two Medium inventory matches remain for rsa. Rejected earlier Debian and static musl builds after scans. The beta 4 → Rust → beta 4 exercise preserved session cookies, grants, encrypted playback and provider data, schedules, archive review tokens and favorites. Clippy and npm run check passed. Beta 4 timed out receiving a single 2.6M-entry upload. Measure the same data as 26 successive 100k uploads on each runtime and record the distinction. Native arm64, sustained performance and cutover are still open.

## 2026-12-29 · Original workflows and populated upgrades

Ran 69 checks from the original connected workflow, profile and LAN provider, session duration, account sync and client version tests against Rust on PostgreSQL 18. Fixed retired route responses, device ID validation, Xtream errors and the distinction between empty and malformed XMLTV. The cross-process password-reset race uses PostgreSQL locks. All 51 populated upgrade boundaries preserved the session, progress, favorite, private URL and profile access. A beta 4 PGlite transfer to PostgreSQL survived Rust use followed by beta 4 rollback including scheduled backups, reviews and provider credentials. Added Android HTTPS to candidate CI. Remaining qualification includes sustained tests, large workloads and native arm64.

## 2026-12-29 · Extended performance harness

At c163f79 the five-run medians on 100,000 channels improved idle RSS from 131696 to 19732 KiB, peak RSS from 263588 to 51832 KiB and import time from 5511 to 4671 ms. One Rust run overlapped image building. This is preliminary amd64 GNU evidence. Added measured viewer, guide, activity restore and sync workloads, an eight-hour soak command and automated regression thresholds. The 10,000-row smoke run passed its data checks and flagged preview latency. The regression threshold test and a short soak passed. Full workloads remain open.

## 2026-12-29 · Large SMB reads and interrupted restore

The local signed Samba fixture passed on private IPv4 and IPv6 using a sparse file over 4 GiB. Verified the tail marker, a multi-block suffix, active transfer interruption and rejection of new reads after revocation. Against temporary PostgreSQL, interrupted a Rust restore after a media update using a trigger and a scoped connection termination. The entire change rolled back. The server continued to respond, restarted and successfully retried the original preview. Correlated failure and slow query logs excluded the test credentials, session, search and review token. Physical NAS and sustained load remain unverified.

## 2026-12-29 · Persistent local startup

Added npm run local:rust with an isolated PostgreSQL 18 volume, owner-only keys, loopback binding, separate backups and optional transfer from a stopped PGlite copy. Fresh and transferred synthetic installations both survived a full stop and restart on Podman. The disposable development command remains available. No existing home or Compose default changed.

The full npm run local:rust command passed both startup paths and restarts without manually setting Cargo, OpenSSL or container variables on this Linux host. Added a local-only OpenSSL build fallback and waited for Podman to release the database volume before restart. The packaged runtime continues using system OpenSSL.

## 2026-12-29 · Extended workloads and validator memory

The df8cc7d GNU executable passed the five-pair batched 2.6M entry workload with 85.28% lower import peak RSS, 52.16% lower import CPU and 8.96% lower import time. Search p95 increased by 2.28%. Rust also imported all 2.6M entries at once in a separate run, although the beta 4 single request timed out. All rows and series were verified. The 100k extended suite passed including 2,016,000 programmes, 100k restored rows, 100k sync edits and 16 viewers.

A slow small preview triggered a memory investigation. The validator update retained the frozen schemas, reduced archive and sync initialization RSS, and passed the 10k comparison with 31% lower median preview time than Node. The complete parity command, Chrome, Android, strict Clippy and npm run check passed (148 checks, one conditional skip). Rebuilt amd64 image 70adf827793c passed signed IPv6 and scheduled retry. Grype found no runtime matches and two Medium rsa inventory matches. Repeat full measurements and soak with this change. Native arm64 and release cutover remain open.

## 2026-12-29 · Updated release comparisons and ARM64 emulation

Both five-pair gates passed on the GNU build at 6359a99. For the mixed 2.6M batched workload the median peak RSS fell from 357872 to 51892 KiB, import elapsed time from 178988 to 161472 ms and CPU time from 35940 to 17216 ms. Search p95 was 1350.96 ms versus 1357.01 ms. The separate single Rust upload took 165.964 seconds. Beta 4 returned 408. The extended suite ended at 51904 KiB median high-water RSS compared with 367984 KiB for Node. Verified all medians from the individual samples. See docs/rust-benchmarks.json and docs/rust-migration.md for methods, scope and rollback.

The cross-built ARM64 executable ran with Alpine musl and OpenSSL under QEMU. It passed the HTTP suite, populated upgrade matrix, PostgreSQL and PGlite rollback, interrupted restore, 69 workflow checks and four backups. Grype reported no High or Critical inventory matches. The initial sysroot without OS identification raised a generic musl finding. After adding the signed Alpine 3.24.4 release package the distribution-aware scan reported no matches. This does not qualify a native release image. Finish the timed soaks, run the candidate workflow on native arm64 and verify release scans before switching the default.

## 2026-12-29 · Eight-hour qualification

Both capped Linux amd64 playback soaks passed. The updated 6359a99 binary ran for 28,800 seconds with 100,000 synthetic channels. All 1,910 rounds released their slots after a total of 13,838 playback starts and 69,190 search and heartbeat pairs. End-of-round RSS was 22,616 KiB initially, 22,984 KiB maximum and 13,864 KiB at the end. The earlier df8cc7d run passed 1,911 rounds. No media traffic or external credentials were involved.

The next release step is native arm64 verification through the candidate workflow, then release checks on both architectures. This machine is x86-64. Emulation passed but cannot establish native image behavior. No CI run, publication or deployment was triggered. Keep beta 4 as the default and retain it for rollback until the remaining release checks pass.

## 2026-12-29 · Native CI and pairing fixture

Pushed the rewrite branch for verification. [Verify Nuvora](https://github.com/NuvoraClient/nuvora/actions/runs/52529526061) passed at e3dc9bf. Both native Rust jobs passed the parity suite. The cold Android build took longer than the two-minute pairing code lifetime. The fixture now requests a fresh code immediately before review. All seven Android HTTPS scenarios passed locally against each server with the new fixture. The normal two-minute expiry is unchanged. npm run check passed with 148 tests and one conditional SMB skip. Run the fixed fixture on a cold runner and finish both sets of image checks.

## 2026-12-29 · Rust becomes the default for the server-only beta 5 branch

[Verify Nuvora](https://github.com/NuvoraClient/nuvora/actions/runs/52531264185) and the [native candidate run](https://github.com/NuvoraClient/nuvora/actions/runs/52531264207) passed at 6b52afd, including cold Android pairing, native amd64 and arm64 Alpine images, signed Samba, private providers, scheduled recovery and both scans. The previous measured memory and soak gates passed. The published reference is server-v0.2.0-beta.4 at d10573c. Android stays at build 5 on protocol 4.

The source build, Compose Dockerfile and local commands now run the Rust executable on PostgreSQL 18. Removed the Node server and Java share reader. The pinned beta 4 comparison is built only for regression and benchmark runs under dist/beta4. npm run dev supports first start, resuming, a one-time offline PGlite transfer, an optional setup code and stopped-server owner maintenance. The Dashboard uses the same server version as Cargo. A separately compiled debug fixture supplies synthetic provider responses only for tests.

Local verification included npm ci, npm audit, npm run check, all 18 Rust tests, 146 passing project tests and one optional external SMB skip, both 174-operation API comparisons, all 51 upgrade boundaries, PGlite transfer and both rollback paths, interrupted restore, local install and owner recovery, Chrome, seven Android HTTPS contracts and the individual library, guide, source picker, 100k export, restore and sync probes. Redacted diagnostics correlated a PostgreSQL failure and a transaction rollback with their HTTP requests. All tests used private fixtures. The published release and main branch remain unchanged. Physical Android hardware, a household NAS and real provider accounts were outside these checks.

## 2026-12-29 · Verification and release pipeline

The main verification workflow now includes the paired PostgreSQL checks on native amd64 and arm64, the Chrome and Android checks and the production image action. Verification and manual release share image builds, rollback with the pinned official beta 4 manifest, signed SMB, scheduled provider recovery and Grype gates for both the image and the target Cargo inventory. The release default is server only. Publication still requires a verified main SHA and environment approval. It checks both architectures and compares the approved licenses and CycloneDX files against the staged images.

The local amd64 image 0d2118ff6add passed fresh setup, synthetic FFmpeg decoding, revocation, upgrade, same-database rollback, dump recovery, signed SMB and the private provider suite with scheduled guide retry. Grype with the 2026-12-29T06:20:37Z database found no runtime matches. Two Medium records for rsa in the Cargo inventory remain, with no High or Critical records. Simulated release tests rejected mismatched or missing inventories. No tag, production deployment or release was created. Next verify the combined hosted jobs and repeat the performance checks on the updated executable.

## 2026-12-29 · Android dependency delivery in combined verification

The [first combined run](https://github.com/NuvoraClient/nuvora/actions/runs/52537632060) at c0ff365 passed both native PostgreSQL jobs. Maven Central returned HTTP 429 while Gradle fetched the Robolectric native runtime. Enabled the Gradle cache for branch verification and one delayed retry for that response from Maven Central. The Android runtime and release signing workflow are unchanged. Actionlint passed. A local exercise of the workflow step confirmed success, ordinary test failure, HTTP 403, a transient 429 and a second failure on retry. Verify the updated job on a clean hosted runner.

## 2026-12-29 · Global library search under mixed load

On a disposable PostgreSQL 18 library with 2.6 million synthetic titles, a rare lookup walked the ordered index and took about 1.25 seconds. Forcing a text index also penalized common terms. A lateral page with a bound cursor now lets PostgreSQL select the index using each term. The global search uses an unnamed statement because the sixth repetition of a common term could otherwise switch to a generic plan taking nearly six seconds. Typed library, playlist, history and guide paths keep their previous order and selection. Schema 51 is unchanged.

HTTP probes exercised repeated searches, missing terms, renamed live channels and deep cursors. A new test checks access, visibility, titles and pagination together. The paired harness now gates broad-search p95 separately from single-result p95. The 10,000-entry smoke comparison, npm run check, both 174-operation contract suites, 51 populated upgrades, both rollback paths, interrupted restore, Chrome and seven Android HTTPS tests passed. There were 18 Rust tests and 147 passing project tests with one conditional external SMB skip. Repeat release measurements and the eight-hour rotation on this build.

## 2026-12-29 · Immediate search after bulk imports

[All six combined checks](https://github.com/NuvoraClient/nuvora/actions/runs/52539864500) passed at ea55793. That revision passed the mixed 2.6-million-entry comparison with 85.56% lower peak server memory and 3.78 ms single-title search p95. It failed the extended comparison. Immediately after importing 100,000 live channels, Rust took 109.96 ms at p95 versus 3.52 ms on beta 4. Several viewer metrics regressed as well. The acceptance thresholds are unchanged.

With background cleanup paused, PostgreSQL chose the ordered ID index and discarded 99,999 rows. Flushing the pending GIN entries changed the same lookup from 105 ms to 0.05 ms in the database. The new build merges pending text index entries after large imports, library rebuilds and PGlite transfer when permitted. Users with delegated maintenance access can still refresh planner statistics. New tests verify search, index maintenance and that privilege boundary. Fresh 100,000 and 250,000-entry release probes with autovacuum disabled left zero pending pages. The last 50 lookups returned 1.94 ms and 4.70 ms at p95 during concurrent build work. These probes diagnose the issue separately from the paired release workloads.

Local npm run check and npm run test:parity passed with all 18 Rust tests, 149 passing project tests and one conditional SMB skip, both contract servers, all upgrades, both rollback paths, interrupted restore, PGlite transfer and local restarts. Chrome, all seven Android HTTPS tests and the production amd64 image upgrade, rollback, restore and revocation checks passed.

The rebuilt image 238124d05c6a passed the private provider suite with scheduled XMLTV recovery and mandatory signed SMB over IPv6, including ranges beyond 4 GiB. Grype reported no image matches and two Medium rsa records in the dependency inventory. Next, repeat the full paired measurements, the eight-hour rotation and hosted verification on the corrected build.

## 2026-12-30 · Server beta 5 release checks

[Verify Nuvora](https://github.com/NuvoraClient/nuvora/actions/runs/52555131480) passed all six jobs at 45ff907. The hosted tests covered Chrome, Android HTTPS contracts, all 174 beta 4 operations, all 51 populated upgrade boundaries, PGlite transfer, native Linux amd64 and arm64 images, scheduled provider recovery, signed SMB and beta 4 rollback. Both runtime scans reported zero matches. The Cargo inventories each reported two Medium findings for rsa and no High or Critical findings.

The [measured release build](docs/rust-migration.md#linux-amd64-results) passed all 48 comparisons against d10573c. Both workloads ran on one Linux amd64 host with PostgreSQL 18.7 outside the two-CPU, 1 GiB server limits. Each used one warm-up pair and five measured pairs. On 2.6 million entries in 26 batches, median idle RSS fell 84.72% and peak RSS fell 85.28%. The import took 12.53% less time. Single-title search p95 fell from 1,605.38 ms to 1.80 ms. On 100,000 fresh channels it fell from 3.75 ms to 1.73 ms. A separate single Rust upload accepted all 2.6 million entries in 172.85 seconds.

The eight-hour test completed 1,900 rounds with 13,775 synthetic playback starts and 68,875 search and heartbeat pairs. Every round ended with zero reserved slots. The process high-water mark stayed at the initial import peak of 52,352 KiB. This test exercised session management without transferring media bytes.

The benchmark report now retains the five samples per runtime for each comparison. A 10,000-entry smoke run checked the report format. The project suite recalculates the medians and changes from the recorded samples and reapplies the performance gates. Local npm run check passed with 18 Rust and 150 project tests. The optional external SMB case was skipped in that suite and covered in the dedicated private fixtures.

Next, review the rewrite branch and its scan reports. After approval and verification on main, publish Server beta 5 separately and keep beta 4 available for rollback. No release was published. Physical Android hardware, household NAS models and live providers remain untested.

## 2026-12-30 · Large Xtream catalogs and Android source checks

Investigated high PostgreSQL load and reports of **Checking…** on server-managed movies and episodes. The old picker could page through broad words, and opening a show could run maintenance against the whole playlist. The [ranked findings, timings and operator checks](docs/catalog-performance.md) use synthetic media and disposable PostgreSQL 18.7. No household database, credentials or playlists were accessed.

- [x] Added schema 52 and catalog lookup version 4. Preserve the previous API, profile isolation, visibility, manual links, episode identity and playback authorization. Bound interactive statements, cancel abandoned reads, share identical checks per profile and expose aggregate counters. Index scoped search, guide and series lookups. Keep playlist and library totals in the publishing transaction.
- [x] Managed Xtream streams up to one million titles per section. Compare ordered sections using an encrypted temporary file. Stage changed sections only and retain expanded episodes when provider metadata proves they are current. Reconcile only affected media on append.
- [x] Android uses one 45-second deadline for the picker. Closing or refreshing disconnects its requests. Existing results remain selectable after a timeout. A local HTTPS test exercised a Server-managed assignment, one match request per movie or miss and three requests per cached episode without broad library browsing.
- [x] Ran `npm run check`, `npm run test:parity`, `npm run e2e`, provider fixtures, Android debug assembly, unit tests, lint, `npm run test:android` and the small Xtream benchmark. The final project check passed 19 Rust tests and 158 project tests. The conditional SMB check passed in the isolated provider suite. The Android JVM run passed 479 tests with 17 conditional skips. All seven HTTPS contracts and the Xtream fixture passed separately. The Linux amd64 image passed upgrade, offline downgrade to the pinned beta 4 image, restore, proxy revocation, IPv6 providers and scheduled guide retry. Populated upgrades covered all 52 versions and a separate PGlite transfer.
- [x] Measured authenticated 100,000, 900,000 and 2.6 million entry fixtures. A one-million-title managed import took 113.36 s. Warm movie and cached episode lookups measured 1.82 ms and 3.69 ms p95 respectively. PostgreSQL used 20.37 ms of CPU for an identical refresh. With one changed show it staged 100,000 series rows, used 2.78 s of PostgreSQL CPU and expanded once for eight concurrent callers. The over-limit test rejected 1,000,001 input rows without replacing the published catalog. Initial imports and changed movie sections can still be expensive. A 900,000-entry schema 51 upgrade took 11.09 s to readiness and added 110.4 MiB.
- [x] The five-pair 100,000-channel comparison passed after quick imports began sharing the library indexes. Compared with beta 4, database size increased 6.66% and median import time went from 6,061 to 6,057 ms. Single-title search p95 improved from 3.57 to 1.74 ms. With 900,000 catalog entries, all eight scoped search cases used zero temporary blocks. The common movie term took 2.83 ms p95 and the rare one took 2.27 ms. A single mixed Rust import of 2.6 million entries took 222.41 s. Global single-title and common search p95 were 1.22 and 1.98 ms. The filtered movie and episode checks covered unique, missing and common terms. With 16 concurrent viewers querying all three seeded playlists, the nine calls per cached episode took 14.20 ms p95.
- [ ] Before shipping, qualify the new image on native arm64, review current scans and exercise playback and cancellation on physical Android TV and touch devices with an authorized provider. Check real PostgreSQL pressure during import and lookup using the [monitoring guide](docs/catalog-performance.md#monitoring). No eight-hour test ran for this change. The prior soak describes the earlier Rust build. No release, live upgrade or deployment was performed.

## 2026-12-30 · Item-level Xtream refreshes and connected guide counts

- [x] Schema 53 saves ordered per-profile comparison records on successful refresh. Apply additions, edits and removals in the publication transaction. Preserve alternate groups, manual selection, dated episodes and activity. Expire expanded shows without a reliable modification time on successful refresh and fetch them on the next open. Fall back to full publication when a baseline cannot be trusted.
- [x] Publish validated new Xtream lists in typed batches and bound media inserts for staged replacements. Expose interactive transaction time, episode provider time, expansion wait and Android debug worker wait separately. The [performance report](docs/catalog-performance.md#item-level-refreshes-on-schema-53) includes container CPU, file and anonymous memory, pressure and temporary writes. Docker and PostgreSQL resource settings are unchanged.
- [x] On one million synthetic titles, first-import PostgreSQL CPU fell from 115.13 s to 69.43 s. One movie edit staged one row and used 884 ms of PostgreSQL CPU, down from 900,000 rows and 87.55 s. The series edit staged one row and used 239 ms, down from 100,000 rows and 2.84 s. The comparison tables used 6.04% of the remaining persistent database. An unchanged refresh rose from 3.55 s to 3.81 s. Sixteen viewers completed 800 mixed checks during a managed edit at 10.05 ms p95. Also exercised 900,000 titles, two profiles at 100,000 titles, full personal publication and three playlists at 2.6 million entries.
- [x] Repeated single-title edits and sampled PostgreSQL maintenance. The 250 ms whole-container CPU target did not hold during background work. On a separate million-title run one movie edit overlapped an autovacuum worker and used 2.31 s of container CPU with 17 ms of tracked SQL. The next three edits after the worker finished used 31–35 ms of container CPU each. Verified the four read-only monitoring statements on a disposable database.
- [x] Added authenticated guide counts tied to a visible channel and position. Android shows the grid first and cancels pending counts on dismissal. With 2,016,000 programmes a filtered grid took 3.21 ms p95 and deep programme pages took 25.31 ms p95. Legacy inline counts remain available.
- [x] Passed `npm run check` with 20 Rust tests and 159 project tests. The conditional SMB case passed separately in the private provider suite. Chrome end-to-end checks, Android debug assembly, lint, 479 Android JVM tests with 17 conditional skips and all seven separate HTTPS contracts passed. Verified 176 server operations against 174 beta 4 operations, 53 populated upgrade boundaries, interrupted restore, local restart, PGlite transfer and offline rollbacks to schemas 52 and 51. A 900,000-entry schema 51 upgrade took 12.50 s to readiness. Re-upgrading from schema 52 took 20 ms.
- [ ] Before rollout, back up the installation and allow time and scratch space for the first full refresh. Verify pressure and source checks on the deployment host, physical Android TV and touch devices with an authorized provider. Native arm64 and release image scans remain pending for this revision. No production data, live subscription, deployment or eight-hour test was used.

## 2026-12-30 · Managed library imports and scoped search

- [x] Schema 54 extends change detection to managed sources while retaining per-profile catalogs. Validate a download once per connection. Keep encrypted scratch data and seek to changed entries during replay. Reuse strong M3U validators only when all assigned catalogs agree. Keep undated Xtream episodes subject to revalidation on the next open after refresh.
- [x] Increase Jellyfin, Emby and Plex pages to 500 entries with at most two concurrent reads. Back off to smaller sequential pages on errors. Tested rate limiting, capped, repeated and incomplete responses and changes affecting 1% and 20% of the catalog. Partial reads preserved the published data.
- [x] Queue large publications outside the database pool and slow batches when picker requests wait. Bound the rows sorted by the personal upload writer. Skip unchanged memberships. Share identical concurrent guide counts within a profile and test sparse programme pages over 2,016,000 entries. Added administrator counters and [reproducible benchmarks](docs/catalog-performance.md#library-imports-on-schema-54).
- [x] Compared three runs per build with one million synthetic Xtream titles. Median import fell from 79.21 to 62.64 seconds. PostgreSQL used 57.17 CPU-seconds, down from 69.04. Unchanged, series edit and movie edit refreshes took 2.78, 2.81 and 2.84 seconds. The new database was 4.35% smaller and comparison data used 6.34% of the other persistent data. A separate test with 16 viewers during initial import took 24.94 ms p95 per lookup with zero busy responses, interruptions or timeouts.
- [x] Measured million-entry managed and personal M3U imports, three media servers at 10,000 and 100,000 entries, quick uploads, two assigned profiles and three-playlist search at 2.6 million titles. The personal import fell from 332.74 to 105.10 seconds after bounding the sort. Its batched media statement wrote zero temporary blocks.
- [x] Passed `npm run check` with 20 Rust and 160 project tests. The conditional signed SMB case passed in private provider fixtures. Chrome, Android HTTPS contracts, 176 current and 174 reference HTTP operations, PGlite transfer, interrupted restore, local restart and all 54 populated upgrade boundaries passed. Verified offline rollbacks to schemas 53, 52 and 51, including restoration of independent playlist search.
- [ ] Profile initial publication to close the remaining gap to 55 CPU-seconds. Investigate rare filtered searches and disk contention during concurrent imports. Check real PostgreSQL pressure, authorized providers and physical Android devices, then requalify native images and scans before release. No Docker limits changed. No live deployment or eight-hour test ran.

## 2026-12-30 · Shared video catalogs

- [x] Compared three publication strategies on one million synthetic titles. Direct COPY and private index construction reduced median publication from 58.31 s to 12.86 s. Added schema 55 and an opt-in managed video catalog per connection. Preserve profile grants, stable media ids and activity. Keep live guide keys physical. Fall back to many-to-many publication for alternate memberships.
- [x] Added encrypted staging for personal named M3U, strong Xtream response validation, incremental XMLTV writes and bounded playlist search. Verified the [million-title results](docs/catalog-performance.md#shared-catalogs-on-schema-55) including five profiles with concurrent viewers. The full one-profile Xtream import took 23.34 s and used 20.07 PostgreSQL CPU-seconds. The five-profile import took 23.95 s with picker p95 of 4.69 ms. Managed M3U comparison data used 8.08% of the remaining persistent database.
- [x] Verified all 55 populated PostgreSQL boundaries, PGlite transfer, interrupted restore, archive export and preview, single-profile merge, offline rollback and reimport with preserved favorites, multi-group fallback and isolated playback. A named M3U import preserved retained provider activity. `npm run check` passed with the feature off and on (20 Rust tests, 160 project tests and one conditional skip per mode). The private provider suite covered signed SMB separately. The Android debug HTTPS benchmark passed with 100,000 live channels and 500,000 movies. Three-playlist search at 900,000 titles passed the shared buffer and temporary write limits for common, rare and missing terms.
- [ ] Real credentials, production PostgreSQL, native arm64 and physical Android hardware were not used. The schema 56 rollout below supersedes this earlier recommendation.

## 2026-12-31 · Automatic library upgrades

- [x] Enabled shared managed catalogs and private M3U publication without a feature flag. The first start of a new server version queues assigned server-managed sources even with timers off. Direct connections stay on the device. Local conversions preserve IDs. The Dashboard displays progress, retries and import counters.
- [x] Added resumable identity mapping, validated Xtream block reuse, duplicate video groups, targeted live and pinned edits, private upload comparisons, bounded quick batches and unchanged XMLTV detection. Larger paged reads stay within two requests and back off on provider errors.
- [x] Rehearsed disabled schedules, retries, manual refresh coordination, restart, automatic conversion, profile isolation, activity, archives, downgrade and reimport. Verified the [synthetic performance results](docs/catalog-performance.md#schema-56-measurements) in disposable PostgreSQL 18 containers without changing memory or CPU limits.
- [x] Verified all 56 populated upgrade boundaries, rollbacks to schemas 55 through 51, PGlite transfer and interrupted restore. A million-entry automatic conversion took 76.70 s with one profile. A five-profile fresh import and nine consecutive edits served 640 checks at 14.82 ms p95 during edits.
- [x] `npm run check` passed with 20 Rust tests and 161 project tests. The private provider suite covered the conditional SMB skip separately. The HTTP contract, Dashboard browser workflow and Android JVM HTTPS import fixture also passed. Across three playlists with 2.6 million entries, all eight first-page search cases passed the shared buffer limits without temporary writes. The full cached episode check across all three took 13.08 ms p95 with 16 viewers.
- [ ] Confirm peak space for conversion and rollback on real installations, typical provider latency, native arm64 images and physical Android playback. The first import can still exceed 20 seconds. Keep the measured limits and the cost of full provider downloads in release guidance. No eight-hour soak was run for this change.

## 2026-12-31 · Managed library rebuilds

- [x] Replaced managed identity checkpoints with a fresh validated feed on first migration to shared storage. Preserve user activity, settings, grants and playback. Switch atomically and hide retired rows from readers, sync, counts and archives. Reclaim at most 4,096 memberships per transaction and resume after restart. Untouched videos can receive new IDs and require new device-only matches.
- [x] Pipelined private COPY for large managed and personal imports, shared PostgreSQL maintenance memory between at most two concurrent index builds, requested gzip and reused encrypted Xtream sections within the refresh. Added Dashboard counters for bytes, index work and cleanup. Existing shared libraries retain incremental publication.
- [x] Verified the [schema 57 measurements](docs/catalog-performance.md#schema-57-measurements) on generated data. The million-title restart reached publication in 25.69 seconds, followed by 40.48 seconds of cleanup. Three fresh Xtream imports had a 17.12-second median. The movie and cached episode p95 medians were 3.44 and 6.72 ms. The maximum measured refresh record overhead was 8.07%.
- [x] Passed `npm run check` with 20 Rust and 161 project tests. The separate private provider suite covered the conditional signed SMB skip. Verified the HTTP contract, all 57 populated PostgreSQL boundaries, PGlite transfer, offline downgrades to schemas 56 through 51, browser checks and the Android HTTPS JVM catalog fixture. Reran the focused upgrade test, type checks and lint after adding orphan cleanup and missing playback coverage. Existing lint warnings remain.
- [ ] Reduce index work further. Fresh Xtream and managed M3U time, first-import PostgreSQL CPU and unchanged Xtream time still exceeded targets. One of three sustained picker runs exceeded 15 ms p95. Rehearse large multi-profile upgrades with real storage and authorized providers, then verify physical Android and native arm64. No production deployment or new eight-hour soak was performed.

## 2026-12-31 · Catalog imports and search

- [x] Added exact byte-span comparison and bounded encrypted replay for Xtream. Added a prepared full-body fixture alongside the original generated response.
- [x] Pipelined row encoding with binary COPY, stored encrypted personal upload frames as binary and added schema 58 indexes for exact keys and protected progress. Verified pending uploads across a downgrade to 57 and a restart.
- [x] Rehearsed fresh publication for five existing million-title profiles. Publication took 46.98 seconds with one retained address and 4,499,999 memberships queued. The measured cleanup took another 169.08 seconds and 3.04 GB of statement WAL. One profile published in 21.03 seconds. See the [resource and search measurements](docs/catalog-performance.md#schema-58-measurements).
- [x] Measured three new million-title databases. Median fresh Xtream import took 12.79 seconds and 17.88 PostgreSQL CPU-seconds. An unchanged response took 285 ms including generation, or 91 ms with the full JSON prepared. Sustained picker p95 was 10.08–13.70 ms.
- [x] Median managed and personal M3U imports took 11.43 and 12.35 seconds respectively. Persistent comparison data stayed at or below 8.07% of the other database bytes for the million-title fixtures. Docker limits stayed unchanged.
- [x] Kept per-request permission checks, added bounded shared searches and avoided visiting retired movie memberships in scoped searches. Checked global results from a second library, retired rows, cursors and the full index fallback. Deep searches across 300,000 titles took 4.76 and 5.16 ms p95 without temporary block writes.
- [x] Passed `npm run check` with 23 Rust tests and 162 project tests. The conditional signed SMB scenario passed in the private provider suite. Checked all 58 populated PostgreSQL boundaries, the offline rollback ladder through schema 51, PGlite transfer, HTTP contracts, browser journeys and the Android HTTPS JVM catalog. Exercised throttling and incomplete responses for paged sources. No eight-hour test ran.
- [ ] Validate the update on an authorized existing installation, including actual download latency, disk headroom, WAL retention and cold checks during cleanup. Verify physical Android playback and native arm64 release images and scans before publication. Full downloads without reliable validators, one-time index construction and physical cleanup still consume resources.

## 2026-12-31 · Catalog publication and search readiness

- [x] Published verified large partitions with browsing, exact matches and playback ready. Schema 59 retains existing search indexes. New GIN builds run serially in the background and resume after restart. Android retries searches that need an unfinished index. The Dashboard separates publication, indexing and cleanup.
- [x] Shared identical overlapping provider reads across managed connections. Verified separate catalogs for Xtream, M3U, Jellyfin, Emby and Plex. Added encrypted comparison records and a full upload fallback for connected personal M3U replacements. Checked revision conflicts, revoked access, metadata changes, pinned title and favorite preservation, overlapping addresses and structural fallback.
- [x] Repeated each million-title fixture three times under unchanged Docker limits. Median time to usable was 7.81 seconds for Xtream, 5.96 for managed M3U and 7.50 for personal M3U. A fresh schema 58 Xtream control took 11.26 seconds. The largest comparison overhead was 8.69%. See [schema 59 measurements](docs/catalog-performance.md#schema-59-measurements) for background cost, memory and concurrent checks.
- [x] Played a movie and an expanded episode during active indexing. Verified rollback and reuse of existing GIN indexes, interrupted index recovery, all 59 populated upgrade boundaries, PGlite transfer, HTTP contracts, browser journeys and the private provider suite including signed SMB. Rehearsed one and five 100,000-title legacy profiles with scheduling off. Backup and restore passed at 10,000 titles. At 100,000 titles export and preview passed but restore returned HTTP 413 during the automatic recovery export with two profile assignments. The existing 128 MiB encoded limit remains in effect.
- [x] Passed `npm run check` with 24 Rust tests and 163 project tests. The conditional signed SMB case passed separately with `npm run test:providers`. Built Android debug and passed 14 focused JVM tests. The Android HTTPS catalog test waited through indexing, read 50 result pages and confirmed that only the address change required another full upload.
- [ ] The five-second target remains open. Background indexing still costs PostgreSQL CPU. Five-profile sustained picker p95 was 15.95 ms. Verify actual provider bandwidth, cold storage, physical Android and native arm64 before release. No production deployment or eight-hour soak ran.

## 2026-12-31 · Persistent local library

- [x] Added [one-command startup](docs/local-library.md) with `npm run server` on port 18787. The service uses an owner-only home and a persistent Docker volume. The old disposable runner now refuses direct server launches. The previous temporary database was already gone and its contents could not be recovered.
- [x] Verified that replacing the PostgreSQL container kept the same database identity. Checked both requested accounts, profile PIN and repeat startup without a process change. A missing Docker context prevented startup. Kept private files outside Git.
- [x] Passed shell syntax, formatting, type checking, lint, release startup and `npm test` against the real service. The checks created and signed out their own sessions. The isolated regression suite and synthetic benchmarks were left separate.
- [x] Reproduced a refused direct LAN connection on the SHIELD with the loopback-only launcher. Removed the Nuvora ADB reverse rule and all launcher dependence on ADB. Bound the same server to the selected private LAN address and loopback, with the LAN origin for Android. Left the firewall unchanged. Verified HTTP 200 from the TV for status and health, an active Android session, the same database identity and loopback-only PostgreSQL.
- [x] The new live LAN check failed before the fix and passed afterward. Verified both accounts, PIN unlock and movie browse, search and exact matching against the populated library. A repeated start kept the same service process.
- [ ] No episode sample was available during the live check. Repeat after episodes are available. Report only counts, timings and status.

## 2026-12-31 · Fast source picking on real libraries

- [x] Deployed the Rust release build to the existing idle LAN service and updated the SHIELD debug APK in place. Retained the home, volume, accounts and app data. Verified the existing PIN and both media types through `npm test`. No tunnel or firewall change.
- [x] Catalog v4 reports expansion hints. The initial Android build published cached choices first and offered **Check more** after three uncached versions per playlist. The follow-up below replaces that button. Track reads reuse committed episode metadata and avoid materializing shared entries.
- [x] Added [dedicated live checks](docs/local-library.md#source-picker-checks). The previous five-version sequential flow took 4.57 seconds. Two new three-version batches returned their first new episode in 719 and 1,131 ms. The SHIELD published cached movie and episode choices in 235 and 407 ms on first open. Verified D-pad focus, additional choices, playback after a failed batch and return from both players. A normal refresh overlapped 192 lookups at 6.43 ms p95. See the [aggregate report](docs/catalog-performance.md#live-picker-measurements).
- [x] Passed `npm run check` with 25 Rust tests and 163 project tests. The conditional signed SMB fixture was skipped. Passed 93 focused Android tests, seven HTTPS contracts, debug assembly and the persistent library checks. No long soak, native ARM64 server validation or phone and tablet runs.
- [ ] Next resolve the 128 MiB recovery export limit behind HTTP 413 on large restores in isolation. Follow with provider refresh and indexing work, including attribution of temporary writes. Repeat picker checks on touch hardware before release.

## 2026-12-31 · Automatic episode checks and empty connections

- [x] Android now searches the remaining versions automatically and shows the number left on the current tab. Playlists take turns in batches of three with two provider slots across the picker. Background results preserve focus and cannot start playback. Each round has a 45-second deadline. Close and Refresh cancel outstanding work.
- [x] Empty tabs show their own status on focus or tap, with hover hints on Android 8 and later. A connection with no matching title no longer shares a warning with unrelated errors. Empty Xtream episode collections skip publication and remain eligible for a later lookup. Missing collections remain errors.
- [x] Updated the idle LAN server and SHIELD in place. A live episode search grew from 131 choices to 187 without input and took 201.62 seconds overall. The first result appeared in 251 ms. Verified the empty message with the remote and the clean result count on All. The final build showed 33 remaining checks, then one, then 173 sources with the counter cleared. See [the measurements](docs/catalog-performance.md#automatic-episode-checks).
- [x] Passed `npm run check` with 25 Rust tests and 163 project tests. The conditional signed SMB fixture was skipped. Passed 97 Android tests, seven HTTPS contracts, debug assembly, `npm test` and `npm run test:picker`. Physical touch devices and pointer hover remain untested. TV focus and the Android tooltip text have regression coverage.
- [x] Continued with isolated large-library recovery checks below.

## 2026-12-31 · Stabilization

- Home now seeks each authorized range. The isolated million-title test measured 0.143 ms SQL and 7.65 ms API warm p95 with zero temporary blocks. Passed the mixed ranges, disabled assignment, category, pin and Android idle policy tests. See [measurements](docs/catalog-performance.md#stabilization-measurements).
- Relay cleanup now defers eviction on a failed read. Passed its Rust regression and the Android deadline, queue and dismissal tests with debug assembly. Two workers rotate individual background checks and cancel their own sockets on timeout.
- The managed Xtream fixture passed expansion and re-expansion with indexed seasons and object keys. All 15 profile tests and focused Android queue, deadline, Cinema and local library tests passed. Empty responses skip re-querying and publication. Overlapping commits share a read.
- Passed six backup integration tests including interrupted transfer, invalid data, session isolation, configured limits, rollback and Live TV rank swaps. The 100,000-title shared fixture restored one profile and wrote a 214,789,352-byte recovery file. Stopped the first million-title restore after observing repeated growing-table scans, then removed that lookup on Replace. Larger repeat measurements follow.
- Restored one profile in 14.80, 127.36 and 385.97 seconds on disposable 100,000, one-million and 2.6-million-title installations with two profiles. The largest recovery copy was 5,628,244,656 bytes. A single feed exceeded the provider row limit and returned 502, so the largest test used four shared catalogs. The final parser metadata bound was covered separately.
- Dashboard Overview polls pending search indexes and stops on completion or close. The Chrome journey checked a 129 MiB attachment, cancellation of a stale search and paging through a 10,000-account directory. Rust, Kotlin and TypeScript agree across both half-hour changes on Lord Howe Island.
- The updated idle LAN service and SHIELD retained their existing data. Passed `npm test` and `npm run test:picker`. Home measured 8.42 ms warm p95. First playable choices took 323 ms for a movie and 217 ms for an episode. Verified short episode playback and release. Kept refresh and destructive recovery tests isolated.
- Passed `npm run check` with 28 Rust and 166 project tests. The conditional signed SMB fixture was skipped. Passed debug assembly, 494 Android unit tests with 17 skips, seven Android HTTPS contracts, HTTP compatibility, `npm run e2e`, managed benchmarks and guide checks. See [measurements and limitations](docs/catalog-performance.md#stabilization-measurements).
- Keep feature development paused. The nine-refresh picker sample met the goal at 14.90 ms p95 with little margin. Initial million-title publication still exceeds five seconds. Repeat on native arm64, phones, tablets and other TV hardware, check long playback and verify production disk headroom before release.

## 2026-12-31 · Configuration recovery and source refresh

- New server v3 and Android Offline v2 backups and automatic recovery copies skip playlists, media and downloadable data. Older files show a warning and supply configuration and personal changes only. Restore leaves the original file and existing catalogs in place. See [backup operations](docs/backups.md).
- A full server restore can recreate regular logins with fresh passwords, saved permissions and new PINs for missing protected profiles. Existing access requires explicit mapping. On disposable installations verified that a colliding local ID did not inherit progress and that fresh imports recovered favorites, progress and the startup selection. One job was queued per eligible connection, including a shared connection assigned twice.
- Personal records can wait for a matching source on PostgreSQL 60 and Android SQLite 22. Offline recovery runs per profile. Credentials remain optional. Linked M3U and Xtream imports use Android background work. Verify automatic recovery with real credentials on a clean replacement device before release.
- Disposable 100,000, one-million and 2.6-million-title fixtures produced 2,580, 2,580 and 6,500 byte recovery copies with one favorite across two profiles. The 10,000-row populated upgrade and rollback rehearsal passed through schema 51 after correcting the migration ledger.
- A new Android source check starts with an empty result set on Refresh, retains the selected tab and offers Retry on incomplete results. The isolated movie, addon and episode fixtures each exercised 50 refreshes and a changed addon response removed a source.
- Overlapping assignment preparation with indexing and reusing the normalized Xtream origin reduced a million-title import from 8.31 to 7.07 seconds at the median. The five-second goal remains open. Mixed cached checks during refresh measured 14.08 ms p95. See [measurements](docs/catalog-performance.md#schema-60-measurements).
- Passed `npm run check` with 29 Rust and 166 project tests, one conditional skip, Android debug assembly, 495 Android unit tests with 17 skips, Android HTTPS contracts and `npm run e2e`. Updated the idle LAN server and SHIELD in place. Passed `npm test` and `npm run test:picker`. The 66 picker reads recorded zero timeouts, interruptions or busy responses.
- The SHIELD showed 205 confirmed movie choices and 191 episode choices, each unchanged on two retries. All six checks reported incomplete coverage. First choices reached the UI in 194–377 ms. Returned the device to standby without playing a title or clearing data.
- Keep feature work paused. Check native arm64, phone and tablet layouts, extended playback, provider recovery on a clean device and production disk capacity before release. Investigate how much of the remaining publication time is spent on required indexes before changing the import path.

## 2027-01-01 · Playback and refresh jobs

- Sync version 6 stores release priority, Remux opt-in and subtitle order. Manual choices stay available. Automatic playback excludes tagged Remux releases by default, including next-episode matches. The Android and Dashboard editors hide the Remux row until enabled.
- Movie and episode controls show device time and estimated finish. The rotation test retained the same activity, Media3 instance and playback state. Home tests cover late shelf insertion and reattaching artwork after release.
- The player ranks embedded and addon subtitles together within the preferred language. Tests cover ties, one early upgrade, manual choices, file size limits, ASS/SSA timing and PGS/SUP bitmap assembly, clears and seeks. Direct P2P remains unsupported. A validated resolved HTTP stream can play.
- Multiview uses the selected playlist’s authorized allowance and keeps the account limit. Tested independent one-slot subscriptions on a shared host, a mismatched playlist, duplicate starts and existing session limits.
- Schema 61 records background refreshes. Closing and reopening the Dashboard preserves job state. Verified duplicate requests share one provider scan, connection retry after failure and a populated 10,000-entry upgrade and rollback to schema 51.
- Passed 29 Rust tests and 166 project tests in `npm run check`. One signed SMB fixture was skipped. Android debug assembly, 506 unit tests, seven connected HTTPS tests and lint passed. The general Android run skipped 17 conditional tests. Lint reported 32 warnings and zero errors. The HTTP contract checked 179 operations. Browser checks covered priority controls and refresh recovery.
- Updated the idle LAN service and SHIELD in place. `npm test` and `npm run test:picker` passed. Across 66 picker reads there were no busy responses, interruptions or timeouts. Warm median and p95 were 3.51 and 3.92 ms for movies and 3.32 and 4.20 ms for episodes. On SHIELD verified the disabled Remux switch, seven visible release choices, three subtitle choices, first-card Home focus and nonblank artwork areas. Left profile settings unchanged and returned the device to standby.
- Before release, follow the [hardware checks](docs/platforms.md) on a phone and tablet. Verify real ASS and PGS files, extended playback, audio and video continuity and simultaneous authorized live channels on hardware. No private media playback or live refresh was required for this check. Native arm64 and production storage checks remain open. The user deferred the five-second import target. The latest measured million-title median is still 7.07 seconds.

## 2027-01-01 · Multiview picture checks

- On the SHIELD, tested two authorized live channels individually, side by side and in reverse order. Both decoders advanced. One channel showed motion in either pane. The other was black full-screen and in both pane positions. Two independent MPEG-TS samples also showed no motion. An alternate HLS segment request failed.
- Switched the audio selection, closed the second pane and returned to the guide. Confirmed zero active reservations. No player or connection changes were needed for this check. Repeat with two moving feeds before signing off on simultaneous pictures and audible sound.

## 2027-01-01 · Refresh timestamps

- Schema 62 records completion for scheduled, synchronous and Dashboard refreshes. The Dashboard shows the finished time and next eligible job in Overview and connection details. Both use local date, time and zone. A shared database view covers managed connection eligibility and timers. Manual-only jobs have no invented deadline.
- Verified interval and clock timers, initial runs, retries, failed refresh backoff, reassignment, and suppression of stale counters. Chrome verified identical timestamps after reopening both panels. Reviewed 375-pixel screenshots using synthetic data. The 10,000-entry populated upgrade and offline rollback passed, including the return to schema 61.
- Passed `npm run check` with 29 Rust tests and 167 project tests. The signed SMB fixture was skipped. `npm run e2e`, `npm test` and `npm run test:picker` passed. Updated the idle LAN service in place. All four library jobs returned completion and next-run timestamps in one 4 ms request.
- The next time is the server’s eligibility deadline. A busy worker or the one-minute polling interval may delay execution. The existing physical phone, tablet and native arm64 checks remain open.

## 2027-01-01 · Multiview audio and scheduling

- Multiview starts on the added channel. In Offline and connected SHIELD tests, the D-pad switched to the primary channel and back. The audio output changed between PCM and AC-3 passthrough, only the intended audio track advanced and both videos continued. Leaving the pair restored primary audio and releasing both cleared the reservations. These are Media3 observations from synthetic feeds. Audible output at the speakers still needs an in-room check.
- Android profiles now sync Automatic, AM/PM and 24-hour clocks with sync version 7. The Dashboard stores a separate browser choice. Opening a relative refresh time shows its full date, seconds and zone.
- Library, playlist and guide timers support 15 minutes through 30 days and multiple times with separate days. The editors preview three runs. Tests cover midnight, skipped and repeated hours, week boundaries, duplicate times, independent guide timers, permissions, idempotent claims and older clients. Android can edit a personal connection schedule independently of credentials.
- `npm run check` passed 30 Rust and 170 project tests. The optional signed SMB fixture was skipped. Browser checks covered desktop and mobile layouts. The 10,000-row PostgreSQL upgrade and rollback checks passed. Android debug assembly and lint passed with 32 lint warnings. 510 unit tests passed with 17 conditional skips. Seven HTTPS integration tests passed separately, including the two-installation clock preference.
- Updated the idle LAN service and SHIELD debug app in place. The app launched and remained resumed. All four refresh jobs had finish and next-run timestamps. `npm test` and `npm run test:picker` passed. The 66 picker reads had zero busy responses, interruptions or timeouts.
- Check prolonged Android background scheduling under battery restrictions, physical phone and tablet layouts, and audible output on an HDMI receiver before release. Native arm64 checks and the deferred five-second import target remain open.

## 2027-01-01 · Cron schedules and player cleanup

- Removed the speaker and second-channel caption from Multiview. Loading, reconnect and error messages remain. In both Offline and connected SHIELD tests, both videos advanced while the remote switched audio twice. Media3 reported PCM and AC-3 output. Actual speaker output still requires an in-room check.
- Moved the browser clock preference to **Dashboard → Customization → Appearance** alongside the server default theme. Dashboard job timestamps are now plain text. Chrome checked both clock formats, the mobile layout, saved edits and invalid expressions.
- Added [five-field cron](docs/api.md#five-field-cron) for libraries, playlists, programme guides and automatic backups. [The editor](docs/images/cron-editor.png) previews the next three runs. Tests cover daylight saving gaps and repeats, sparse leap days, separate guide rules, recovery, edits and competing devices. Sync version 8 protects these schedules when used with earlier clients.
- Passed `npm run check` with 32 Rust tests and 171 project tests. The optional signed SMB fixture was skipped. Dashboard end-to-end checks, the PostgreSQL HTTP contract and PGlite transfer passed. Android debug assembly and lint passed with 32 warnings. 511 unit tests passed, 17 conditional cases were skipped and seven HTTPS cases passed separately.
- Updated the idle LAN service and SHIELD app in place. The app remained resumed. All four jobs returned completion and next-run timestamps. `npm test` and `npm run test:picker` passed with no busy responses, timeouts or interruptions across 66 picker reads. No live schedules were changed.
- Android requests periodic background checks every 15 minutes for clock schedules and can combine missed runs. Battery restrictions, physical touch devices, extended scheduling and native arm64 builds remain release checks. The five-second import target remains deferred.

## 2027-01-01 · Visual schedule builder

- Replaced the repeat menu on Android and the Dashboard with the [visual builder](docs/images/cron-editor.png). Use any value, one value, multiple selections or a stepped range in each calendar field. The generated expression is optional to edit. Rules show the chosen clock format and three upcoming runs. A new calendar schedule starts at 03:00 in the detected time zone.
- [Add rule](docs/images/refresh-editor.png) combines independent times and dates. Sync version 9 protects combined schedules on earlier clients. The earliest rule determines the next deadline and simultaneous matches trigger one job. A comparison of 192 weekly occurrences across four time zones found no changes after conversion. Existing elapsed intervals continue until explicitly replaced.
- The editor reports impossible dates and recurring daylight saving gaps. The next-run search covers two 28-year cycles. This includes a leap day restricted to a weekday across a non-leap century and avoids scheduling a job decades after the available time zone transitions end.
- The SHIELD remote set a daily 03:05 refresh without typing. The test package retained the rule across process restart and Android published an overdue playlist. Simulated phone and TV tests cover multiple selections, off-screen choices, ranges, separate rules, validation, cancellation and interval preservation.
- Passed `npm run check` with 33 Rust and 172 project tests. The optional signed SMB fixture was skipped. Chrome checked desktop and 375-pixel layouts, visual edits, automatic backups, invalid dates, daylight saving gaps and reloading a combined schedule. The PostgreSQL HTTP contract passed. Android assembly and lint passed with 32 warnings. There were 512 passing unit tests, 17 conditional skips and seven passing HTTPS checks.
- Updated the idle LAN service and SHIELD app in place. The app stayed resumed and all four jobs returned completion and next-run times. `npm test` and `npm run test:picker` passed with zero interruptions, timeouts or busy responses in 66 picker reads. No live schedule was edited. Physical touch devices and long-running checks under Android power restrictions remain open. The five-second import target remains deferred.

## 2027-01-01 · Android watch parties

- Added [private watch parties](docs/watch-party.md) for up to eight different profiles on one Nuvora Server. Guests preview an invitation and select their own source. The host starts, pauses, seeks, manages invitations and advances episodes. Participant status and automatic catch-up keep guest buffering local.
- Server commit `1eb620a` adds a monotonic room timeline, authenticated operations and a dedicated WebSocket hint. Rooms expire in memory. There is no schema change. Android commit `411be7b` connects Home, title and episode menus, source selection, playback authorization, Media3 controls and profile progress. Catalog identity requires an IMDb ID. Runtime matching permits a difference of up to five seconds.
- `npm run check` passed with 35 Rust tests and 174 project tests. The optional signed SMB fixture was skipped. The disposable PostgreSQL HTTP contract passed with 186 operations. Tests covered eight distinct viewers, the room limit, code rotation, host revocation, stale commands, independent reservations and permission failures.
- Android debug assembly and lint passed with 32 warnings. The unit run had 516 passes and 18 conditional skips. All eight checks in `npm run test:android` passed. Two simulated players used separate HTTPS sessions against a disposable server. The guest rejected a longer cut, switched to an addon reservation, buffered and caught up. The test used the host’s Start watching and Play next buttons. A separate test advanced eight simulated clocks through two hours.
- `npm test` passed against the existing library. The running server and installed Android app were left in place. Only one physical Android device was attached. Follow the [release checks](docs/watch-party.md#verification-before-release) with authorized providers on TV, phone and tablet, including remote access, real decoding, independent progress, connection loss and the timed eight-viewer run.

## 2027-01-01 · Paired watch party tests

- The paired test used Android Studio emulators. On this workstation the saved AVDs are `Nuvora_Phone_API_36` and `Nuvora_TV_API_36`. Start both with hardware graphics. For command-line checks the Android SDK emulator worked with `-gpu host -feature -Vulkan -no-window -no-audio -no-snapshot`. The software graphics configuration crashed during startup.
- `npm run test:android:party` passed with two Media3 players, independent signed-in profiles, two synthetic addon streams and a disposable Nuvora Server. Both roles checked invite entry, readiness, guest restrictions, host pause, seek and resume, and closure. The TV rejected an eight-second runtime mismatch, then joined with the matching copy. The phone kept playing during TV buffering. When the TV hosted the series, Play next matched its edition automatically and prompted the phone for a fresh choice. Both players waited for the host to start episode two.
- Each five-second window used 40 paired playback positions. The first full run measured 9 ms at the 95th percentile for the movie and 14 ms for the series. The TV recovered in 758 ms after restoring the stream. On the fresh saved profiles Android's fullscreen tutorial initially blocked the host. The runner now dismisses its specific system button. The repeated run measured 103 ms for the movie and 31 ms for the series, with 772 ms to recover. All four pauses matched exactly. These are local player timings with generated media. Display latency, remote connections, real providers and the eight-player two-hour test remain open.
- `npm run check` passed with 35 Rust tests and 174 project tests. The optional signed SMB fixture was skipped. The paired test runs separately. The persistent library and physical devices were left untouched by the emulator tests.

## 2027-01-01 · Live server verification

- `npm run test:live` passed with both existing Rust server accounts. The check unlocked the viewer profile, browsed movies and episodes, searched and matched sources, then signed out both sessions. It opened no provider streams.
- The running server’s API schema lacked the watch party routes. The service, accounts and assignments were left unchanged. Once the running build supports watch parties, verify [provider playback](docs/watch-party.md#verification-before-release) on the SHIELD and phone emulator with distinct existing profiles. Joining from outside the home network and the eight-player endurance run remain separate checks.

## 2027-01-01 · Watch parties with real providers

- Updated the development server in place. Both existing accounts advertised watch party support after restart. With owner approval, added nine missing connection assignments to the second profile. Both existing profiles now have all ten connections enabled. Verified the saved connection settings and original assignments after each change.
- Temporary instrumentation ran the Android client on a phone emulator and NVIDIA SHIELD over the LAN. The first attempt timed out at invitation confirmation on the TV. The retry located the confirmation across the app's visible dialogs. The phone then hosted a movie and the SHIELD hosted an episode using real addon streams. Both devices rendered video, enforced guest restrictions, paused, sought, resumed and closed the party. Fresh server sessions verified separate saved positions for both titles on both profiles.
- Over 40 paired samples in each five-second window, the 95th percentile of the absolute player position difference was 10 ms for the movie and 65 ms for the episode. Maximum differences were 13 ms and 65 ms. Both paused positions matched exactly. The samples used the room timeline for scheduling. These results measure player positions and exclude display and audio output latency.
- A third run selected distinct addon connections for the same episode. The SHIELD hosted. Across 40 paired samples the 95th percentile was 19 ms, the maximum was 22 ms and the paused difference was zero. The phone logged two unrecognized input format errors during this run. Both players reached the episode boundary, waited for the host and rendered the following episode after **Play next**. Both server profiles recorded a completion and a resume point for the next episode.
- Both temporary packages were removed. The updated server remained running with zero active playbacks. `npm run test:live` passed again. The live runs exercised LAN playback with app instrumentation. The controlled guest stall and runtime mismatch remain emulator-only tests. Physical remote input, tablet playback, off-network access and the eight-player endurance test remain open.

## 2027-01-02 · Pre-release audit

Both releases remain on hold. See the [audit report](docs/release-audit.md) and [schema 65 measurements](docs/rust-benchmarks-65.json) for the results and limits of this review.

- Fixed guide publication blocking sign-in, sparse activity replacement, a Dashboard credential race and an immediate-shutdown race. Schemas 63–65 reduce index storage and bound shared-title lookups. The extended comparison includes guide and restore batching. All three paired comparisons and 34 catalog, import and upgrade scenarios passed.
- `npm run check` passed 35 Rust tests and 177 of 178 TypeScript tests. The signed SMB case passed separately over IPv4 and IPv6. Compatibility, Dashboard browser, HTTPS, amd64 image, migration and rollback checks passed. The eight-hour schema 65 workload finished 1,904 rounds and 13,804 playback sessions with no reservations left after any round.
- Android debug and unsigned release builds, lint and 519 JVM tests passed. The 18 default skips passed in separate fixture runs. All 51 full TV regression phases passed across the SHIELD and emulator runs. Fixed stale channel timers stealing D-pad focus, bounded SHIELD playback thread and graphics allocations and verified both Multiview audio routes. Android 11 still retains released codec wrappers.
- Eight players on two Android Studio emulators followed 360 seeks in two hours after the session renewal fix. Guest position drift was 64 ms at p95 and 93 ms maximum. The slowest seek took 296 ms. The two-hour SHIELD playback repeat completed 223 switches and ended with 189 open descriptors, down from 1,073 before the fixes.
- The persistent server still runs the earlier build. Four expired guide statements were individually canceled to release locks. Both existing profiles regained catalog access, but the blockage recurred. The LAN movie guest did not become ready and later provider attempts could not complete. The earlier successful LAN checks predate this audit.
- Before promotion, fix the High advisory affecting two runtime packages, scan both native images and verify arm64. After backing up and upgrading the test server, check real guide publication, profile sign-in, playlist updates and watch parties with the existing accounts. Verify codec retention, signed upgrades, physical input, output and off-network playback. No publication, production signing or persistent database migration ran.

## 2027-01-02 · Development server and SHIELD update

- Deployed the Rust server, Dashboard and SHIELD development APK from `5ebd91f`. Verified the private PostgreSQL backup and matching keys before upgrading the existing database from schema 62 to 65. During shutdown the previous service needed one more expired guide statement canceled after 113 minutes. The new process matched the built binary. The library identity, keys, two accounts, two profiles and ten connections were preserved.
- The Dashboard assets loaded. Both existing logins, profile PIN, movie and episode search and source selection passed, including a live check with guide work active before and after it. Three connections recorded fresh guide updates and all four catalog jobs completed. The check found zero blocked database requests.
- The SHIELD update preserved the existing development installation and left the separate signed app unchanged. Verified the installed APK against the build and launched it in 716 ms. Movie and episode playback authorizations succeeded and released both slots without starting streams. Real video, cross-provider watch party and off-network playback still need retesting on this deployment.
