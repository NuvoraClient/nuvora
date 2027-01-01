# Production performance review

2026-12-26 · Control revision `8c6be17` · Synthetic workloads only

## Summary

The strongest measured changes were less work on every Home direction key, fewer speculative banner transfers during scrolling, faster SQLite browsing without listings, earlier cloud results and fewer bytes on the first web visit. The SHIELD finished three 300-move traversals without a focus recovery. It also used **more** memory in those samples. Frame times varied in both directions. The results do not establish a general startup, playback, RAM or frame-rate improvement.

The review covered the Android activity, ViewModel, Views, catalogs, profile restoration, playlists, search, guide, settings, recording, metadata, sources, player, live switching, subtitles, sync, background jobs and backups. It also covered the server's HTTP and relay paths, provider libraries, storage, migrations, Dashboard, account UI, desktop entry point, browser playback fixture, Apple scaffolding and packaging. Android uses Views, RecyclerView, ListView and GridView. Compose recomposition, stability annotations and lazy composables do not apply.

Standalone imports feed SQLite and the local playback index. Connect checks the selected viewer and reads the server library. Direct connections also have a device index. Home merges paged feeds, then looks up streams when a viewer selects a title. Media3 owns decoding. The server enforces device and profile grants for metadata, streams and renewals. The changes preserve these boundaries. No new schema, permission, persistent cache lifetime or codec policy was introduced.

## Frozen checklist

Of 21 review items, 12 were implemented in full, five have narrower fixes with remaining work deferred, three did not justify changes and one release experiment was blocked. The implementation and verification passes are complete. No item awaits an unrecorded decision.

Priorities reflect the impact of the observed behavior or the risk investigated. P1 is high, P2 medium and P3 low. No P0 crash, ANR, exhaustion or major leak was established. A check with no justified change is distinguished from a confirmed bottleneck. Benefits in this section are code-level expectations unless backed by measurements below. Paths for Android refer to `apps/android/app/src/main/java/dev/nuvora/player` and corresponding test sources.

