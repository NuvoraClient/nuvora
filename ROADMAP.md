# Nuvora roadmap

## Stabilization

- [x] Keep profile sign-in available during managed guide publication and bound database work by the refresh deadline.
- [x] Restore sparse activity in Replace mode, preserve Merge behavior and verify legacy archives through downgrade and re-upgrade.
- [x] Check that eight watch party sessions renew during playback and remain synchronized for two hours.
- [x] Bound SHIELD playback thread and graphics allocations and preserve focus when switching live channels.
- [x] Upgrade the [development server and SHIELD](PROGRESS.md#2027-01-02--development-server-and-shield-update) in place and verify both sign-ins during a scheduled guide refresh.
- [ ] Qualify Server and Dashboard on native arm64 and amd64 with clean image scans. See the [release audit](docs/release-audit.md).
- [ ] Verify Android codec cleanup, repeat the real-provider watch party checks and complete physical input, output and off-network testing.
- [x] Bound Home lookups and reconcile idle Android shelves periodically.
- [x] Verify playback cleanup and source check scheduling.
- [x] Verify Xtream compatibility and visible metadata lifetime.
- [x] Stream encrypted archives, stage identifier mappings and verify rollback at the configured limit.
- [x] Verify [shared recovery through 2.6 million titles](docs/catalog-performance.md#stabilization-measurements), pending-index polling, stale request cancellation and fractional clock transitions.
- [x] Exclude downloadable data from server and Android Offline recovery, migrate personal changes from older files, restore missing users and queue eligible connection refreshes.
- [x] Isolate manual source refreshes, show incomplete counts and offer a retry.
- [ ] Reach five seconds for a million managed titles. [Schema 60](docs/catalog-performance.md#schema-60-measurements) measured 7.07 seconds.
- [x] Add opt-in Remux selection, release order, subtitle priorities, file playback and the movie and episode clock. Retain playback during rotation and restore Home focus and artwork.
- [x] Switch the active Multiview audio renderer and verify PCM and AC-3 output transitions on SHIELD.
- [x] Clear the Multiview overlays, move the Dashboard clock setting into Appearance and show job times as plain text.
- [x] Replace schedule modes with a visual builder, preserve existing timers and combine independent calendar rules without duplicate jobs.
- [x] Support five-field cron rules, time zone previews and compatibility checks for refreshes and automatic backups.
- [x] Add relative job times, browser and profile clock settings, minute-to-day intervals and separate weekday times for library, playlist and guide refreshes.
- [x] Show the last completion and next eligible refresh on the connection and in Dashboard Overview.
- [x] Run Dashboard refreshes in the background with progress and enforce Multiview limits per configured connection.
- [ ] Repeat on native arm64 and physical touch devices and verify extended playback. The existing one-million-row provider response limit still applies.

## Android watch parties

- [x] Add private, code-based rooms on one Nuvora Server with distinct signed-in profiles, host playback controls, readiness, removal and reconnection.
- [x] Resolve each viewer’s movie or episode separately through the Android picker, including addons. Reject incompatible runtimes, recover buffering guests and wait for the host to advance episodes.
- [x] Test both host roles on paired Android Studio phone and TV emulators with separate addon streams, guest buffering, recovery, host controls and episode handoff.
- [x] Verify [provider playback on the LAN](PROGRESS.md#2027-01-01--watch-parties-with-real-providers) with the SHIELD and a phone emulator, both host roles and independent saved positions on the persistent Rust server.
- [x] Play the same episode through two different addon connections and verify the host can advance both players to the next episode.
- [ ] Repeat the [touch flow](docs/watch-party.md#verification-before-release) on a tablet emulator and check navigation with a physical remote.
- [ ] Verify joining, playback and reconnection from [outside the server’s network](docs/watch-party.md#watching-from-another-network).
- [ ] Measure drift, control latency and catch-up with eight players for two hours.

## Nuvora Server beta 5

This checkout targets Server beta 5 and includes companion Android source picker improvements for a future client build. Keep [server beta 4](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) available for rollback and use the [Rust migration guide](docs/rust-migration.md) for acceptance checks.

The native image scans, paired release workloads and playback soak below describe the earlier Rust build. The [catalog report](docs/catalog-performance.md) covers the new PostgreSQL and Android changes.

- [x] Preserve the beta 4 contract, including all 174 HTTP operations, synchronization events, the Dashboard and owner maintenance commands.
- [x] Port accounts, permissions, provider services, signed SMB, imports, guides, playback, activity, settings, sync, backups and scheduled work to Rust.
- [x] Verify persistent local PostgreSQL, all 59 populated upgrade boundaries, PGlite transfer, interrupted restore and offline rollbacks to schemas 58, 57, 56, 55, 54, 53, 52 and 51.
- [x] Add indexed catalog matches, an Android picker deadline, cancellable database reads and incremental managed Xtream publication. Measure [large catalogs](docs/catalog-performance.md) and database resource use across concurrent viewers.
- [x] Compare individual Xtream entries, publish new catalogs in bounded batches, invalidate undated expansions on refresh and load connected guide counts separately. Measure database CPU, temporary writes and pressure using the [catalog fixtures](docs/catalog-performance.md).
- [x] Extend incremental publication to managed libraries, bound media server pagination, share in-flight guide counts and measure imports alongside the picker. See [schema 54 results](docs/catalog-performance.md#library-imports-on-schema-54).
- [x] Enable [automatic library upgrades](docs/catalog-performance.md#automatic-library-upgrades) and profile grants without a fresh download for eligible managed video catalogs. Include private M3U storage, block comparisons, duplicate memberships, guide reuse and offline expansion.
- [x] Rebuild legacy managed video libraries from validated provider data, preserve activity, resume cleanup after restart and measure publication and cleanup separately. Pipeline large imports and reuse compressed Xtream downloads during structural changes.
- [x] Measure [one million titles across five legacy profiles](docs/catalog-performance.md#schema-58-measurements), optimize shared search during cleanup, reduce temporary M3U traffic and separate fixed-response Xtream timings from provider generation.
- [x] Publish verified large catalogs before broad search indexes finish. Resume interrupted indexing, retry incomplete Android searches, share identical simultaneous managed downloads and send changed personal M3U blocks with a full fallback. See the [schema 59 measurements](docs/catalog-performance.md#schema-59-measurements).
- [x] Keep a [persistent local library](docs/local-library.md) on port 18787. Verify database identity across container replacement, direct SHIELD access over LAN without ADB forwarding, both test accounts and PIN unlock. Keep fixture suites separate.
- [x] Search remaining episode versions automatically while viewers browse. Show progress and distinguish empty connections from failed checks on focus, tap and hover.
- [x] Deploy the bounded source picker to the SHIELD and local service. Verify cached matches, duplicate-heavy series, incremental results, D-pad focus, metadata-only reads and playback. See [live measurements](docs/catalog-performance.md#live-picker-measurements).
- [x] Resolve HTTP 413 during large backup recovery and measure refresh downloads, temporary writes and background indexing on disposable installations.
- [ ] Reach five seconds for one million usable titles with the same resource budget. Measure foreground work separately from search readiness and total database cost.
- [ ] Qualify rebuilding, disk headroom and concurrent viewer latency on large existing installations with real providers. Check full downloads, mixed personal lineups and large replacements under load.
- [ ] Repeat the updated picker checks with a large authorized managed Xtream source on physical phone and tablet hardware before shipping the Android build. Repeat image qualification on native arm64 before server publication.
- [x] Exercise Chrome, Android HTTPS contracts, private provider fixtures and the non-root Linux amd64 image. Scan the image and Rust inventory.
- [x] Pass five measured pairs for 2.6 million batched entries, 2,016,000 programmes, concurrent viewers, 100,000 restored rows and 100,000 sync edits.
- [x] Verify eight hours of synthetic playback on the release build at 45ff907. All 1,900 rounds released every reservation.
- [x] Run the PostgreSQL parity suite on native Linux amd64 and arm64.
- [x] Verify pairing after a cold Android build and exercise signed SMB and scheduled recovery in native amd64 and arm64 images.
- [x] Switch the implementation, local development and production Dockerfile to Rust. Retire the Node service and Java helper.
- [x] Require native image checks, inventory scans and rollback in the main verification workflow and the manual release workflow.
- [x] Exercise repeated rare and common searches, late cursors, renamed channels and profile isolation in global library results.
- [x] Run all six combined verification jobs on the default Rust build.
- [x] Verify immediate search after a large import and library restore with PostgreSQL background cleanup disabled.
- [x] Repeat both comparisons, the playback soak and [all six verification jobs](https://github.com/NuvoraClient/nuvora/actions/runs/52555131480) after index maintenance. All 48 measured comparisons passed.
- [ ] Review a verified main commit and publish Server beta 5 separately when authorized.

[PROJECT_SPEC.md](PROJECT_SPEC.md) governs scope. Each row describes an acceptance gate. Track partial work in [PROGRESS.md](PROGRESS.md) and apply section 29 to every feature.

## Android browsing

First entry waits for the visible cards and header with a two-second artwork fallback. TV and tablet grids share a passive title preview with a single animation for text and artwork. A compact Filters menu leaves the backdrop visible. The TV sidebar highlights the entire row. Search has a direct D-pad path into results and back. Episode holds offer playback, source, list and watched controls. [Vertical browsing and artwork reuse](docs/performance.md#vertical-browsing-and-artwork-reuse) covers scrolling, sidebar position, cached launches and return from details. Host tests verified that Home shows a saved episode and cached title logo and restores focus with empty public catalogs. Progress sync and Offline activity exports exclude artwork links. The [SHIELD benchmark](docs/performance.md#full-hd-artwork-on-shield) verified full-HD backdrops in Automatic, 720p in Low memory and focus on all 900 moves. Search streams results from independent catalogs. The SHIELD kept focus as a late result arrived and restored season and watchlist navigation in both modes. Check split-screen resizing and touch navigation on physical tablets.

## Android TV channels

All four optional rows passed Android 11 SHIELD checks with synthetic media. The three activity rows publish 640×360 cards in both launcher image fields, with episode stills, badges and separate progress. Watchlist retains its own artwork. The standalone and connected runs checked privacy consent, isolated previews, a fresh PIN prompt on warm and cold entry, preserved progress and cleanup. Check the launcher’s own approval and dismissal UI, artwork after reboot and availability across TV brands.

## Android launcher

The adaptive and monochrome layers passed safe-area tests. The SHIELD resolved a separate banner and square adaptive icon. Check actual launcher cropping on Google TV and Android phone and tablet models.

## Android navigation and motion

All ten Settings categories passed the D-pad return test on SHIELD. The same device verified details-first browsing, steady backdrops and explicit Resume. Repeat with large text, reduced motion, managed controls and keyboard navigation on tablets.

## Automatic source selection

Provider first, Best match, Always ask, individual device overrides and automatic limits have host coverage. The SHIELD played the selected priority and quality variants, then fell back to a manual list when neither passed the resolution ceiling. Host tests cover corrections, pending height checks and manual fallback after a late reply. Verify incomplete track and file information with authorized household providers.

## Android title actions

Catalog holds, saved positions and episode selection passed host checks. SHIELD verified long presses on the grid, Continue watching, indexed editions and saved episodes. Host tests verified a saved series with no scanned copy, season actions and a paged return to Watchlist. Standalone and connected SHIELD runs checked addon actions and direct Jellyfin, Plex and Emby edition selection with fixtures. Confirm the bottom sheet with touch and screen readers. The SHIELD also removed a hidden title from both activity rows and retained the checkpoint.

## Cinematic Android and web redesign

Keep existing destinations and layout defaults. Host checks cover artwork, grid navigation, episode actions, profile-ranked playback and manual takeover. Browser coverage includes setup, account tools and Dashboard administration. An Android 11 SHIELD verified ranked playback, the three-second fallback and manual selection with synthetic providers. Catalog focus restoration and guide navigation passed in both modes. Check decoder failure recovery, large text, reduced motion and physical remote and touch input across TV, phone and tablet hardware. See [platform checks](docs/platforms.md).

## Recurring schedules and navigation follow-up

Android and the Dashboard share a visual schedule builder for recurring provider refreshes and backups. Users can combine calendar rules and edit the generated cron expressions. Migration 50 keeps the previous interval schedules. Verify long-running Android background delivery under power restrictions and cross-device timing with different time zones. On SHIELD, Down moved directly from a season tab into its episodes and Up returned to that season in Offline and Connected modes. The browser profile omits file import.

## Home artwork and Resume

Keep artwork stable when moving from Resume to a matching Continue watching or Next up card. Verify the episode action still follows focus and a different title can replace the backdrop.

Check cancellation between Xtream series matches and stable Home focus during background episode imports. Confirm that changes to Continue watching, layout and permissions still reach Home. Repeat with a large managed playlist on phone and tablet.

## Live TV stream selection

Android prefers advertised MPEG-TS for Automatic playback, including Multiview. Check real provider availability, automatic recovery and saved overrides across devices and buffer settings.

## Memory and performance verification

The [application-wide review](docs/performance-audit.md) records the disposition of each finding. A SHIELD running Android 11 completed 900 paged Home moves with delayed art. Artwork requests fell from 979 to 193. End-of-run memory grew and frame time results varied. Verify retained pages and image memory on physical low-RAM boxes, test sustained server loads on a NAS, investigate release shrinking separately and measure an app-specific baseline profile on representative journeys.

[PostgreSQL browsing benchmarks](docs/performance.md#postgresql-source-picker-and-live-tv) cover source lookup, guide groups, ordered paging and programme search. Request diagnostics and the restricted-role upgrade passed local checks. Verify index growth, import overhead and sustained CPU and RAM on representative server hardware.

Host tests cover picker dismissal, Home card recycling, Direct database replacement, portal streaming, backup pagination and batched session checks. The SHIELD passed repeated Home navigation at two speeds. Local PostgreSQL 18 passed a near-limit activity restore and 100,000 version 4 edits with one writer row. See [measurements](docs/performance.md#2026-12-26-browsing-restores-and-sync). Check distinct catalog pages and artwork on low-memory Android TV and Fire TV hardware. Repeat export and restore on a NAS. Monitor older clients that still require per-operation receipts.

## Android keyboard behavior

Check dedicated search, PIN prompts and form entry with a TV remote, touch and a hardware keyboard. Verify Next, Done, Back and validation recovery. Keep the editor and cursor stable as results arrive. Confirm optional filters stay closed during navigation.

## Android profile chooser

Verify first focus, PIN recovery, header navigation and access to every profile with touch and D-pad controls. Check the balanced rows and long profile names on physical phones and tablets alongside the SHIELD.

## Android settings administration

Keep Dashboard controls and reusable templates aligned with the portable preference schema. Check inherited defaults, profile overrides, enforced values, release and the first sync from an older client. Verify metadata selection, source ranking and all four playback segment modes without changing provider access. Keep OS permissions and local files device-specific.

## Addon integration

Check that movie and episode source tabs and the reorder menu exclude incompatible addons while enabled subtitle resources remain available in Tracks.

Android groups subtitle results by language and uses addon fallback for a preferred language. Verify delayed providers, embedded track priority, manual overrides and long release names on TV and small phones.

Check source lookup latency on large libraries and preserve provider ranking as results arrive. Global Search covers movies and series. Verify channel and programme matches in Live TV with playlist, group and favorites filters.

Verify profile-specific provider choices and source ordering, catalog access from Home and assigned connections, large TV catalogs with paged schedules, and independent track scrolling on wide screens.

The source picker uses compact, variable-height rows. Check both phone and TV layouts with long filenames, several audio tracks and late results from other providers.

Android and Dashboard support resource selection, default Home rows, global Search, metadata priority, playback links, subtitle switching and addon playlists with schedules. See [compatibility and limits](docs/providers.md#android-addon-compatibility). Physical phone, tablet and third-party provider coverage remain ongoing checks.

## Goal 14 · Production readiness

**Goal 14.5 is complete.** [Nuvora 0.2.0-beta.1](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.1) shipped on 2026-12-22 with a signed universal Android APK, Nuvora Dashboard and Nuvora Server images for Linux amd64 and arm64. The [candidate report](PROGRESS.md#2026-12-22--beta-1-candidate-report) covers the SHIELD checks and deployment rehearsals. The [publication record](PROGRESS.md#2026-12-22--beta-1-publication) confirms signing, approval and anonymous downloads.

[Beta 3](docs/beta.md) used one tag and Android build 4. [Beta 4](docs/beta-4.md#what-changed-since-beta-3) introduces independent [Server](docs/releases/server.md) and [Android](docs/releases/android.md) releases. Server, Dashboard and web remain a single deployment. Server migration 51 stores device status and pending reminders. Android build 5 introduces the installer and checks the server’s supported protocols against a signed catalog. Self-hosted upgrades remain manual.

The signed catalog is initialized and both component tag patterns are protected. Before shipping, run hosted verification and review the native scans for the [combined release](docs/release.md#publish-a-beta). Check a signed upgrade from beta 3 on a test device, then verify the first subsequent in-app offer on TV and touch hardware. Exercise cancellation, permission denial, successful installation, device reports, offline recovery and an Android-only release with the same server. Verify anonymous downloads, image architectures and catalog promotion.

The [server image scan follow-up](PROGRESS.md#2026-12-25--server-image-scan) passed locally on AMD64 and a cross-built ARM64 inventory. Repeat the native builds and scans on the updated commit. Restore the distribution SQLite package when both architectures have a verified fix. See [release maintenance](docs/release.md#server-sqlite-package).

Goal 14 remains open. Prioritize beta feedback and test playback and synchronization between SHIELD and a physical phone or tablet. Phone and tablet support remains experimental. Operators manage remote access. Track two-factor authentication and parental controls separately. The web build covers administration, profiles and pairing. Playback requires Android.

## Android playback updates after beta 1

The SHIELD advanced without a picker on an addon through Play next and on an Xtream playlist through autoplay. Retry PenguPlay with a working stream. On hardware, verify that a missing or ambiguous release opens the picker and **Show sources** stops automatic selection. Verify one-press Skip and Play next on additional remotes with the controls hidden. Check that the player offers one action at a time across previews, credits followed by a scene and final credits.

The follow-up TV interface includes six-column browsing, Home rows that scroll to their headings, long-press watched menus, restored hero artwork, Next up and stable track details. The source picker starts at the top and retains focus as results arrive. Background Home updates wait while the viewer browses a catalog or chooses a source. Check scrolling on additional displays and provider metadata coverage with authorized catalogs.

The working tree includes source ordering, shared catalog progress, watched actions, TheIntroDB controls, Play next, buffered pause and navigation updates. Before release, verify them on a second physical device and repeat the signed-in picker check with refreshed Xtream catalogs and all assigned providers. See [verification](PROGRESS.md#2026-12-23--android-playback-and-navigation).

## Family verification after beta 1

The [family verification suite](docs/family.md#rehearse-family-setup) covers profile access, Direct playback, sign-out and backup recovery. The SHIELD Watch picker showed Jellyfin video and both audio tracks, omitted empty Xtream details and left reservations at zero.

Validate profile layouts, adaptive recording quality and recording limits with two different physical devices. Check extended MPEG-TS capture across job changes and rolling DASH with authorized providers.

Expand the SHIELD checks to a second device and profile-only progress reporting to a real media server. Verify the guide artwork fallback on a second device and repeat the managed addon HLS test with a reachable delivery host. Check episode matching against a real Emby library and file selection on a Direct media server with multiple versions of one title.

Test the signed SMB reader against a family NAS and verify long playback on Android TV.

Exercise Direct device catalogs with two physical Android installations and approved providers. Repeat the generated recording checks on supported Direct and server-indexed channels. Parental controls remain a separate milestone.

Repeat per-profile visibility, encrypted restore, Offline profile cleanup and backup removal on physical phones and tablets.

Repeat the isolated Stalker Portal checks with provider authorization. Verify registration, guide matching, fresh links, capacity, revocation and credential backup separately from Android imports.

Check managed Jellyfin and Emby sign-in, Plex approval, cloud refresh and playback with real authorized services. Verify metadata fallbacks and connection visibility across phone, tablet and TV using the [Android checklist](docs/platforms.md#android).

See [progress](PROGRESS.md#resume-here) for the remaining hardware and provider checks.

The Android redesign before Goal 12 spans phases 3–7. Check movie progress on posters and title pages, independent episode progress on series pages and in the player, separate addon tabs, redirected media, cached navigation, last-success refresh scheduling, held guide keys, playback speed and recovery from stalled live segments. Verify catalog artwork before adding sources, focus across scrolling lists, bounded playback checks, group filtering in provider order, background XMLTV recovery, reversible lineup selection and remote and touch playback controls in Offline mode and connected accounts. Also verify device-scoped resume cards, account identifier removal, episode and channel pickers, measured media speed, filtered guide totals, hourly refresh options and bulk playlist changes. See [verification status](PROGRESS.md#android-catalog-and-live-tv).

| Phase                     | Acceptance gate                                                                                                                                                              |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 1 · Foundation (active)   | Build and test the shared core, database migrations, API contract, design tokens, client shells and real playback on supported targets. Reproduce checks in CI.              |
| 2 · Server and accounts   | Deploy persistent services, bootstrap exactly one administrator, manage users, pair and revoke devices, enforce overrides through the API and Dashboard. Test recovery.      |
| 3 · Application interface | Navigate home, discovery, library, details, search and settings with keyboard, touch and TV remote. Restore focus after back navigation.                                     |
| 4 · IPTV                  | Stream M3U, Xtream, Stalker and XMLTV imports. Verify unchanged and rolling refreshes preserve favorites. Benchmark section 12 datasets and navigate the virtualized guide while importing.           |
| 5 · Providers and addons  | Validate documented addon contracts, media servers, debrid, local and network sources against authorized fixtures. Isolate provider failures.                                |
| 6 · Unified library       | Merge metadata without losing source choices. Verify search, recommendations, collections, favorites and watchlists.                                                         |
| 7 · Playback              | Measure startup and recovery from delayed live segments on hardware. Record codecs, subtitles, audio, HDR, multiview, catch-up and recording capabilities per platform.                                 |
| 8 · Synchronization       | Reconcile offline edits and intentional resets across two devices. Enforce settings and export restrictions. Rehearse versioned backup rollback.                             |
| 9 · Customization         | Persist and reset themes, home layouts, navigation, remote mappings and device preferences under policy.                                                                     |
| 10 · Release              | Pass security, accessibility, localization and section 24 performance checks. Test installers, upgrades and restores. Publish compatibility, licensing and release evidence. |

## Android first

The [Android session goals](docs/goals.md) group work across these phases into 14 numbered scopes. See [Resume here](PROGRESS.md#resume-here) for the next task.

Develop the full Android client across the phases above. Continue Nuvora Server, shared services and the administrative Dashboard alongside Android. Preserve existing player clients and defer further browser player, desktop and Apple development. The cross-platform acceptance gates remain in the permanent specification.

Prioritize connected Home and navigation, title details, standalone library and import, TV guide and providers, then playback, synchronization and customization. Test on phones, tablets and TV, including the Shield when authorized. Keep account controls and recovery moving alongside the interface work.

## Early integration gate

Before broadening provider coverage, test section 31 end to end. Start a server, create the owner and a user, connect, import authorized M3U, browse live and on-demand media, play a stream, save and resume on a second client, and verify an enforced setting. This crosses phase boundaries without closing those phases.

The section 31 workflow passed in Chrome using synthetic media. Linux container restart and Android compilation passed. Apple work is deferred by user request. Continue Android and server milestones independently. No phase has met every acceptance criterion.

Phase 2 now supports one-time code pairing, revocation, per-user appearance overrides and audited administrator resets of regular user passwords. A server operator can recover the owner password and transfer ownership locally. Browser and Android sessions use rotating refresh tokens. Themes support group defaults and device choices under an enforced administrator lock. Administrators can list and revoke individual member sessions. Manual and QR pairing show the account and server for confirmation before redemption. Both Android and browser issuers show expiry and support cancellation. The Dashboard lists administrative changes with actor, target and cursor pagination. Per-member device limits apply to both login and pairing. Administrators can apply saved appearance templates to selected members. The Dashboard also supports one-time copying of saved account themes. Administrators can search, filter, sort and page through accounts. The Dashboard reports process, storage, session and library statistics on demand. Connected browser and Android players reserve slots under per-member playback limits. The overview counts active reservations. Members can name their own sessions on the web and Android. Device lists and confirmations show names alongside session numbers for remote playback stops and revocation. Android can issue and cancel codes and display a QR link that opens the browser. Connected Android users can review and sign out other devices together. A change to the session list, a name or playback activity requires a fresh review. Native camera scanning remains open.

Phases 4–6 have initial source classification, offline manifest checks and scoped identifier handling. The 100,000-channel benchmark passed. Full-scale physical-device testing and testing with production providers remain open.

Phase 9 includes built-in and custom Android themes, layout editors, remote controls, guide preferences and Dashboard templates. See the [Goal 13 verification checklist](docs/platforms.md#android-customization-checks).

## Phase 3 · Home and title details

The authenticated Home API delivers up to ten titles each for Continue watching, Recent channels, Favorites and Recently added. Android opens Home after login, pairing and session restoration. TV uses a sidebar and phones use bottom navigation. Title cards open details with favorites, runtime when known, resume and restart. Standalone Android reuses Home and Library with local M3U file import, search, favorites, playback history and resume. Accounts and local data remain separate.

## Phase 4 · IPTV sources

Android supports named file and HTTPS playlist imports, manual refresh, replacement, rename, enable, disable and removal in both modes. Server migration 13 preserves existing imports. Both modes support per-playlist browsing and Xtream Codes connection testing, category and season imports and encrypted manual refresh. Android supports XMLTV and gzip import, exact channel matching and current and next programmes in both modes. The first Stalker/MAG adapter covers authorized live categories, device-bound playback and manual refresh. Real portal compatibility and additional authentication methods remain unverified. The multi-day Android guide now pages channels and time windows in both modes, restores selection after live playback and filters favorites. A PostgreSQL benchmark covers over two million listings. Programme search and channel group filters now work in standalone and connected mode. Selecting a result jumps directly to the channel and time. Manual XMLTV assignments and per-channel time offsets survive refresh of the same stream and remain scoped to a playlist. Android now schedules device-local programme reminders in both modes. Opening an alert rechecks the listing. Android now offers independent, opt-in background refresh for HTTPS playlists and XMLTV guides. Playlist order persists per account or standalone library. Saving a stale order reloads the current list for review. Both modes now support personal channel groups, membership editing and filtering in the guide and programme search. Custom channel names and numbers now appear across the guide, search, Home and playback in both modes. Reset restores the latest provider name. Android now hides and restores individual channels and provider groups across the guide, search, Library and Home. Both modes now support manual live channel ordering across playlists, with filtered paging, search jumps and focus restoration after a move. Channel logos now support files, direct HTTPS links, provider artwork and reset in both modes. Android live playback now switches channels in filtered guide order and returns to the previous successful channel. It releases the old slot before opening a stream and restores guide focus on exit. The Android mini guide now shows current and upcoming programmes. Playback continues until the viewer selects another channel. Android now tunes by personal channel number with a remote or on-screen keypad. Lookups respect active guide filters. Android now shows successful live starts in Recent channels in both modes. Viewers can search and clear live history separately from resume points. The Android Info overlay shows current and upcoming programmes and broadcast progress without interrupting playback. The visible guide now follows published playlist and XMLTV changes in both modes. It preserves selections across moves and explains when a channel disappears.

Android guide details now load programme artwork on demand in both modes, with encrypted links and a text fallback. Xtream catch-up now marks eligible past listings and checks availability again before replay. Both modes support the same Android controls. Android now imports Xtream radio categories, plays audio and refreshes saved station selections.

The [Xtream catalog benchmark](docs/performance.md#android-xtream-catalogs) covers large provider responses, three active playlists, paging, cancellation and refresh in both modes. The Shield verifies continuous playback through a smaller refresh. Track full-size hardware runs, production providers and additional portal compatibility separately.

## Android integration

Phone and TV screens now use the Kotlin adapter. JVM checks cover focus, encrypted session restoration, revocation, conflict handling and paging. Android now streams authorized M3U files through the same endpoint as the browser. JVM tests cover reservation release, pause, replay and seeks after completion. On NVIDIA SHIELD Android TV, Media3 rendered H.264 HLS and MP4 video. The device restored its Keystore-backed session and renewed access after a process restart. The focused lifecycle suite verifies movie resume under a single-slot limit and remote revocation during live playback and while stopped. An HTTPS test covers cancellation during playback startup. Verify physical remote behavior, real provider playback and file import separately.

Android video playback now offers audio and subtitle selection for the current video in both modes. The Shield verifies an AAC track change, embedded timed text, subtitles off, missing tracks, focus restoration and resume. Subtitle timing and broader codec coverage remain open.

Android now saves preferred audio and subtitle languages, Forced only and Off on each device. Standalone and connected accounts have separate defaults. The focused Shield suite covers restart, reset, forced captions, missing languages and manual overrides.

Android subtitle size and contrast presets now include a preview and reset in both modes. Automatic follows Android captions when available. The focused Shield suite checks rendered text after restart and resume.

Android movies and episodes now support one user-selected UTF-8 SRT or WebVTT file per viewing. The focused Shield suite checks cancellation, malformed input, styled captions, track switching and resume in both modes with synthetic document results. The system picker still needs physical device verification.

Android movies and episodes now offer 0.25× to 2× playback. The focused Shield suite measures the media clock in both modes, checks pause and resume, and verifies that a new title starts at normal speed.

Android playback defaults now include independent rewind and fast-forward intervals for movies and episodes. The focused seek suite covers process restart, D-pad controls, position bounds, paused seeking and resume in both modes.

[Goal 1](docs/goals.md#goal-1--advanced-playback-controls) now includes double-tap seeking for movies and episodes, independent audio and subtitle timing, aspect ratio, crop, zoom, chapter jumps and playback diagnostics. Android plays clear MPEG-DASH, saves per-channel stream choices and restores selected groups in the guide, mini guide, Multiview and backup picker. Player info cards pair codec and color format. Statistics separate delivery, container, compression and source HDR profiles across movies, episodes and channels. They follow live fallback and estimate bitrate on continuous MPEG-TS connections. The focused Shield suites exercise both modes with synthetic media. Physical phone and tablet input, final display geometry, audible sync and broader format coverage remain open. Other Phase 7 goals remain separate.

[Goal 2](docs/goals.md#goal-2--tv-series-and-continuous-playback) spans Phases 3, 6 and 7. Server migration 26 supports ordered episode playback and revision-checked watched status.

Android now navigates imported episodes, resumes across seasons and offers cancellable autoplay in both libraries. Movies and episodes support watched status, restart and intro and credit skips from named chapters. The focused Shield suite and two-session HTTPS checks passed. Physical touch devices, real provider identifiers and broader chapter formats need verification. Rich series pages remain in Goal 11.

[Goal 3](docs/goals.md#goal-3--advanced-live-tv) spans Phases 4 and 7. Both Android libraries support quick tuning, two-channel multiview, background audio, live buffer settings, reconnect and backup selection across playlists and groups. Live TV opens directly in the player and shows its usual loading text until playback starts. The live card shows playlist and group names and receives initial D-pad focus on TV. A failed Recent channels write leaves live playback running. Server migration 27 applies declared provider limits alongside account limits. Both Shield modes passed recovery, exhausted capacity and release checks. Picture-in-picture is available on supported phones and tablets. Its lifecycle passed simulation and still needs a physical device check.

[Goal 4](docs/goals.md#goal-4--hardware-and-playback-optimization) spans Phases 7 and 10. Android now supports automatic display matching, decoder preferences and fallback, audio passthrough control and HDR capability reporting. The [Shield results](docs/platforms.md#android-playback-output) cover HEVC, VP9, unsupported AV1, output modes and advanced audio. [Startup measurements](docs/performance.md#android-playback-startup) improved in both libraries. HDR and Dolby Vision rendering, AV1 decoding, receiver output, phones, tablets and other TV hardware remain open.

[Goal 5](docs/goals.md#goal-5--recording-and-timeshift) spans Phases 4 and 7. Both Android libraries now support rolling timeshift, instant capture, manual schedules, guide bookings, conflict checks, storage limits and saved playback for [eligible HLS streams](docs/providers.md#android-recording-formats). Server migration 42 makes recording a viewer choice on supported streams. Verify existing installations with untagged playlists and Direct bookings. The focused Shield suite passed both modes through process restart. Long broadcasts on hardware, physical storage exhaustion, Android job timing under sleep and reboot, phones, tablets and real providers remain unverified.

[Goal 6](docs/goals.md#goal-6--media-server-integrations) covers the media servers in Phase 5. Android now connects to Jellyfin, Plex and Emby in either mode, browses user libraries, plays original or transcoded video and synchronizes progress with the provider. Connected playback needs the updated reservation endpoint. [Real-server and fixture checks](docs/platforms.md#android-media-server-checks) cover all three adapters. Claimed Plex account access and revocation, on-device LAN discovery and physical touch devices remain open. Addons, debrid and network shares have separate goals.

[Goal 7](docs/goals.md#goal-7--stremio-compatible-addons) covers Stremio-compatible addons in Phase 5. Android now installs, updates, orders and disables HTTPS addons in both libraries. Catalog filtering, metadata, stream and subtitle resources passed [SDK and failure-isolation checks](docs/platforms.md#android-addon-checks). Both Shield modes played through a failed provider. Migration 37 retires host rules. Verify HTTPS origins, playback limits and profile assignments. See [protocol limits](docs/providers.md#android-addon-compatibility) before testing production addons.

[Goal 8](docs/goals.md#goal-8--debrid-integrations) covers the four debrid providers in Phase 5. Android now links personal accounts, reads plans and expiry, browses cloud files in priority order and resolves authorized playback in both libraries. Connected playback uses existing server capacity controls. The [checks](docs/platforms.md#android-debrid-checks) cover synthetic services and AllDebrid demo metadata. Live account playback remains open for all four providers.

[Goal 9](docs/goals.md#goal-9--local-and-network-media) covers the remaining Phase 5 folder sources. Android now scans device and USB document trees, signed SMB shares and HTTPS WebDAV collections. Both libraries keep an encrypted local index and resume points across rescans. Connected playback needs the updated server. [Test coverage](docs/platforms.md#android-media-folder-checks) includes simulated drive failures, real file servers and the Shield. Physical USB removal, system picker navigation and touch hardware remain open.

[Goal 10](docs/goals.md#goal-10--metadata-and-unified-library) covers matching, metadata and version selection in Phase 6. Both Android libraries now group movie and episode versions, preserve manual matches and offer automatic or manual playback. The [Shield and fixture checks](docs/platforms.md#android-unified-library-checks) passed. Live verification needs TMDB, TheTVDB, Fanart.tv and licensed IMDb access. Goal 11 covers discovery and richer details. Goal 12 covers synchronization.

[Goal 11](docs/goals.md#goal-11--discovery-and-interface) covers discovery in Phases 3 and 6. Android now provides movie, show, season and episode pages, on-demand credits and trailers, TMDB charts, filtered search, personal recommendations, watchlists and collections in both libraries. The [Shield and fixture checks](docs/platforms.md#android-discovery-checks) passed. Live TMDB data, external trailer playback and physical touch devices remain open. Goal 12 covers synchronization and backups.

## Goal 12 · Synchronization

[Goal 12](docs/goals.md#goal-12--synchronization-and-backups) covers account changes, playback locks, layout order, provider transfer, activity, refresh coordination and durable Android retries. Both Offline mode and Dashboard support selective encrypted backups, scheduling and recovery. [Isolated Android checks](docs/platforms.md#android-synchronization-checks) and disposable database tests cover the principal flows. Folder retention on physical devices, live credentials and production migrations remain open. Goal 13 covers full customization editors.

## Goal 13.5 · Family integration

Android supports retrying rejected forms in place and HTTP connections with a warning. Follow the [Compose procedure](docs/deployment.md#testing-with-real-data-via-compose) on localhost:8787 with optional LAN access. Verify SHIELD reachability and playback only after the operator confirms the firewall and test data are ready. Check Xtream account access, catalog import and XMLTV separately.

Chrome verified login creation without access, a later grant and combining multiple existing profiles with a new one. Isolated tests verified concurrent refresh, independent deletion, per-profile activity and encrypted transfer to a fresh server. SHIELD checks cover Offline profile cleanup, cold-start PIN enforcement, watch-only grants, revocation, Direct recording and authorization expiry. See the [remaining checks](#family-verification-after-beta-1).

## Goal 13 · Customization

[Goal 13](docs/goals.md#goal-13--customization) extends layout order into Home and navigation editors with account and independent device layouts. Android customization, guide controls, remote recovery and Dashboard templates have focused verification. Physical touch devices, production upgrades, live provider combinations and extended performance checks remain open for [Goal 14](docs/goals.md#goal-14--production-readiness).
