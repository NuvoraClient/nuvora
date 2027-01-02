# Release audit, 2 January 2027

This review covers Nuvora Server beta 5 with the Dashboard and the Android client in the same checkout. Use the [release gates](rust-migration.md#cutover-gates) and [watch party checks](watch-party.md#verification-before-release) for promotion. The local library is reserved for authenticated catalog and authorized playback checks. Builds, stress tests, rollback and failure injection use disposable data.

## Promotion decisions

**Server and Dashboard — hold.** The amd64 image passed the local upgrade, rollback, restore, relay and revocation tests. Grype found one High advisory in two shipped packages. The release rules require zero. This workstation also lacks a native arm64 runner. Rebuild with fixed packages, scan both platforms without exclusions and run the arm64 image checks before promotion.

**Android — hold.** The eight-player endurance test passed. SHIELD file descriptor use stabilized, but Android still retained released codec wrappers. Repeat the real-provider test on the updated server and complete the hardware and off-network checks below.

## Confirmed issues

| Area | Reproduction and change | Verification |
| --- | --- | --- |
| Managed guide | A publication held a profile lock for over 30 minutes after the ten-minute refresh deadline. New sessions and a playlist upload waited for the lock. The writer now permits foreign-key checks, applies a transaction-local database timeout and joins eligible channels once per playlist. | The synthetic retry reproduced the failed profile lock on the old binary. The same check passed during publication on the corrected binary. No calendar or catch-up rules changed. |
| Activity restore | A sparse archive could leave favorites created after backup. Replace now clears existing activity for the target profile. Staging lives in the restore transaction, with unmatched references preserved across restarts. | Tested Merge, Replace, profile isolation, legacy formats, interruption, rollback and retry. Beta 4 accepts legacy archives and rejects version 3. Re-upgrade restores access to both. |
| Dashboard | An outstanding credential request could repopulate a reopened panel. The panel now cancels the request and clears the timer on close. | The delayed-response browser test failed before the fix and passed after it. |
| Search and storage | The original 100,000-channel benchmark missed the disk and common-search limits. Global searches now use a consistent snapshot to omit unused catalog branches. Schema 63 rebuilds the media reference and provider indexes and reduces two GIN pending lists. | Both the 100,000-channel and mixed-library gates passed after the index changes. See the paired measurements below. |
| Shared titles | Saving a title could scan 900,000 rows while a search index build waited on the same snapshot and timed out. Schema 64 resolves the profile, generation and slot before joining the catalog. | On a mixed million-title library with five profiles the [lookup](catalog-performance.md#schema-64-shared-title-lookup) took 0.45 ms versus 8,489.6 ms. All three failing sustained and conversion scenarios passed again. |
| Episode storage | The old mixed library used about 3.10 GB for 2.6 million entries against 2.40 GB for beta 4. Schema 65 allows episodes to share a series index key and orders matching rows when read. | The populated upgrade fixture verifies both index definitions through downgrade, then returns to beta 4. |
| Shutdown | A process stopped just after publishing readiness could miss graceful shutdown. The Unix signal handlers now register before binding listeners. | 78 of 100 immediate stops were unclean before the fix and zero afterward. Both populated upgrade fixtures passed, along with every one of the 65 migration boundaries. |
| SHIELD | Android 11 on the test SHIELD retained released codec wrappers through display listeners. Retired threads held display receivers. The app now reuses one playback thread per pane on this device family. Repeated screen creation also allocated new fonts and artwork. | Thread reuse bounded descriptor use. Reusing graphics reduced native allocation growth from 54,823 to 964 KiB over the same accelerated workload. The platform still retains wrappers. See the playback results below. |
| Live TV controls | After changing channels, a detached player's delayed callback could steal focus from the new keypad button. A focus trace caught the old timer firing 119 ms after focus returned. The player now cancels the callback through the same main-thread handler used to schedule it. | Before the fix a loop failed on the fourth cancellation. Afterward, 24 consecutive cancellations passed in each of standalone and connected playback. The regression also checks focus three seconds after Back. |
| Party controls | At token expiry the connection could close just before a host command reached a guest. A two-hour run measured a slowest seek of 1,513 ms. | The client now reconciles immediately after losing an established socket and reports status while the socket is down. The forced expiration regression passed with all eight sessions renewed. |

## Server and Dashboard evidence

`npm run check` passed 35 Rust tests and 177 of 178 TypeScript tests. The skipped SMB case ran separately with signed connections over IPv4 and IPv6. The parity, Dashboard browser, Android HTTPS and npm dependency checks passed. The browser test measured a 215,051-byte change in heap and backing storage. The large transfer tests covered 100,000 edits, restores and exports. A separate 274,000-record restore took 16.444 s with 32,952 KiB peak RSS.

The amd64 run verified the non-root runtime, scheduled imports, failed replacement, beta 4 upgrade and rollback, PostgreSQL dump restore, revocation and FFmpeg decoding. The image installs the runtime libraries, certificate bundle and Alpine package inventory into a minimal filesystem. Grype reported five High package matches before packaging changes and two afterward. Both remaining matches were CVE-2026-120664 in `libssl3` and `libcrypto3` 3.5.10-r0. The signed Alpine 3.24 repository offered no later revision during this review. No finding was suppressed.

The separate Cargo inventory had two Medium matches for GHSA-c38w-74pg-36hr. The normal server dependency tree included `rsa` 0.10.0-rc.18 through the SMB integration. The inventory also lists 0.9.10, which was absent from that tree. Recheck both inventories after upgrading the dependencies. The local scan reports and Cargo inventory are in the ignored `dist/release-audit-20270102/` directory.

The [paired measurements](rust-benchmarks-65.json) used one warm-up pair and five measured pairs in alternating order on one Linux amd64 host. The servers ran with two CPUs and 1 GiB each. Database sizes use decimal units and include PostgreSQL indexes. Peak and idle memory cover the server process. The [commands and cutover rules](rust-migration.md#reproduce-the-measurements) stay unchanged. Run `node tests/rust-performance.test.ts` to recompute the medians and check the gates.

| Median measurement | Beta 4 | Schema 65 |
| --- | ---: | ---: |
| 100,000 channels, import | 6.665 s | 5.480 s |
| 100,000 channels, database | 101.23 MB | 111.18 MB |
| 100,000 channels, broad search p95 | 3.57 ms | 2.25 ms |
| 2.6 million entries, import | 210.685 s | 210.437 s |
| 2.6 million entries, database | 2.400 GB | 2.606 GB |
| 2.6 million entries, CPU time | 41.734 s | 19.736 s |
| 2.6 million entries, idle memory | 128.4 MiB | 19.5 MiB |
| 2.6 million entries, peak memory | 343.3 MiB | 50.6 MiB |
| 2.6 million entries, single-title search p95 | 1,380.26 ms | 3.11 ms |
| 2.6 million entries, broad search p95 | 2.83 ms | 2.68 ms |
| 16 viewers, search p95 | 10.37 ms | 6.16 ms |
| 16 viewers, heartbeat p95 | 10.93 ms | 9.48 ms |
| 2,016,000 programmes, import | 31.034 s | 30.373 s |
| 100,000 activity records, restore | 6.577 s | 7.062 s |
| 100,000 sync edits | 33.857 s | 21.863 s |

All three comparisons passed the existing performance gates. Database growth and restore time remain close to the 10% limit. The initial guide insert now skips comparisons against an empty playlist schedule and stages typed rows. Replace can apply same-profile activity by exact fingerprint and content reference. A missing title takes the normal recovery path, even when its old ID belongs to another work. The extended comparison includes the final guide and restore optimizations. Channel-only and mixed imports were measured before those two changes. Concurrent workloads on this PC can affect absolute timings.

All 34 documented catalog, managed connection, import and upgrade scenarios passed on rerun. The 100,000 and 900,000-entry upgrade tests passed with the corrected shutdown path. One separate million-title managed import took 7.50 s to publish. The [five-second target](catalog-performance.md) remains open.

### Server endurance

The eight-hour runs used separate disposable PostgreSQL databases with 100,000 channels. Each round started playback reservations for 1, 4, 8 or 16 viewers in rotation. Each viewer performed five searches and five heartbeats. Every round asserted that the playback table was empty after cleanup. This exercises server sessions and resource use without contacting media providers. Other workloads ran concurrently.

The schema 65 run completed 1,904 rounds and 13,804 playback sessions. All 69,020 searches and 69,020 heartbeats succeeded. The process high-water mark through import was 53,928 KiB. Round-end RSS started at 28,716 KiB, peaked at 28,752 KiB and finished at 11,824 KiB. No residual playback rows or sustained memory growth appeared in this workload.

The initial build and two intermediate builds completed 1,876, 1,878 and 1,903 rounds respectively. The schema 65 endurance build preceded the final guide import, restore batching and signal registration changes. The comparison and upgrade tests above cover those paths separately.

## Android coverage

Debug and unsigned release builds and both lint tasks passed. Lint reported 21 warnings in debug and 15 in release. The default JVM run passed 519 tests and skipped 18 with special prerequisites. The separate runs below exercised all 18. Counts overlap with the default suite.

- The HTTPS fixture ran eight server and watch party contract tests, including an addon built with the official SDK.
- All 93 tests in the expanded library, guide, folder and cloud run passed. The run enabled 100,000-entry inputs, a public read-only demo, a signed disposable Samba share and HTTPS WebDAV. The Android Xtream benchmark handled 2.6 million entries with the 160 MiB heap limit.
- Six direct and HLS checks passed against disposable Jellyfin, Emby and unclaimed Plex instances with one generated seven-minute film. Plex needed outbound access to download its H.264 decoder. Its first isolated run failed at the transcoder. No personal media server was linked.
- The [eight-player probe](watch-party.md#verification-before-release) forced concurrent expiration a quarter second before a seek and verified eight distinct session renewals. The first fix brought the two-hour maximum down to 1,167 ms, still over the one-second limit. The one late seek occurred 45 minutes into the run. The client now reconnects immediately with renewed credentials and shortens the polling interval when the socket is down. The final probes measured 207 ms maximum delivery with WebSockets and 519 ms when the test proxy refused upgrades.
- The final two-hour run passed with eight players on two Android Studio emulators. All 360 host seeks reached every participant within 296 ms. Across 22,680 guest comparisons the p95 drift was 64 ms and the maximum was 93 ms. The limits were one second for each command and 500 ms for p95 drift. This covers independent Media3 players, profiles and sessions sharing two virtual devices.
- After the reconnect changes, the paired emulator run measured 38 ms movie and 33 ms episode p95 drift. With upgrades blocked the measurements were 48 and 78 ms. Buffering recovery took 774 and 805 ms respectively. Both modes passed guest controls, mismatched cut rejection and Play next.
- The paired phone and TV test and two tablet-size emulator displays passed with generated movies and episodes. At 1,600 × 2,560 and 2,560 × 1,600 pixels, tablet p95 differences ranged from 35 to 74 ms. The emulated phone measured 43 ms for the movie and 15 ms for the episode. All three buffering recoveries completed in under 850 ms. These layout measurements preceded the socket fix.

### SHIELD playback

Each completed two-hour run switched between generated HLS and MP4 223 times. Every ten-second interval advanced by more than 120 rendered frames. The last run lasted 7,216.357 s. These are the first and last readings from outside the app. The baseline sampled every two minutes and the repeats every minute. The final run included the graphics changes and preceded the keypad timer fix.

| Resource | Baseline | Thread reuse | Thread and graphics reuse |
| --- | ---: | ---: | ---: |
| Open file descriptors | 180 → 1,073 | 189 → 197 | 180 → 189 |
| Native heap PSS, KiB | 67,096 → 160,564 | 68,700 → 164,400 | 65,012 → 72,356 |
| Total PSS, KiB | 193,570 → 336,186 | 211,848 → 349,894 | 190,784 → 234,318 |
| Activities | 1 → 1 | 1 → 1 | 1 → 1 |

With thread reuse alone, the 44 in-app samples taken between playbacks showed 150–165 open descriptors. Post-GC heap snapshots at about 20 and 100 minutes showed three handler threads and two choreographers in each sample. Android's display manager retained 36 then 185 codec wrappers, with a single active native codec context in each snapshot. The playback thread fix keeps player, decoder and surface release intact.

With graphics reuse as well, the 44 in-app samples showed 149–158 open descriptors. In the external samples, the median native heap PSS over the first ten minutes was 69,818 KiB and over the last ten it was 72,370 KiB. Median descriptor counts were 187 and 187.5 respectively.

Partial native allocation samples identified repeated graphics allocations. Three accelerated runs used identical generated playback and navigation for 120 switches. Each waited for rendered frames, shortened the playback interval and requested garbage collection before the readings below. These are allocated native bytes expressed in KiB, a different measure from PSS.

| Reused objects | Cycle 5 | Cycle 120 | Increase |
| --- | ---: | ---: | ---: |
| Playback threads | 74,010 | 128,833 | 54,823 |
| Threads and two heading weights | 72,342 | 92,547 | 20,205 |
| Threads, weights and four panorama sizes | 71,813 | 72,777 | 964 |

The app now reuses the two bundled font weights and shares read-only panorama paths and paints by size. The caches retain neither screens nor contexts. Native graphics tests checked glyph rendering, custom fonts, path reuse, eviction and identical redraw after eviction.

An earlier run with both changes stopped in standby after 140 switches. Its heap snapshot after about 63 minutes still showed 116 codec wrappers retained by the Android framework, one native codec context, one player and one activity. Bounded descriptor counts and lower native allocations do not prove that the platform releases every object. Recheck the listener count on other SHIELD firmware before closing the leak investigation.

### TV regression

All 51 phases of the full TV suite passed across separate emulator and SHIELD runs, including targeted reruns after fixes. The TV checks used randomly named test packages, generated media and disposable server data. Separate runs covered restarts, upgrade, profiles and permissions, guide navigation, recordings, network folders, subtitles and track preferences. The runner now waits for the correct active window, starts the recording completion budget at the scheduled time, follows the current settings and subtitle controls and fetches guide counts when deferred. Only the temporary package is cleared between the restart and guide refresh scenarios.

The TV emulator selected the HDR10+ video track but failed to decode it with Media3 error 4003. It also lacked the AC-3 audio path used for the second Multiview stream. Both output and Multiview passed on the SHIELD in standalone and connected modes. Six generated MP4 clips started in 449–897 ms standalone and 425–819 ms connected. The SHIELD rendered the HDR10+ clip and stopped the unsupported AV1 clip before playback. These checks use decoder counters and stream metadata.

Both Multiview runs recovered from a stalled stream, kept both pictures advancing and reported PCM 16-bit and AC-3 on audio switches. Connected mode verified slot counts while adding and removing the second pane and returned to zero after exit. Confirm audible output and the display's HDR mode separately.

The separate 30-minute Android TV emulator run completed 58 live and movie switches in 1,819.637 s. The SHIELD performance suite passed again after the keypad fix. These medians are from the same device on debug builds. The startup and browsing samples each cover ten iterations. The artwork test includes six samples in each of three memory configurations.

| Measurement | Initial SHIELD run | Updated build |
| --- | ---: | ---: |
| Welcome screen ready on first start, ms | 1,012.5 | 1,025 |
| Welcome screen ready on warm start, ms | 562 | 559.5 |
| Browsing PSS, KiB | 88,290.5 | 81,902.5 |
| Standard artwork PSS, KiB | 130,328 | 110,795 |
| Video startup across both modes, ms | 466.5 | 457 |

Full-HD artwork passed twice on the updated build. A final run used the original Android sources with the same instrumentation. Each cell below is the median of six PSS samples in KiB. Comparing the three modes separately helps distinguish initial image loading from reuse.

| Mode | Original | Updated | Updated repeat | Original repeat |
| --- | ---: | ---: | ---: | ---: |
| Automatic, fresh | 183,154 | 181,019 | 176,476 | 178,318 |
| Low memory | 114,973 | 123,824 | 111,402 | 108,311.5 |
| Automatic again | 131,140.5 | 127,484 | 145,246 | 131,132.5 |

The updated build peaked at 209,931 KiB and the original repeat at 207,320 KiB. Returning from details in Low memory took 333 and 331 ms on the updated build, compared with 206 and 380 ms on the original. These samples do not establish a consistent improvement for full-HD artwork. Monitor the return to Automatic mode on lower-memory TVs.

## Test boundaries

The workstation has one physical Android TV device. D-pad events are injected during automated tests. Physical remote and touch use, hardware audio and HDR output, prolonged background scheduling, real NAS and external network conditions still need qualification. The APK checks did not use a production signing key. The server needs native arm64 verification and a clean release scan on both platforms. No publication or signing workflow ran.

The existing service repeatedly blocked work during guide publication. Four times, canceling only the expired publication statement after more than 30 minutes interrupted that refresh and freed its lock. Both existing profiles passed the catalog check again. The service stayed online on the earlier binary and the blockage recurred. The schedule, firewall, access rules and installed household apps stayed unchanged.

The LAN rerun used the existing accounts on the phone emulator and SHIELD. The movie invitation reached the guest but the guest never became ready. The cause remains unresolved. Later episode and different-addon attempts timed out while new logins were blocked. The [previous successful tests](../PROGRESS.md#2027-01-01--watch-parties-with-real-providers) predate these changes.

After the audit, the [development server and SHIELD update](../PROGRESS.md#2027-01-02--development-server-and-shield-update) passed both account checks during scheduled guide processing. Playback authorization and release passed for a movie and an episode. Repeat the movie, episode and cross-addon watch parties with rendered video and inspect saved positions on each profile before promotion.