| ID | Priority | Disposition | Cause, evidence and change | Regression risk and verification |
| --- | --- | --- | --- | --- |
| A01 | P1 | Implemented | `LibraryModel.kt` verified the restored account and immediately queried it again. Pass the first member only into that load. An ordinary unlocked restore saves one request. | Keep locked-profile reads and server authorization. Exercise cold restart, protected profiles, revocation and offline fallback. |
| A02 | P1 | Implemented in part | A delayed-image run lost focus near the page boundary. `ShelfRail.kt` uses stable append-only IDs, reveals the current card and lays out one neighbour on each side during focus. `CinemaPane.kt` reuses grid lists on Back. | The extra neighbours cost views. Measure PSS, repeated navigation and reverse focus. Eviction of loaded metadata is deferred because arbitrary offsets and provider actions must survive Back. |
| A03 | P1 | Implemented | `RemoteControl.kt` read and combined JSON preferences for reserved Home directions. Check eligibility before loading mappings. | Preserve Back reset, mapped playback keys and key release. Check remote tests and isolated handler timing. |
| A04 | P1 | Implemented | `CinemaPane.kt` left obsolete logo work running. `CinemaNetwork.kt` could wait for a blocking read after cancellation. Cancel calls through the existing OkHttp dependency, clear scrapped grid artwork and wait for rail idle on uncached hero work. | Retain TLS, host checks, exact redirect policy, byte limits, existing cache keys and expiry. Check slow artwork, credential isolation and rapid reversals. |
| A05 | P1 | Implemented | `AddonCatalogs.kt` mapped videos, sorted episodes and merged metadata in the calling UI context. Move those transformations to two Default workers. Publish browser entries on the caller. | Preserve source priority, publisher IDs and overlap handling. Check `CinemaTest.kt`, catalog, addon and unified flows. |
| A06 | P1 | Implemented | `ShelfFeeds.kt` reread the encrypted registry for each addon. Read once per enumeration. Reuse the three-lookup shelf limit for Next Up. `Cinema.kt` bounds source checks to three ordinary and one preferred per watch operation. `CinemaPane.kt` reuses the catalog list per search batch. | Slow providers may queue. Preserve per-source timeout, partial results and resume priority. Check simultaneous sources and picker dismissal. |
| A07 | P1 | Implemented in part | `LocalLibrary.kt` issued up to 50 empty schedule reads per page. Probe once for listings on multi-item queries. `AddonLive.kt` formerly loaded a complete timeline, then decrypted each address to schedule a second timeline. Select only opaque provider keys using the same scope, filters and cursor. | Verify anchors, favorites, point lookups and empty pages in `GuideTest.kt` and `LocalLibraryTest.kt`. Populated schedules still use indexed per-channel queries. Full filtered counts remain necessary for exact positions. No evidence warranted a risky cross-version SQL or count-cache change. |
| A08 | P1 | Implemented in part | `LocalArchive.kt`, `OfflineBackups.kt` and `PortableArchive.kt` built a JSON object per database row before enforcing the 32 MiB file limit. Stream one row at a time into a bounded UTF-8 payload and check cancellation. `AddonLive.kt` streams escaped XML via `PlaylistStream` in roughly 32K-character chunks. | Keep authenticated framing, redaction, deduplication and rollback. `ArchiveTest.kt` checks exact limits, cancellation and rekeyed restore. Ciphertext, non-table sections and the deduplicated schedule still occupy memory. No plaintext staging file. |
| A09 | P1 | No player rewrite justified | Reviewed Media3 creation, track selection, buffering, retries, release, switching and audio routes. First-frame samples were close and fallback recovered. | Retain decoder selection, HDR, passthrough and stream quality. Verify output, background release, recording and long sessions. |
| A10 | P2 | Implemented | `CinemaNetwork.kt` parsed fresh catalog JSON for validation, then parsed it again. Return the validated object and cache only accepted payloads. | Keep strict UTF-8 and IO fallback. Exercise cold and cached catalogs, invalid responses and profile isolation. |
| A11 | P2 | Implemented | `AddonCaptions.kt` scanned up to 5,000 timed entries and built a list every 100 ms. `ExternalSubtitle.kt` indexes starts and prefix end times, reuses cues between boundaries and binary-searches after seeks. | The index costs space per cue. Verify overlapping captions, original ordering, pause, offset changes and backward seeks in `ExternalSubtitleTest.kt` and playback. |
| A12 | P2 | Implemented | `SourcePicker.kt` discarded child views every time a recycled row changed. Bind the existing text hierarchy, clear absent fields and match late results to the current source. | Check both layouts, reused child identity, metadata lookup count and selection on late insertions in `CinemaTest.kt`. |
| A13 | P2 | Implemented in part | `GuideGrid.kt` repeatedly resolved fonts and pixel sizes inside every label draw. Resolve per grid. Keep the existing clipping, drawing and visibility triggers. | Verify scaling and guide navigation. Removing either scroll observer could miss nested scroll or touch updates. No isolated benefit was established. |
| A14 | P2 | Implemented in part | The work above ties image calls, scroll listeners and backup row iteration to cancellation. Reviewed ViewModel, sync, jobs, screen scopes, playback ticks and background release. | No polling interval or refresh policy change. Check rapid screen replacement and mixed playback. Long-term retention still needs device profiling. |
| S01 | P1 | No migration justified | Existing PostgreSQL plans used `media_sources`, `source_groups`, `live_playlist_page` and programme indexes. Both runs measured 2 ms for version lookup, 3 ms for groups and 9 ms for the ordered guide with totals. | Additional indexes would increase already substantial storage and import work. Recheck against larger representative libraries. |
| S02 | P2 | Implemented | `packages/providers/cloud.ts` retained up to 100,000 normalized files. Yield to `server/connections.ts` as pages arrive, cap the unique folder queue and check cancellation. `server/provider-art.ts` aborts upstream on disconnect. `server/relay.ts` prevents overlapping sweeps and fails closed on a still-pending authorization check. | Verify first row before second request, cancellation, late failure, no partial publication and revocation. A database stall lasting another check interval can interrupt playback. |
| S03 | P2 | No further change justified | Reviewed startup, migrations, sync receipts, backup streaming, staging and scheduled work. Restore and sync remain expensive. No competing production workload or safe change to integrity guarantees was established. | Preserve atomicity and recovery. Verify upgrade, backup, restore and conflicting writers on disposable databases. |
| W01 | P2 | Implemented | `apps/web/main.tsx` now loads the Dashboard on demand, coalesces overlapping account reads and aborts them on profile change or unmount. `apps/admin-web/family.tsx` and `source-setting.tsx` cancel obsolete reads. | The first administrator visit incurs a chunk request. Test retry, sign-in, ten focus events, rapid navigation and profile switches. Mutations are never automatically replayed. |
| W02 | P2 | Implemented | `infrastructure/assets.mjs`, `package.json`, `.dockerignore`, `infrastructure/Dockerfile` and `server/app.ts` precompress Vite assets and cache hashed JS/CSS immutably. Previously the server sent identity even to Brotli-capable clients. | Verify gzip, Brotli, identity, zero quality, Vary, HTML revalidation, CSP and API no-store. Rebuild and deploy HTML and assets together. |
| B01 | P2 | R8 trial blocked | An isolated release trial with optimization and resource shrinking failed with missing JVM classes, including `javax.el` and `org.ietf.jgss` via MBassador and SMBJ. Keep shipping configuration and packaged dependency profiles. | Avoid blanket warning suppression. App-specific baseline profiles and Macrobenchmark need a representative release-like target and validated journeys. Confirm signed APK, SMB and Media3 reflection before enabling shrinking. |
| B02 | P3 | Implemented | `package.json`, `package-lock.json` and `tsconfig.build.json` keep hls.js for browser-player development and tests. The production web entry does not import it. Exclude the fixture player from server compilation. | Check clean image contents and fixture HLS/WebM decoding. Reviewed shared packages, CLI and desktop storage. Apple runtime measurements require macOS. |

