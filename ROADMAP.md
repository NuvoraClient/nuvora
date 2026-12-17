# Nuvora roadmap

[PROJECT_SPEC.md](PROJECT_SPEC.md) governs scope. Each row describes an acceptance gate. Track partial work in [PROGRESS.md](PROGRESS.md) and apply section 29 to every feature.

| Phase                     | Acceptance gate                                                                                                                                                              |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 1 · Foundation (active)   | Build and test the shared core, database migrations, API contract, design tokens, client shells and real playback on supported targets. Reproduce checks in CI.              |
| 2 · Server and accounts   | Deploy persistent services, bootstrap exactly one administrator, manage users, pair and revoke devices, enforce overrides through the API and Dashboard. Test recovery.      |
| 3 · Application interface | Navigate home, discovery, library, details, search and settings with keyboard, touch and TV remote. Restore focus after back navigation.                                     |
| 4 · IPTV                  | Stream M3U, Xtream, Stalker and XMLTV imports. Refresh without losing favorites. Benchmark section 12 datasets and navigate the virtualized guide while importing.           |
| 5 · Providers and addons  | Validate documented addon contracts, media servers, debrid, local and network sources against authorized fixtures. Isolate provider failures.                                |
| 6 · Unified library       | Merge metadata without losing source choices. Verify search, recommendations, collections, favorites and watchlists.                                                         |
| 7 · Playback              | Measure startup and recovery on hardware. Record codecs, subtitles, audio, HDR, multiview, catch-up and recording capabilities per platform.                                 |
| 8 · Synchronization       | Reconcile offline edits and intentional resets across two devices. Enforce settings and export restrictions. Rehearse versioned backup rollback.                             |
| 9 · Customization         | Persist and reset themes, home layouts, navigation, remote mappings and device preferences under policy.                                                                     |
| 10 · Release              | Pass security, accessibility, localization and section 24 performance checks. Test installers, upgrades and restores. Publish compatibility, licensing and release evidence. |

## Android first

Develop the full Android client across the phases above. Continue Nuvora Server, shared services and the administrative Dashboard alongside Android. Preserve existing player clients and defer further browser player, desktop and Apple development. The cross-platform acceptance gates remain in the permanent specification.

Prioritize connected Home and navigation, title details, standalone library and import, TV guide and providers, then playback, synchronization and customization. Test on phones, tablets and TV, including the Shield when authorized. Keep account controls and recovery moving alongside the interface work.

## Early integration gate

Before broadening provider coverage, test section 31 end to end. Start a server, create the owner and a user, connect, import authorized M3U, browse live and on-demand media, play a stream, save and resume on a second client, and verify an enforced setting. This crosses phase boundaries without closing those phases.

The section 31 workflow passed in Chrome using synthetic media. Linux container restart and Android compilation passed. Apple work is deferred by user request. Continue Android and server milestones independently. No phase has met every acceptance criterion.

Phase 2 now supports one-time code pairing, revocation, per-user appearance overrides and audited administrator resets of regular user passwords. A server operator can recover the owner password and transfer ownership locally. Browser and Android sessions use rotating refresh tokens. Themes support group defaults and device choices under an enforced administrator lock. Administrators can list and revoke individual member sessions. Manual and QR pairing show the account and server for confirmation before redemption. Both Android and browser issuers show expiry and support cancellation. The Dashboard lists administrative changes with actor, target and cursor pagination. Per-member device limits apply to both login and pairing. Administrators can apply saved appearance templates to selected members. The Dashboard also supports one-time copying of saved account themes. Administrators can search, filter, sort and page through accounts. The Dashboard reports process, storage, session and library statistics on demand. Connected browser and Android players reserve slots under per-member playback limits. The overview counts active reservations. Members can name their own sessions on the web and Android. Device lists and confirmations show names alongside session numbers for remote playback stops and revocation. Android can issue and cancel codes and display a QR link that opens the browser. Native camera scanning remains open.

Phases 4–6 have initial source classification, offline manifest checks and scoped identifier handling. The 100,000-channel benchmark passed. The full performance datasets, remote addons and testing with production providers remain open.

Phase 9 includes dark, light and OLED themes. Custom accents, layout editing, remote controls and additional device preferences remain open.

## Phase 3 · Home and title details

The authenticated Home API delivers up to ten titles each for Continue watching, Favorites and Recently added. Android opens Home after login, pairing and session restoration. TV uses a sidebar and phones use bottom navigation. Title cards open details with favorites, runtime when known, resume and restart. Standalone Android reuses Home and Library with local M3U file import, search, favorites, playback history and resume. Accounts and local data remain separate.

## Phase 4 · IPTV sources

Android supports named file and HTTPS playlist imports, manual refresh, replacement, rename, enable, disable and removal in both modes. Server migration 13 preserves existing imports. Both modes support per-playlist browsing and Xtream Codes connection testing, category and season imports and encrypted manual refresh. Android supports XMLTV and gzip import, exact channel matching and current and next programmes in both modes. The first Stalker/MAG adapter covers authorized live categories, device-bound playback and manual refresh. Real portal compatibility and additional authentication methods remain unverified. The multi-day Android guide now pages channels and time windows in both modes, restores selection after live playback and filters favorites. A PostgreSQL benchmark covers over two million listings. Programme search and channel group filters now work in standalone and connected mode. Selecting a result jumps directly to the channel and time. Manual XMLTV assignments and per-channel time offsets survive refresh of the same stream and remain scoped to a playlist. Android now schedules device-local programme reminders in both modes. Opening an alert rechecks the listing. Android now offers independent, opt-in background refresh for HTTPS playlists and XMLTV guides. Playlist order persists per account or standalone library. Saving a stale order reloads the current list for review. Both modes now support personal channel groups, membership editing and filtering in the guide and programme search. Custom channel names and numbers now appear across the guide, search, Home and playback in both modes. Reset restores the latest provider name. Android now hides and restores individual channels and provider groups across the guide, search, Library and Home. Both modes now support manual live channel ordering across playlists, with filtered paging, search jumps and focus restoration after a move. Next, add custom channel logos in both modes. Preserve provider artwork, support reset and limit image dimensions and storage. Artwork, catch-up indicators and navigation during concurrent refresh still need work. Radio and catch-up for Xtream and large catalog benchmarks remain open. Keep server and standalone Android behavior aligned.

## Android integration

Phone and TV screens now use the Kotlin adapter. JVM checks cover focus, encrypted session restoration, revocation, conflict handling and paging. Android now streams authorized M3U files through the same endpoint as the browser. JVM tests cover reservation release, pause, replay and seeks after completion. On NVIDIA SHIELD Android TV, Media3 rendered H.264 HLS and MP4 video. The device restored its Keystore-backed session and renewed access after a process restart. Verify physical remote behavior, real provider playback, file import and background transitions separately.
