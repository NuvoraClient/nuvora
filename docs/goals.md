# Android session goals

Use these 14 goals to choose a piece of Nuvora work in a new session. The numbers stay stable. The [roadmap](../ROADMAP.md) tracks ten separate phases, and [Resume here](../PROGRESS.md#resume-here) identifies the next unfinished task. For example, Goal 1 covers part of Phase 7.

## Start or resume

Copy a command below into a session opened in this repository. For example, to work through the playback controls, use

```text
/goal Complete Goal 1 from docs/goals.md. Follow the shared instructions and resume from PROGRESS.md.
```

For a smaller change, name just one item.

```text
/goal Work only on double-tap seeking from Goal 1 in docs/goals.md. Follow the shared instructions.
```

For a read-only review, ask “What remains in Goal 1 from docs/goals.md? Do not make changes.”

| Goal | Roadmap phase | Copy to start or resume |
| --- | --- | --- |
| [1. Advanced playback controls](#goal-1--advanced-playback-controls) | 7 | `/goal Complete Goal 1 from docs/goals.md` |
| [2. TV series and continuous playback](#goal-2--tv-series-and-continuous-playback) | 3, 6, 7 | `/goal Complete Goal 2 from docs/goals.md` |
| [3. Advanced live TV](#goal-3--advanced-live-tv) | 4, 7 | `/goal Complete Goal 3 from docs/goals.md` |
| [4. Hardware and playback optimization](#goal-4--hardware-and-playback-optimization) | 7, 10 | `/goal Complete Goal 4 from docs/goals.md` |
| [5. Recording and timeshift](#goal-5--recording-and-timeshift) | 4, 7 | `/goal Complete Goal 5 from docs/goals.md` |
| [6. Media server integrations](#goal-6--media-server-integrations) | 5 | `/goal Complete Goal 6 from docs/goals.md` |
| [7. Stremio-compatible addons](#goal-7--stremio-compatible-addons) | 5 | `/goal Complete Goal 7 from docs/goals.md` |
| [8. Debrid integrations](#goal-8--debrid-integrations) | 5 | `/goal Complete Goal 8 from docs/goals.md` |
| [9. Local and network media](#goal-9--local-and-network-media) | 5 | `/goal Complete Goal 9 from docs/goals.md` |
| [10. Metadata and unified library](#goal-10--metadata-and-unified-library) | 6 | `/goal Complete Goal 10 from docs/goals.md` |
| [11. Discovery and interface](#goal-11--discovery-and-interface) | 3, 6 | `/goal Complete Goal 11 from docs/goals.md` |
| [12. Synchronization and backups](#goal-12--synchronization-and-backups) | 2, 8 | `/goal Complete Goal 12 from docs/goals.md` |
| [13. Customization](#goal-13--customization) | 2, 9 | `/goal Complete Goal 13 from docs/goals.md` |
| [14. Production readiness](#goal-14--production-readiness) | 10 | `/goal Complete Goal 14 from docs/goals.md` |

## Shared instructions

1. Follow [AGENTS.md](../AGENTS.md). Compare the selected scope with the current implementation and progress log. Continue from the first unfinished item in that goal. Respect any narrower request.
2. Work through the selected items without pausing for routine decisions. Use the existing design system across phones, tablets and TV. Preserve touch accessibility, D-pad focus, playback progress, standalone data isolation and server-enforced permissions. Include related server and Dashboard changes where needed.
3. Use synthetic or authorized media. Run the repository checks, relevant builds, Android tests and lint. For TV changes, use the [focused hardware checks](platforms.md#android-tv-hardware-test) and isolated test APK on an authorized, idle Shield. Record which devices, accounts and formats were actually tested.
4. Fix regressions. If a dependency, credential or device blocks one item, document it and continue independent work in the goal. Apply [specification section 29](../PROJECT_SPEC.md#29-definition-of-done) before claiming completion. A goal can span several sessions.
5. Commit verified changes in focused commits. Update the roadmap, changelog, affected guides and progress log. In the handoff, name the goal, verified items, remaining work, blockers and next concrete step. Summarize the results for the user.

To include an update of the regular Shield installation, append the following sentence to your command when you want it.

```text
After verification, update my regular Nuvora APK in place on the idle Shield, preserve its data and verify the installed build. Stop the installation if the signing certificates differ.
```

## Goal 1 · Advanced playback controls

- Add double-tap seeking for movies and episodes using the saved rewind and fast-forward intervals. Preserve single taps, accessibility, on-screen controls and TV navigation.
- Provide separate audio and subtitle delay adjustments, aspect ratio selection, zoom, crop and chapter navigation when chapters exist.
- Show playback statistics, video and audio codec information, network speed and buffer diagnostics. Persist applicable preferences per library or account and support reset.

**Verify** paused seeking, bounds, unavailable commands, missing chapters, timing changes, focus and preference restoration after restart in both modes.

See the [Android controls](../README.md#adjust-picture-and-timing-on-android), [verification record](../PROGRESS.md#goal-1--advanced-playback-controls) and [device checklist](platforms.md#android-tv-hardware-test).

## Goal 2 · TV series and continuous playback

- Add episode navigation, automatic next episode with a cancellable countdown, configurable autoplay, and intro and credit skipping when timing data exists.
- Support marking titles watched or unwatched. Improve resume and restart across episodes.

**Verify** the last episode, missing markers, cancelled autoplay, intentional restarts and progress after switching devices.

See [episode playback](../README.md#watch-episodes-on-android), [supported identifiers and markers](providers.md#episode-order) and the [verification record](../PROGRESS.md#goal-2--tv-series-and-continuous-playback).

## Goal 3 · Advanced live TV

- Add picture-in-picture, multiview, a quick channel list and background audio where supported.
- Add configurable buffering, automatic reconnection and alternative stream fallback. Respect provider and account connection limits across all active streams.

**Verify** network loss, stream failure, exhausted slots and release of every stream when leaving multiview.

See [advanced live TV](../README.md#advanced-live-tv-on-android), [connection limits](providers.md#provider-connections) and the [verification record](../PROGRESS.md#goal-3--advanced-live-tv).

## Goal 4 · Hardware and playback optimization

- Add automatic frame rate, display refresh rate and resolution matching, hardware decoder preferences, decoder fallback and audio passthrough where supported.
- Detect HDR and Dolby Vision capabilities. Exercise HEVC, AV1, VP9 and advanced audio formats. Measure and improve playback startup.

**Verify** actual output on each tested device and display, fallback on unsupported hardware, and startup timings before and after changes. Record untested combinations separately.

See [Android output controls](../README.md#match-the-display-and-choose-decoders-on-android), [startup results](performance.md#android-playback-startup) and the [device matrix](platforms.md#android-playback-output).

## Goal 5 · Recording and timeshift

- Support pausing and rewinding live TV, configurable timeshift storage, instant recording, scheduled recording and recording from the programme guide where authorized and supported.
- Manage recordings, storage limits and scheduling conflicts.

**Verify** conflicting schedules, low storage, interrupted streams, restarts, playback of completed recordings and provider limits.

See [Android recording controls](../README.md#record-and-rewind-live-tv-on-android), [source requirements](providers.md#android-recording-formats) and the [verification record](../PROGRESS.md#goal-5--recording-and-timeshift).

## Goal 6 · Media server integrations

- Integrate Jellyfin, Plex and Emby with discovery where available, authentication, library browsing, direct playback and server transcoding.
- Synchronize progress with each server and honor per-user library access.

**Verify** browsing, playback, progress and revoked access separately for each integration. Identify which checks used fixtures and which used a real server.

See [Android setup](../README.md#watch-a-media-server-on-android), [provider limits](providers.md#android-media-servers) and the [verification record](../PROGRESS.md#goal-6--media-server-integrations).

## Goal 7 · Stremio-compatible addons

- Extend [offline manifest inspection](providers.md) with addon installation, validation, management, ordering and priority.
- Integrate catalogs, metadata, stream resolution and subtitle resources. Isolate failures by addon.

**Verify** malformed manifests, unreachable resources, unsafe redirects, timeouts and continued use of other addons after a failure.

See [Android setup](../README.md#use-nuvora-addons-on-android), [protocol coverage](providers.md#android-addon-compatibility) and the [verification record](../PROGRESS.md#goal-7--stremio-compatible-addons).

## Goal 8 · Debrid integrations

- Integrate Real-Debrid, AllDebrid, Premiumize and TorBox through supported APIs.
- Implement account linking, account and subscription details, cloud libraries, authorized stream resolution and provider priority as supported by each service.

**Verify** expired credentials, rate limits, unavailable sources and account isolation. Record any services that still need live credentials.

See [Android setup](../README.md#watch-debrid-cloud-files-on-android), [provider coverage](providers.md#android-debrid-services) and [verification results](platforms.md#android-debrid-checks).

## Goal 9 · Local and network media

- Browse local and USB storage, SMB shares and WebDAV. Manage folders, permissions and authentication.
- Scan media, play files and track progress across rescans.

**Verify** revoked access, removed drives, disconnected shares, cancelled scans and recovery without duplicate records.

See [Android setup](../README.md#watch-media-folders-on-android), [storage and network requirements](providers.md#android-media-folders) and [verification results](platforms.md#android-media-folder-checks).

## Goal 10 · Metadata and unified library

- Integrate TMDB, TVDB, Fanart.tv and authorized IMDb metadata. Cache metadata and artwork.
- Match and deduplicate movies and episodes while retaining each provider's playable versions. Support manual corrections and automatic or manual source selection.

**Verify** remakes, ambiguous titles, multiple versions, source removal and preservation of corrections and progress after refresh.

See [version selection](../README.md#choose-a-version-on-android), [provider setup and matching](providers.md#android-video-metadata) and [verification results](platforms.md#android-unified-library-checks).

## Goal 11 · Discovery and interface

- Build richer movie, show, season and episode pages with artwork, cast, crew and trailers.
- Add Discover, trending and popular titles, recommendations, advanced search and filters, collections and watchlists.

**Verify** empty and partial metadata, unavailable sources, navigation back to the same selection, large text and touch and TV layouts.

See [Discover on Android](../README.md#discover-on-android), [provider coverage](providers.md#android-discovery) and [verification results](platforms.md#android-discovery-checks).

## Goal 12 · Synchronization and backups

- Extend real-time synchronization to settings, providers and layouts. Support offline changes, queued retries, conflict resolution and reconnection.
- Add permission-aware import and export, automated versioned backups and restore.

**Verify** two devices editing offline, intentional resets, stale progress, administrator locks, restricted exports and restore or rollback using disposable data.

See [Android synchronization](../README.md#synchronization-on-android), [backup recovery](backups.md) and [fixture and device checks](platforms.md#android-synchronization-checks).

## Goal 13 · Customization

- Expand themes and custom accents. Add Home and navigation editors, custom rows and layouts, remote button mapping and IPTV appearance controls.
- Extend device-specific preferences and administrative settings templates.

**Verify** persistence, reset, account switching, policy changes and recovery from a remote mapping that makes navigation difficult. See the [editor guide](../README.md#customize-android) and [customization checks](platforms.md#android-customization-checks).

## Goal 14 · Production readiness

- Review security, accessibility and localization. Measure [performance](performance.md), memory use and stability across extended sessions and supported hardware.
- Prepare release packaging, upgrade tests, compatibility records, deployment guidance and release documentation.

**Verify** clean installation, upgrades with retained data, recovery and the applicable release checks in the specification. List outstanding release blockers and platforms still awaiting hardware validation.

See the [Goal 14 release guide](release.md), [beta installation guide](beta-4.md) and [current status](../PROGRESS.md#resume-here). Exercise relevant changes on SHIELD during development. Release verifies native amd64 and arm64 images.