### Change sets

| Commit | Scope |
| --- | --- |
| `ea6ffb7` | Provider enumeration, connection staging, provider artwork, relay and cloud tests |
| `8ab9852` | Account and Dashboard UI, asset delivery, browser tests, build inputs and production dependencies |
| `d1087e2` | Android guide, local storage, backup framing and corresponding tests |
| `ede1817` | Timed caption lookup and overlap tests |
| `28de5be` | Home, catalogs, provider concurrency, restore, remote input and picker reuse |
| `80eaaca` | TV fixtures, suite selection and request assertions |

## Measurements

Linux x86_64, Node 24.22.1, JDK 17, AGP 9.1.1. Baseline and revised sources used the same fixture inputs. Times are medians unless a different statistic is given. Short samples are descriptive. No timing threshold was added to CI.

### NVIDIA SHIELD Android TV, Android 11

All TV packages had random test IDs and used synthetic data. Cold and warm OS measurements used non-debuggable, test-only builds with no shrinking. Each of ten pairs per build used `am start -W -S` then `am start -W -f 0x10008000` against the disposable activity. Android classified all 20 pairs as COLD then WARM. The focus, frame and playback checks use the repository's self-instrumenting debug harness. Their clocks have different start and end points.

| Metric | Baseline | Revised |
| --- | ---: | ---: |
| Cold TotalTime, median [range] ms | 552.5 [497–579] | 556.5 [497–587] |
| Warm TotalTime, median [range] ms | 189.5 [171–226] | 175 [159–322] |
| First focused Welcome from instrumentation, ten runs, ms | 946 | 945.5 |
| Same-process activity recreation to focused Welcome, ten runs, ms | 541.5 | 527.5 |
| Home key handler p50 / p95 / p99, µs | 170 / 347 / 536 | 23 / 45 / 75 |
| Home frame duration p50 / p95 / p99, ms | 6.405 / 9.763 / 13.441 | 6.401 / 10.289 / 12.512 |
| Home artwork requests across three traversals | 979 | 193 |
| Standalone play to first rendered video, six clips, ms | 478 | 486 |
| Connected play to first rendered video, six clips, ms | 440.5 | 445 |
| Unsigned release APK, bytes | 11,036,953 | 11,048,341 |

Cold startup was effectively unchanged. The warm median improved but the revised sample included a 322 ms outlier. Neither playback median improved. The playback clock starts at the play action and polls for playing plus rendered video every 10 ms. First clips took 862/877 ms standalone and 830/795 ms connected. No player tuning was justified. Startup and output samples predate the final rail and paging corrections. Home measurements include the rail correction. The APK size is from the final build.

Each Home traversal moved from index 0 to 150 and back in four 50-item pages. The fixture used distinct URLs with a shared synthetic PNG and 120 ms delayed responses. Rows below are in execution order. Each pass restarts the process and keeps the same disposable library's disk cache. Automatic and Low memory are app settings on the same hardware. Key times isolate the reserved-direction handler, excluding Android input dispatch, focus search and display. Frame metrics are delivered Window samples. The table above takes the median of each run's percentiles.

| Traversal | Requests before → after | End PSS before → after, KiB | Frame p95 before → after, ms |
| --- | ---: | ---: | ---: |
| Automatic, fresh | 366 → 167 | 158,077 → 165,494 | 10.200 → 10.605 |
| Low memory, returning | 263 → 15 | 95,537 → 96,516 | 9.607 → 10.289 |
| Automatic, returning | 350 → 11 | 100,822 → 111,752 | 9.763 → 9.470 |

The control lost focus once at position 51 and the diagnostic harness restored it to complete the traversal. Partial setup attempts were excluded. The initial implementation started 527, 577 and 578 requests. Cancellation freed workers to start the next short-lived request. In the correction pass, uncached hero work follows actual scroll state and a focused neighbour stays attached through relayout. The strict replay failed on any focus loss and completed all 900 moves. Of the 193 requests, 40 closed before the delayed response. No baseline cancellation count was recorded. Do not equate requests to bytes transferred or to unique image decodes.

The fixed-set 480-move test is separate from the delayed-art workload. It begins at item 250 in a list of 500 and performs ten 24-step trips out and back, the last five at a higher speed. An early control after the pages fixture ended at 88,072 KiB. A fresh revised install ended at 139,486 KiB. To remove the test-order difference, we repeated the control and revision on separate fresh installs. Here are all three fresh runs in order.

| Fixed set | Cards created | Frames over 16.67 ms / sampled | PSS cycle 1 / median / cycle 10, KiB |
| --- | ---: | ---: | ---: |
| Revised, first | 13 | 2 / 3,604 | 129,663 / 130,779.5 / 139,486 |
| Control | 11 | 2 / 3,669 | 128,701 / 128,986.5 / 124,348 |
| Revised, repeat | 13 | 2 / 3,611 | 128,519 / 131,846 / 140,683 |

Both revisions stayed at their initial card counts throughout all ten cycles. The additional neighbours cost two cards. The final matched run used about 2.2% more median PSS and 13.1% more at the last sample. Native heap accounted for most of the end difference. The maximum PSS was 140,089 KiB on control and 140,683 KiB on the repeat. Sampling at a different point in an allocation cycle can change the conclusion. The device reported zero graphics memory for this fixture. No GC, RAM or leak-rate improvement is claimed.

### Mixed playback on the SHIELD

The 30-minute test passed 56 cycles in 1,813,334 ms. Each play rendered more than 120 frames in each of three ten-second windows. Back released the player on every cycle. At the playlist picker, in-process PSS every five cycles ranged from 141,430 to 168,015 KiB. These readings were taken at a different stage from the playback samples below.

The revised debug app alternated synthetic HLS and MP4, returning to the guide or library between plays. A separate sampler read only the disposable process ten times, every three minutes from process age 1:21 through 28:24. All ten snapshots reported one activity. PSS ranged from 185,330 to 205,218 KiB and ended at 190,784 KiB. RSS ranged from 294,132 to 319,020 KiB. At the final sample the process had used 194 CPU seconds over 1,704 seconds elapsed (11.4% of one core on average). These are sampled values, with no control run.

At that sample Android's cumulative `gfxinfo` classified 252 of 2,250 app frames as janky (11.2%, p95 36 ms). This includes player and navigation transitions and does not count dropped decoder frames. Transition jank remains a P1 investigation under A09 and A14. The aggregate cannot identify which transition, service or layout was responsible. A paired trace on a dedicated device is needed before changing player or display behavior. A short run and a single activity count cannot rule out a leak.

### Host and browser

| Metric | Baseline | Revised |
| --- | ---: | ---: |
| 100,000 cloud files, time to first row, ms | 222.82 | 13.83 |
| Same synthetic enumeration, total ms | 245.64 | 241.07 |
| Same enumeration, peak Node RSS, KiB | 217,400 | 175,864 |
| 10,000 subtitle lookups in a 5,000-entry SRT, total ms | 61.474 | 0.161 |
| 50-channel SQLite page without listings, median / p95 ms | 13.122 / 15.430 | 1.043 / 1.360 |
| Same library, read 50 channel logos, ms | 28 | 9 |
| Same library, Home and search, ms | 27 | 22 |
| Same library, first and anchored guide pages, ms | 73 | 70 |
| Same library, import / reorder, ms | 3,170 / 214 | 3,196 / 220 |
| Initial web JS before encoding, bytes | 457,792 | 263,007 |
| Initial JS and CSS over Brotli-capable connection, body bytes | 481,120 | 76,815 |
| Initial JS and CSS repeat requests to server | 2 | 0 |
| Chrome setup LCP 1280×800, cold / revisit, ms | 76 / 52 | 68 / 52 |
| Chrome setup LCP 375×800, cold / revisit, ms | 72 / 36 | 52 / 32 |
| Production image, Podman reported bytes | 454,070,982 | 421,109,447 |

Three alternating runs of `node tests/cloud-benchmark.ts` per revision used ten folders of 10,000 files, with no network or disk. The first implementation increased median total time to 270 ms. Removing a nested generator per item brought that cost back down. For SQLite, three alternating Robolectric runs per revision issued 100 successive pages on 100,000 live rows. Empty listings were asserted. Logo, Home and position measurements used the same fixture. These timings do not predict native TV query durations.

The subtitle comparison used a temporary release Robolectric test. The old loop and the cursor used the same parsed file with one one-second cue per second. Advance by 100 ms from zero, require one active cue each time and sum its text hash. All sums matched. Six alternating pairs followed two warm-up pairs. The figures exclude parsing, building the index, UI drawing and player work. The absolute saving per tick was small. The persistent test also covers overlapping intervals and backward jumps.

Chrome 159.0.8154.112 used the production build on loopback with three fresh browser contexts per width and a second visit in each. Initial asset transfer sizes exclude headers and HTML. The revised JS and CSS were 71,707 and 5,108 bytes with Brotli, or 82,782 and 5,775 with gzip. A Dashboard visit adds a 197,296-byte JS module, 50,482 bytes with Brotli. Authenticated administrators can pay an extra round trip. This is a startup tradeoff. Setup LCP samples are too small to predict Internet latency.

### Controls and scaling

These are checks for collateral costs. The host was shared and some tests overlapped device fixtures or builds. Values outside the paired measurements above should not be attributed to a specific change.

| Control | Baseline | Revised |
| --- | ---: | ---: |
| 2.6M M3U entries, three runs, median ms / peak RSS KiB | 5,214 / 257,224 | 5,247 / 256,564 |
| 100k PGlite import, three runs, ms / peak RSS KiB | 5,164 / 1,168,792 | 5,384 / 1,168,580 |
| PGlite search p95 / Home / history, ms | 5.55 / 4.82 / 2.62 | 5.86 / 5.15 / 2.60 |
| Robolectric named import / XMLTV 100k, three runs, ms | 2,627 / 570 | 2,692 / 604 |
| SQLite populated guide p95 / search, ms | 1.460 / 2.827 | 1.625 / 3.266 |
| Unified 100k scan / first page / Discover search, ms | 7,790 / 1.868 / 2.334 | 8,101 / 1.840 / 2.318 |
| PostgreSQL 18, 100k import / search p95, ms | 5,388 / 3.85 | 5,525 / 4.56 |
| PostgreSQL Home / history, ms | 3.67 / 1.88 | 3.60 / 2.04 |
| 4,000 channels and 2,016,000 programmes, guide p95 / median search, ms | 7.25 / 16.33 | 8.89 / 17.76 |
| 100k activity restore, ms / peak Node KiB | 5,051 / 329,508 | 5,566 / 353,152 |
| 100k sync edits, ms / peak Node KiB | 23,998 / 339,312 | 26,950 / 307,036 |

The PostgreSQL runs used a fresh database for each workload. One run per revision showed slower results on several unchanged paths. The library used 59,219,968 index bytes and 32,931,840 table bytes in both runs. The guide used 136,396,800 and 155,664,384 respectively. No extra indexes were added. Reproduce with `tests/library-benchmark.ts`, `NUVORA_EXPLAIN=1 node tests/browse-benchmark.ts`, `tests/guide-benchmark.ts` and `node tests/performance-benchmark.ts restore 100000` or `sync 100000`. Use a separate empty disposable `NUVORA_TEST_DATABASE_URL` each time. External PostgreSQL memory is excluded.

Both Xtream scales passed. With 100k live channels, 500k movies and two million episode records, sampled JVM heap peaked at 109 MiB standalone and 108 MiB connected under a 160 MiB limit. Movie import took 10.72 s and 58.48 s respectively. Search p95 was 0.179 and 6.007 ms. Mid-refresh favorite and stream reads completed in under 1 ms and 19 ms. Cancellation unwound in 664 and 303 µs. These are post-change results only. Large connected imports, populated guide counts, metadata retained for reverse navigation and bulk sync remain scaling risks.

## Verification and reproducibility

- `npm ci`, `npm run format`, `npm run check` and `npm run e2e` passed. The main run passed 135 tests with one optional Samba case skipped. The separate Samba run passed both cases. Chrome covered two profiles, account setup, permissions, restore preview, revocation, HLS and WebM decoding. Ten rapid focus events caused one overlapping account request. See `tests/browser.ts`, `tests/web-assets.test.ts`, `tests/cloud.test.ts` and `tests/cloud-benchmark.ts`.
- All 59 server tests passed against PostgreSQL 18. The disposable container upgrade, stream, revocation, dump and restore check passed. A separate Docker-format build verified the health check because Podman omits it from OCI metadata. No changes were made to a production database or deployment.
- Both Android variants built. Each unit run passed 412 of 429 tests with 17 conditional skips and zero failures. The seven HTTPS server contracts, both optional folder cases (WebDAV and signed Samba) and the Xtream workload ran separately. The six live media-server cases and one public provider demo remained unverified. Debug and release lint passed with nine warnings per variant covering target API, a custom View constructor, Kotlin extensions and text localization.
- From `apps/android` with JDK 17 and Android SDK 36 run `./gradlew -Pandroid.onlyEnableUnitTestForTheTestedBuildType=false :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease`. The unsigned release passed `infrastructure/check-apk.sh` with API 24 minimum, TV launch entry, alignment, notices and test-fixture exclusion. It includes a 4,733-byte dependency profile and 508-byte metadata file. Size grew by 11,388 bytes.
- For large local pages set `NUVORA_LOCAL_BENCH=1` and run `./gradlew :app:testDebugUnitTest --rerun --tests '*LocalLibraryTest.streamLargeLibraryAndSearchTheFinalBatch'`. Check the XML output for the 100-page sample. See the [performance guide](performance.md) for additional host workloads.
- `tests/TvSmoke.kt`, `tests/android-tv.ts`, `tests/tv-suites.ts` and `tests/tv-suites.test.ts` add repeatable TV workloads and a request count check. Use [the device instructions](platforms.md) on an idle, authorized test TV. Set `ANDROID_SERIAL` and run `npm run test:tv -- performance`, `npm run test:tv -- mixed` and `npm run test:tv -- restart`. These take over the screen. The output suite temporarily switches display modes. The harness installs a disposable app and uses loopback fixtures.
- SHIELD regression runs passed `browsing`, `pages`, `mixed`, `live-focus`, `lifecycle` and standalone restart. Both modes passed `guide-refresh`, `live`, `catalog`, `addons`, `unified`, `advanced`, `recording` with restore, and the earlier `output` cases. This covers rapid selection, Back focus, refresh during playback, partial provider failure, caption rendering, app switching, revocation, reconnect and fallback. The output fixture tested synthetic clips, decoder recovery and mode changes. It cannot verify receiver or panel output.
- The first restart and unified checks exposed stale fixture navigation. The guide fixture now checks the focused menu label after navigating past the horizontal Play and Favorite row. Editors opening the keyboard use their configured Search, Next or Done action. The reruns exercised the production controls. External remote and keyboard behavior still requires manual testing.
- Connected restart also passed. The original assertion counted the deliberate expired-token failure as an extra verification. The final assertion checks exact account statuses before Home. The expired session returned 401 then 200 after renewal. The next restart returned only 200. A failed media restart preserved the checkpoint. A successful restart advanced playback, restored the Home card and signed out. The harness removed its apps and forwarding. A final package check found zero TV test installations.

## 2027-01-01 · Scheduling and playback regression

Both SHIELD modes kept two video decoders advancing across two audio switches using synthetic AAC and AC-3 streams. The selected output changed between PCM and AC-3. The test records audio advancement inside Media3. Speaker output requires a listening check.

After the idle LAN update, the refresh status endpoint returned four completed timestamps and four next runs in 4 ms. The warm picker smoke test measured movie median and p95 of 3.53 and 5.54 ms, episode median and p95 of 3.59 and 4.41 ms, and Home median and p95 of 1.67 and 7.28 ms across 30 trials each. The 66 picker reads incurred 4 ms total pool wait, zero busy responses and zero interruptions or timeouts. These are single-workstation regression readings.

The disposable 10,000-row upgrade from schema 51 completed in 616 ms with 570 ms PostgreSQL CPU, 166 MiB peak memory and 3,126,448 bytes of database growth. The rollback check completed in 47 ms. The schedule extension uses the existing schema 62 fields.

## Remaining risks and manual release checks

The checklist is bounded to the findings above. A02, A07, A08, A13 and A14 retain documented costs. A09, S01 and S03 have no evidence for wider changes. B01 remains blocked for shrinking. The following acceptance checks require additional hardware, authorization, credentials or separate release engineering.

1. On a constrained Android TV and Fire TV box repeat the paged test and two-hour `soak` on a dedicated device. Use realistic distinct image sizes with authorized test catalogs. Hold Left and Right across four page boundaries, reverse, switch shelves, open details and press Back during a pending page. Confirm the same poster, grid position, logo and backdrop after settling. Test Automatic and Low memory, portrait and landscape phone or tablet, touch scrolling and layout scaling. Repeat after process death. Record frame deadlines, retained activities, graphics memory, GC pauses and PSS at the same positions and after idle. Collect a Perfetto trace on a dedicated device without personal activity.
2. With a disposable account, use several addons including one slow or unavailable host. Start a search, change the query and profile, dismiss the picker, reopen and inspect the same title. Confirm source ordering, cancellation, episode IDs and no old-profile results. Check that the selected row survives late sources. Repeat with a restricted viewer, PIN lock, offline restart, restored connectivity and device revocation. Run the [real-server contracts and optional provider check](platforms.md) only against approved fixtures.
3. On an authorized library populate multiple playlists, import a large XMLTV feed, open a filtered guide near the last page and refresh while switching channels. Confirm current and next listings, favorite ordering, channel placement, reminders and Back focus. Seek both ways through overlapping SRT and WebVTT subtitles, adjust delay and switch tracks. Test a slow or interrupted connection, background and resume, and confirm the player and server lease release. Compare HDR10, HLG, Dolby Vision, AV1, audio passthrough and lip sync with the physical display and receiver. Synthetic video counters cannot establish picture or audible output quality.
4. On a representative NAS repeat the PostgreSQL workloads and concurrent guide refresh, sync and restores with disposable libraries. Record database CPU, storage latency, lock waits and peak memory. Interrupt exports near the archive limit, restore to a fresh profile and compare favorites, watch history, sources and redaction. Verify rollback and revoked-stream behavior under database contention. Exercise browser setup, a failed Dashboard chunk and Retry through the production proxy. Check stale HTML after a deployment and verify that API responses remain private.
5. On a staging signing setup validate an APK upgrade and rollback using disposable profiles. For a future Macrobenchmark target, use the same release settings for both revisions, measure cold launch, Home, grid return and first frame, then compare compilation with and without a generated profile. Resolve R8 dependencies and exercise SMB, reflection and playback before changing release defaults. Verify Apple build packaging on macOS.
