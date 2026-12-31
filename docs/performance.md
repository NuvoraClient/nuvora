# Performance checks

See the [stabilization measurements](catalog-performance.md#stabilization-measurements) for Home, picker and guide latency, temporary writes, Dashboard memory and shared-library recovery up to 2.6 million titles.

See the [application-wide performance review](performance-audit.md) for paired SHIELD, Chrome, cloud listing and database results. Run `node tests/cloud-benchmark.ts` from the repository root to measure first result, full enumeration and peak process RSS for ten synthetic folders of 10,000 files each.

For large server-managed Xtream feeds and the Android picker, start with the [PostgreSQL bottleneck map and deployment checks](catalog-performance.md). For Rust server timings and the memory acceptance threshold, use the [paired PostgreSQL measurements](rust-migration.md#reproduce-the-measurements). For individual probes, run `npm run build` and set `export NUVORA_RUST_BINARY=target/release/nuvora-server`. Each command through `infrastructure/rust-postgres.sh` starts a new private PostgreSQL 18 container and cleans it up on exit. Use `CONTAINER_ENGINE=podman` for Podman.

## Global search after an import

Run both paired workloads immediately after loading each library. The server asks PostgreSQL to plan a global search for the supplied term. A rare title can use the text index, while a common term can stop after the first 51 matches in ID order. The 51st match tells the client whether to request another page.

PostgreSQL can defer text index updates in a [GIN pending list](https://www.postgresql.org/docs/18/gin.html#GIN-FAST-UPDATE). A large list made the planner choose an ordered scan on a fresh 100,000-channel library. After processing at least 5,000 entries in a quick import, changing at least 5,000 rows during playlist publication, or rebuilding at least 5,000 media mappings during restore, Nuvora merges pending writes for the available library, playlist and channel search indexes and refreshes the media statistics. Quick imports update estimates for membership keys, kind and visibility. Named publications and restores also refresh playlist text and series statistics. PGlite transfer builds the new indexes and merges pending library text before commit.

Explicit cleanup requires the [index owner's privileges](https://github.com/postgres/postgres/blob/REL_18_STABLE/src/backend/access/gin/ginfast.c#L967-L1002) and permission to run [`gin_clean_pending_list`](https://www.postgresql.org/docs/18/functions-admin.html#FUNCTIONS-ADMIN-INDEX). Other roles leave that work to PostgreSQL. Keep autovacuum enabled in normal operation. The isolated tests in `tests/large-playlist.test.ts` pause it to verify the initial search, cursor and cleanup independently.

## Library and guide benchmarks

Earlier measurements below are from Node.js 24.22.1 on a Linux x86_64 development host unless otherwise specified. Current server probes include loopback HTTP and report the Rust process high-water mark. Representative NAS measurements remain open.

- `npm run bench` streams 100,000 live channels, 500,000 movie entries and two million episode records without writing them to storage. One run took 3.893 seconds and peaked at 245,364 KiB process RSS.
- `bash infrastructure/rust-postgres.sh node tests/library-benchmark.ts` streams 100,000 channels through address encryption and batched SQL writes. It verifies 50 individual full-text lookups through the authenticated HTTP endpoint. The 95th percentile uses nearest rank.

| Store | Import | Search p95 | Peak Node process RSS |
| --- | ---: | ---: | ---: |
| Embedded PGlite | 3.037 s | 2.71 ms | 1,153,972 KiB |
| PostgreSQL 18.7 | 2.711 s | 2.22 ms | 142,252 KiB |

The library benchmark reserves the last channel, reports a successful start, releases the slot and reads Recent channels and Home. These single measurements use one visit among 100,000 channels. They exclude network and rendering time.

| Store | Report start | Read live history | Read Home |
| --- | ---: | ---: | ---: |
| Embedded PGlite | 2.75 ms | 1.85 ms | 3.27 ms |
| PostgreSQL 18.7 | 2.30 ms | 1.15 ms | 1.85 ms |

The [standalone Android import check](platforms.md) read one recent channel among 100,000 in 0.61 ms under Robolectric. The SQLite query starts with the visit index so a short history avoids scanning and sorting all live channels. Repeat on physical hardware with longer histories and hidden groups.

The benchmark now verifies all 100,000 live entries in an authenticated overview request after the 50 searches. In a separate run, the overview took 251 ms on each store, including the 250 ms minimum CPU sample window. This measures a warm, in-process request. The query scans the library, so larger databases and simultaneous writes need separate testing.

The embedded measurement includes the database process memory. The external measurement excludes PostgreSQL memory. Prefer external PostgreSQL for large libraries. Before refreshing planner statistics, the embedded search p95 was 168 ms. Query plans showed that the initial search scanned the owner's rows. Running ANALYZE after large imports enabled the text index.

Section 24 targets local search below 100 ms. Measure concurrent refresh, general text queries, guide navigation, startup and playback on representative hardware before claiming that target.

## Android Xtream catalogs

With the [Android toolchain](platforms.md), run `npm run bench:xtream -- --small` for a tenth-scale check. For the full run use `npm run bench:xtream`. Both use an automatically managed disposable PostgreSQL 18 database and a debug-only test provider.

A loopback HTTPS provider streams 100,000 series and a stress case with 2,000 seasons of 1,000 episodes each. Browsing scans all two million records. Import scans again and saves only the selected final season. Two other active playlists hold 100,000 channels and 500,000 movies. See the [separate XMLTV benchmark](#multi-day-guide) for two million listings.

Before optimization, the 100,000-channel refresh took 3.68 s locally and 6.42 s connected. Publishing 500,000 movies exceeded Android’s 12-second response timeout. With unchanged media writes removed and a longer final publish timeout, the same workload refreshed in 1.07 s and 4.23 s respectively. The connected movie import completed in 30.59 s. These single runs used the default 512 MiB test heap.

The benchmark now caps the test JVM at 160 MiB and samples used heap every 20 ms. This includes Robolectric and excludes native SQLite buffers, Node and PostgreSQL. Standalone runs first, so connected timings benefit from a warm JVM. Each mode cancels after 50,000 channels, verifies the original playlist and checks favorite and stream access from a second reader halfway through the retry. Cancellation measures client unwinding from a parser checkpoint. Server cleanup is verified separately at the end.

One capped run on Java 17 and PostgreSQL 18.7 measured the following. Search uses the last 50 movie titles and nearest-rank p95. Each library page contains 50 titles. Times include HTTPS and exclude rendering.

| Operation | Standalone | Connected |
| --- | ---: | ---: |
| First / last series page | 15 / 162 ms | <1 / 48 ms |
| Last season page / import selected season | 684 / 768 ms | 581 / 657 ms |
| Live import / refresh | 3.40 / 1.06 s | 5.40 / 4.28 s |
| Cancellation at midpoint | 0.66 ms | 0.35 ms |
| Read favorite and resolve stream during refresh | 1 ms | 40 ms |
| Movie import | 15.96 s | 26.70 s |
| First search / p95 | 2.01 / 0.57 ms | 7.36 / 5.57 ms |
| 50 library pages combined | 399 ms | 74 ms |
| Peak sampled JVM heap | 109 MiB | 108 MiB |

Before running `ANALYZE media` after large named uploads, connected search p95 reached 174 ms. PostgreSQL chose the guide index for personal labels and discarded 100,000 rows for one movie query. With refreshed statistics it chose the edited-channel index. On the same database, `EXPLAIN ANALYZE` measured 106 ms before and 4 ms after. The search target still needs verification with broad queries and physical hardware.

On the Android 11 Shield, `npm run test:tv -- catalog` published 10,000 channels in 8.38 s locally and 1.60 s connected. The refresh took 4.46 s and 1.33 s respectively. The same Media3 player advanced during and after refresh. These smaller tests use synthetic HLS, ADB forwarding and a workstation server. Full-size hardware memory and frame timing remain open.

## Xtream radio discovery

From `apps/android`, run `NUVORA_LOCAL_BENCH=1 ./gradlew :app:testDebugUnitTest --tests '*LocalLibraryTest.radioDiscoveryStreamsLargeCatalogAndHonorsCancellation' --rerun-tasks`. Read the output in `app/build/test-results/testDebugUnitTest`. A Robolectric run identified seven radio categories in 100,000 synthetic live entries in 201 ms. This includes generating and parsing JSON. It excludes network time, category name lookup and database writes. Regular tests use 1,000 entries and also check cancellation, invalid input and a TV channel named Radio.

## Multi-day guide

Run `bash infrastructure/rust-postgres.sh node tests/guide-benchmark.ts`. The test imports 4,000 channels and generates 2,016,000 half-hour programmes covering 10½ days. It makes 50 authenticated requests at different channel and time offsets and verifies 12 channels and six programmes per channel on each page.

With three days of archive retention on every channel, 50 replay reservations on PostgreSQL 18.7 measured 1.90 ms median and 2.40 ms p95. This includes session, programme and playback limit checks and decryption. Each reservation was released outside the timed interval. The 50 guide pages measured 5.47 ms median and 6.60 ms p95, with a maximum response of 9,121 bytes. The benchmark excludes network latency and provider playback.

The programme artwork test imports one illustrated listing per channel and verifies that the grid omits image addresses. Across 50 in-process PostgreSQL 18.7 requests each, resolving one encrypted link measured 0.98 ms median and 1.07 ms p95. Grid reads measured 6.11 ms median and 7.82 ms p95. These measurements exclude downloading and decoding provider images.

With an icon on every tenth listing, the standalone benchmark under Robolectric imported 100,000 programmes in 1,523 ms. Across 50 windows of 48 listings, SQLite measured 1.50 ms p95. The test verifies availability without downloading images.

With search indexes, reverse paging and the channel settings lookup, one PostgreSQL run measured a 3.63 ms median and 4.92 ms p95 for the grid. The largest response was 7,551 bytes with short synthetic titles and descriptions. These timings exclude the network and Android rendering. Measure frame pacing and concurrent imports separately.

For channel information, the same test queries one channel at a time with a provider group filter and checks the exact current and next programme across 50 channel and time combinations. On PostgreSQL 18.7, the median was 1.21 ms and p95 was 1.55 ms. In the separate 100,000-channel Android test, two scoped SQLite reads under Robolectric took 0.67 ms combined, one match and one filtered result. These workstation measurements exclude network and display time.

The benchmark also searches for ten two-word titles matching 4,000 listings each, with a group filter. The median was 19.35 ms and the slowest request took 24.19 ms. A second-page query matching all 2,016,000 titles took 544 ms. This dataset used automatic IDs and zero offsets. A previous plan underestimated the channel count after bulk import and repeatedly scanned the same title index, taking 48 seconds for a targeted search. The server discourages nested loops only inside the search transaction.

The same PostgreSQL benchmark now hides every other channel and checks the next and previous cursors and every visible ID. One such page took 3.30 ms. After hiding the remaining provider group, a targeted programme search returned no matches in 2.89 ms. The unfiltered grid p95 for this run was 5.57 ms. These are workstation measurements with synthetic data.

With `ordered=true` on PostgreSQL 18.7, the 50 grid requests had a 5.96 ms median and 7.67 ms p95. A page with half the channels hidden took 5.07 ms. Moving channel 4,000 to the first visible position took 56.07 ms. Seeking to its new position by media ID took 7.00 ms. A broad second-page search still took 570.60 ms.

In the 100,000-channel `LocalLibraryTest` benchmark under Robolectric, moving the final channel to the top took 192 ms. Reading the first and anchored pages took 25 ms combined. In a separate run with 1,024 thumbnails, reading a Library page with 50 saved logos took 22 ms. These timings exclude device rendering and network latency.

With 1,024 saved channel logos, two PostgreSQL 18.7 runs of 50 ordered guide requests measured medians of 5.91 and 6.13 ms and p95 values of 6.92 and 10.44 ms. The largest grid response was 7,969 bytes. A separate batch of 50 uncached thumbnails took 8.12 and 8.67 ms and transferred 1,640,152 bytes per run in process. Only version numbers travel with guide rows. Repeat on a physical device over a constrained network to measure the cost of a cold cache.

For a separate standalone measurement run `NUVORA_LOCAL_BENCH=1 ./gradlew :app:testDebugUnitTest --tests '*GuideTest' --rerun-tasks` from `apps/android`. Under Robolectric, one run imported and indexed 100,000 minute-long listings in 1,376 ms. Across 50 windows for that single channel, each returning the 48-listing limit, SQLite took 0.85 ms at p95. A prefix query for the final title took 0.68 ms. This measures the host test environment. Repeat on physical devices before drawing conclusions about touch or remote latency.

## Android TV launch

On NVIDIA SHIELD Android TV with Android 11 and a 1920×1080 UI, three cold launches of debug builds with the keyboard fix reported 1,267 ms, 1,026 ms and 1,158 ms via `adb shell am start -W` (`TotalTime`). These are activity launch samples. Measure warm launch, first usable library, playback startup and sustained frame pacing separately.

## Android playback startup

On an Android 11 NVIDIA SHIELD, `npm run test:tv -- output` measured six fresh plays per library in each build. The timer starts at the library play action and ends when Media3 is playing and its rendered video counter is positive, sampled about every 10 ms. The connected measurement includes authorization. Each run uses a separate test process per mode with an already open library.

The test serves the same synthetic 640 × 360, 24 fps H.264 fast-start MP4 without sound over HTTPS at about twice its average bitrate. Each URL is new, with no resume point. The initial display mode was 3840 × 2160 at 59.940 Hz. The baseline used commit `c3082e9` with the timing harness. The comparison used the same stream and seamless display setting with a 500 ms initial streaming threshold for movies and episodes, down from 1,000 ms. The 2,000 ms recovery threshold and live presets stayed unchanged.

| Library | First play before → after | Next five before (ms) | Next five after (ms) | Median of five before → after |
| --- | ---: | --- | --- | ---: |
| Standalone | 1,060 → 859 ms | 729, 738, 695, 726, 690 | 483, 475, 456, 486, 462 | 726 → 475 ms |
| Connected | 995 → 813 ms | 658, 678, 665, 678, 671 | 436, 429, 398, 407, 407 | 671 → 407 ms |

An earlier run with the reduced threshold measured repeat medians of 472 ms standalone and 421 ms connected. Each play reached at least 24 rendered frames. These are small samples on one device with a paced local server. They exclude app launch and HDMI renegotiation. A shorter initial buffer leaves less protection against an early network stall. Measure startup and stalls together on variable networks and production media before generalizing. The in-app startup reading starts later, during player setup.

## Android unified library paging

With `NUVORA_LOCAL_BENCH=1`, run `./gradlew :app:testDebugUnitTest --rerun --tests '*UnifiedTest.pageAcrossVersionsWithoutMaterializingTheLibrary'` from `apps/android`. The test writes 100,000 synthetic playlist versions in 50,000 matched pairs, checks counts, page boundaries and the last record. One host run with Robolectric API 34 took 1,850 ms for encrypted indexing and 4.53 ms to read the first 24 works plus one lookahead. These measurements exclude network requests, UI rendering and hardware Keystore latency. Large collections still need timing on physical Android hardware.

### Discover queries

The same 100,000-version test now builds the discovery indexes and checks search, the Movies view and recommendations. On the host with Robolectric API 34, one run took 7,976 ms to index, 6.08 ms for the first unified page, 3.16 ms for a selective word search and 5.43 ms for the first Movies page. Saving a title and reading suggestions together took 7.53 ms. The earlier indexing measurement above predates the additional word and series indexes.

An initial recommendation query repeatedly scored the whole catalog. The run was stopped after more than a minute. The replacement bounds candidates per saved signal and uses indexed lookups. This workload used a single year and two copies per title. Broad searches, large show lists, many saved titles and real flash storage still need device measurements.

## Android named playlist import

With `NUVORA_LOCAL_BENCH=1`, run `./gradlew :app:testDebugUnitTest --tests '*LocalLibraryTest.namedImportPublishesUniqueChannelsWithoutRebuildingUnrelatedGroups'` from `apps/android`. The development host took 4,429 ms to publish 100,000 unique synthetic live streams in 100 groups using Robolectric. The measurement includes generation, parsing, encryption and SQLite publication. It excludes network transfers, guide data, artwork, overlap with existing sources and physical TV storage costs.

After batching shared metadata and search updates, the same 100,000-channel host fixture took 2,982 ms in one run. This synthetic input has no encrypted artwork. Provider network time and the cost of converting Xtream responses to M3U remain separate.

The isolated `guide-refresh` test also measures a named import on the Android 11 SHIELD. With 1,000 in-memory M3U entries across 70 groups, batched writes took 699–728 ms in three runs. An earlier build with individual prepared writes took 1,174 ms. The final group-edit run removed this sole playlist in 51 ms. These measurements cover the local database transaction and exclude downloads, logos and guide parsing. Removing one of several overlapping sources also reconciles shared URLs.

### Offline playlist and XMLTV refresh

Run `npm run test:tv -- guide-refresh standalone` on an idle authorized TV. The fixture measures local publication with synthetic inputs. It also checks group edits, guide navigation and active playback during updates. One Android 11 SHIELD run with schema 20 produced these times.

| Input | First import | Identical refresh | One changed title |
| --- | ---: | ---: | ---: |
| 1,000 channels in 70 groups | 609 ms | 7 ms | — |
| 10,000 listings across 1,000 channels | 846 ms | 24 ms | 608 ms |

Changing only the last title exercises replay after a matching prefix. Deleting the sole playlist together with its 10,000 listings took 196 ms. Earlier removal timings above excluded the guide. These samples exclude downloads, provider conversion and image fetching. The first refresh of an existing installation must populate the fingerprints. Changed named playlists still reconcile full membership. Measure real provider latency separately.

### Android live playback under delayed HLS delivery

Run `npm run test:tv -- catalog standalone` on an idle authorized TV. After the catalog checks, the HTTPS fixture serves rolling playlists of two-second video segments. It delays each of the next two segments by 5.7 seconds without closing the connection. The test counts transitions back to buffering and rendered frames during 15 seconds of playback after the first 24 frames.

| Android 11 SHIELD, 24 fps | Original behavior | Updated Automatic setting |
| --- | --- | --- |
| 24-second window | 2 stalls, 227 frames | 0 stalls, 360 frames |
| 10-second window | 2 stalls, 226 frames | 1 stall, 177 frames |

A separate synthetic segment request returned HTTP 503 with a body that continued for 18 seconds. Reading that body before retrying caused one stall and 359 rendered frames over 17.5 seconds. Closing the failed response immediately allowed Media3 to retry before the reserve ran out, rendering 420 frames with no stall.

The longer window allowed a 16-second starting reserve. The shorter window kept its six-second starting reserve. Waiting for more data before resuming on the short window reduced repeated stops at the cost of a longer pause. These are individual synthetic runs. They do not measure provider reliability, total sports broadcast delay or a sustained bandwidth shortage.

## Goal 14 baseline

On Linux x86_64 with Node 24.22.1, the 2.6-million-entry parser fixture took 5.358 seconds and peaked at 253,380 KiB RSS. The embedded 100,000-channel library took 5.946 seconds, with search p95 of 5.45 ms and peak RSS of 1,157,368 KiB. These are isolated single runs.

Run `bash infrastructure/rust-postgres.sh node tests/guide-benchmark.ts`. In the beta 4 baseline on PostgreSQL 18.7 with 4,000 channels and 2,016,000 programmes, guide paging measured 9.18 ms p95. Ten specific searches measured 23.87 ms median and 31.20 ms maximum. One broad prefix measured 78.87 ms for the first page and 3.46 ms for the second. Before the cursor optimization the latter took 895 ms. The quick path requires a full page plus one extra match at the same corrected start time. Other distributions use the general query and can take longer. These times exclude device rendering and network latency.

On Android, Low memory, Balanced and High performance request 8, 16 and 32 MiB of decoded catalog art respectively. Automatic starts at 16 MiB. Low-RAM devices cap the request at 8 MiB. A further cap uses one eighth of the Android memory class. Effective budgets select two to four workers. Memory pressure releases cached artwork and metadata. This does not resize Media3 playback buffers.

## 2026-12-25 memory review

The Android regression in `CinemaTest` opened and dismissed the episode picker ten times on one player anchor. The original implementation left ten listeners holding dialogs until the anchor detached. Each dismissal now restores the baseline count. With 500 synthetic cards, an 800-pixel viewport and a saved position of 250, the Home row test checks forward focus movement, both ends of the list and fewer than 30 card allocations. The adapter still retains loaded item metadata. Robolectric cannot establish physical TV frame rates or peak device memory.

The following host checks compared the code at `3d7ea75` with the revised implementation on Node.js 24.22.1. Memory figures are peak process RSS, including the test fixture.

| Synthetic workload | Before | After |
| --- | ---: | ---: |
| 100,000 activity rows, 49 MiB encoded | 334 MiB | 123 MiB |
| 300,000 activity rows, over the 128 MiB encoded limit | 817 MiB | 133 MiB |
| 100,000 portal channels converted to library entries | 524 ms, 378 MiB | 186 ms, 160 MiB |
| Select the first portal channel | 92 ms, 208 MiB | 63 ms, 152 MiB |
| Notification after a sync push with 100 matching sockets | 101 queries | 2 queries |

The backup probe supplied synthetic media rows to the collector and counted encoded output without writing it to disk. The revised writer stopped after 259,712 rows in the oversized run. The totals depend on field sizes. The portal measurements are medians of three fresh processes with a 10,066,688-byte response delivered in 64 KiB chunks. They include validation and conversion, exclude database ingestion and network latency, and check channel names, groups and references. Channel selection still reads the full response. The notification check counted calls through the response hook with simulated sockets. A separate local WebSocket test exercises session expiry against an embedded database.

Run `npm run check` for the server regressions. From `apps/android`, run `./gradlew :app:testDebugUnitTest --tests '*CinemaTest' --tests '*LocalLibraryTest'` for the Android checks. Repeat long horizontal scrolling and picker dismissal under a device heap profiler before drawing conclusions about low-memory TVs.

## 2026-12-28 · Android TV artwork and focus

On the same Android 11 SHIELD, `npm run test:tv -- pages` moved from card 0 to 150 and back in each of three passes with synthetic, delayed artwork. Each run began with a fresh isolated install. Artwork stayed on disk between passes. Home kept focus through all 900 moves in both runs.

| Pass | Before p95 / p99 (ms) | After p95 / p99 (ms) | Image requests before → after | Final PSS before → after (KiB) |
| --- | ---: | ---: | ---: | ---: |
| Automatic | 11.039 / 15.768 | 10.221 / 13.320 | 167 → 153 | 180,969 → 161,527 |
| Low memory | 10.216 / 14.644 | 9.460 / 13.173 | 7 → 0 | 132,078 → 102,647 |
| Automatic | 10.111 / 14.512 | 9.714 / 12.841 | 10 → 0 | 135,540 → 133,030 |

Waiting for settled focus before uncached logo and background work reduced cancelled requests from 31 to zero in this run. PSS is a sample, and these measurements depend on the device and cache. The small fixture measures navigation with network latency. Repeat with real high-resolution art on lower-memory devices before drawing conclusions about decode cost.

### Full-HD artwork on SHIELD

The earlier single-row version of `npm run test:tv -- pages-hd` used the same 120 ms server delay and 40 ms between directional moves. The fixture serves synthetic JPEGs at 1920×1080 for backdrops, 600×900 for posters and 1024×256 for title graphics. Each pass first checks the dimensions on the visible Android image views. The title was 800×200 and the poster 320×480 on all passes. All 900 moves kept focus.

| Pass | Backdrop decoded | p95 / p99 frame time (ms) | Requests / cancelled | Final PSS (KiB) |
| --- | ---: | ---: | ---: | ---: |
| Automatic, fresh install | 1920×1080 | 10.159 / 13.223 | 153 / 0 | 197,222 |
| Low memory, cached | 1280×720 | 9.416 / 11.296 | 0 / 0 | 160,602 |
| Automatic, cached | 1920×1080 | 9.433 / 12.619 | 0 / 0 | 135,171 |

A repeat after changing how Home handles pending rows held focus for another 900 moves. The p95 frame times were 9.950, 9.085 and 9.217 ms in the same order. The fresh install made 153 requests, none cancelled. Both cached passes made zero requests.

The test checks the settled header before rapid movement. During movement, the app defers uncached backdrops and title graphics. These frame samples reflect poster browsing on one SHIELD. Slow providers, high-entropy images and lower-memory hardware still need separate checks.

### Vertical browsing and artwork reuse

On 2026-12-28 the expanded `npm run test:tv -- pages-hd` ran on one Android 11 SHIELD. Four rows served the same full-HD fixtures with a 120 ms delay. Each pass moved up or down 36 times, first at 260 ms intervals and then at 100 ms, and horizontally 300 times at 40 ms intervals. The process restarted between passes and retained its encrypted disk cache. The first and third passes used Automatic and the second used Low memory.

The baseline used app code from `5f2212a` with the same four-row traversal. Frame times come from Android’s `FrameMetrics.TOTAL_DURATION`. The slow column counts vertical frames above 16.67 ms. Requests include cancellations before a response.

| Build and pass | Vertical p95 (ms) | Slow / sampled | Horizontal p95 (ms) | Image requests / cancelled |
| --- | ---: | ---: | ---: | ---: |
| Before, fresh | 12.117 | 6 / 419 | 9.559 | 184 / 3 |
| Before, Low memory | 11.116 | 6 / 417 | 9.182 | 110 / 31 |
| Before, Automatic again | 12.812 | 9 / 428 | 9.719 | 102 / 3 |
| After, fresh | 10.120 | 4 / 410 | 9.671 | 186 / 6 |
| After, Low memory | 9.405 | 6 / 424 | 10.314 | 0 / 0 |
| After, Automatic again | 10.371 | 7 / 423 | 10.225 | 0 / 0 |

All 108 vertical and 900 horizontal moves reached their targets. The sidebar test sent Left and Right through Android’s input system at four intervals, including 50 and 80 ms reversals. The Home icon and content row kept their horizontal positions across all 193 sampled frames. Each first reveal showed all six visible posters, the title graphic and the backdrop.

| Pass | Time to Home (ms) | Back from details (ms) | Decoded backdrop |
| --- | ---: | ---: | ---: |
| Automatic, fresh | 1,688 | 107 | 1920×1080 |
| Low memory, cached | 1,184 | 367 | 1280×720 |
| Automatic, cached | 1,334 | 212 | 1920×1080 |

Time to Home starts at the Offline profile selection, includes the loading circle and fade, and excludes starting the activity. Back measures the first focused card with its bitmap, before any remaining transition finishes. The Low memory profile rebuilds Home. Automatic keeps the page when possible.

Vertical p95 improved in each pass. Horizontal p95 rose by 0.1–1.1 ms and 17 of 1,257 vertical frames still exceeded the 60 Hz budget. The main network saving came on repeat visits. In another three-pass run on the same build the two cached passes made one request between them. Image complexity, provider response times, device load and cache eviction can change these results.

A separate `npm run test:tv -- browsing` stress check used 500 items with local icons. In ten passes it kept focus for 480 moves and created 13 card views, all in the first pass. Two of 3,605 sampled frames exceeded 16.67 ms. This test isolates view reuse from network and decode costs.

### Search with a slow catalog

In three isolated SHIELD runs of `npm run test:tv -- priority`, the fixture delayed the movie response by 2,200 ms. The first series appeared 251, 229 and 378 ms after submitting Search. The movie joined the grid at 2,352, 2,380 and 2,417 ms. The focused series stayed selected. Network conditions and providers affect these timings. Each catalog advances its own cursor. A completed page is reusable when returning from details.

The same suite deliberately holds a custom movie row until episode details are open. On SHIELD the reply reached the catalog cache while the original Home card remained attached and hidden. Back restored focus on that card and displayed the new row. A separate host test checks a saved episode when every public page is empty.

## 2026-12-26 browsing, restores and sync

### Android TV

Run `npm run test:tv -- browsing standalone` with the [isolated TV setup](platforms.md#android-tv-hardware-test). A synthetic rail contains 500 items and starts at position 250. Each of ten passes moves right 24 times and back again. The first five passes wait for scrolling to settle. The remaining passes allow another move after 32 ms. The fixture uses Android directional focus search and local icons.

On the SHIELD, a rapid move during smooth scrolling previously lost focus near position 260. The revised rail kept focus across all 480 moves and created 11 cards. Two of 3,669 delivered frame samples exceeded 16.67 ms. The ten end-of-pass samples ranged from 124 to 141 MiB PSS, 9.9 to 10.8 MiB Java heap and 60 to 77 MiB native heap. The graphics counter returned zero, so graphics usage is unknown. These samples cover repeated visits to a fixed set. They do not measure unique-page growth, network artwork, video decoding or Fire TV. Loaded catalog metadata remains available for reverse navigation.

### PostgreSQL benchmarks

Run `bash infrastructure/rust-postgres.sh node tests/performance-benchmark.ts restore 100000`. Substitute `export` for streaming export or `sync` for writer edits. The final argument is the row or operation count. The Rust restore measurement covers the HTTP restore after preview, including the recovery copy. The historical buffered decoder is available only in the pinned beta 4 reference.

Local Linux x86_64, Node 24.22.1 and separate PostgreSQL 18 processes produced these single-run results. Peak RSS covers the whole Node process including app initialization and fixture export. Restore time covers archive reading, authentication, validation, the database transaction and a count check. It excludes Dashboard transfer, preview and recovery backup creation. Export timing excludes key derivation.

| Operation | Activity rows | Encoded MiB | Seconds | Peak RSS MiB |
| --- | ---: | ---: | ---: | ---: |
| Buffered restore | 10,000 | 4.6 | 2.621 | 217 |
| Staged restore | 10,000 | 4.6 | 0.642 | 223 |
| Buffered restore | 100,000 | 46.0 | 26.070 | 604 |
| Staged restore | 100,000 | 46.0 | 4.845 | 335 |
| Staged restore | 274,000 | 126.7 | 13.416 | 369 |
| Streaming export | 100,000 | 46.0 | 0.416 | 264 |

The 10,000-row run used slightly more memory with staging. At 100,000 rows, peak RSS decreased by 44% and elapsed time by 81%. The test checks existing media with matching fingerprints. Rebuilding an entire library with new IDs has a different cost. Measure external PostgreSQL, temporary storage and Node memory separately on the target NAS.

One writer sent 100,000 preference edits in 2,000 batches through the authenticated in-process handler in 24.621 seconds. The final cursor was 100,000. One writer row held sequence 2,000 and the last batch results. No legacy receipts were created. Storage grows with distinct writers and with operations from older clients. Restoring a profile invalidates its old epoch and clears both sets of receipts.

## PostgreSQL source picker and Live TV

For the Rust server and the version 4 Android picker, see [large Xtream catalogs](catalog-performance.md). The measurements include PostgreSQL CPU, cache and anonymous memory, an import through the managed Xtream adapter, first and cached episode lookups, 1–16 simultaneous viewers, changed and unchanged refreshes, migration and rollback.

### Earlier browser and library checks

Run `NUVORA_EXPLAIN=1 bash infrastructure/rust-postgres.sh node tests/browse-benchmark.ts`. It creates a synthetic authenticated profile, loads 200,000 movies followed by 50,000 channels in 100 groups and 50,000 show references, then runs `VACUUM ANALYZE`. The optional PostgreSQL auto_explain output shows scan and buffer counters. Omit `NUVORA_EXPLAIN` for timing measurements.

A local PostgreSQL 18 comparison on 2026-12-26 used the same fixture against commit `547c6d1` and the revised queries with `pg_trgm`. Timings are rounded medians of three authenticated in-process requests after one warm-up per route. They exclude network and device work.

| Request | Before | After |
| --- | ---: | ---: |
| Selective movie title and two provider tags | 100 ms | 2 ms |
| Unmatched show title and provider | 16 ms | 1 ms |
| Guide groups across playlists | 49 ms | 3 ms |
| Guide groups for one playlist | 34 ms | 3 ms |
| First ordered guide page with totals across playlists | 24 ms | 10 ms |
| First ordered guide page with totals for one playlist | 196 ms | 8 ms |
| Same playlist filtered to one group | 46 ms | 3 ms |
| Same playlist after 25,000 channels | 34 ms | 9 ms |
| First 50 live library items | 18 ms | 2 ms |

The movie lookup previously evaluated the provider tag list 199,998 times. The revised plan used bitmap index scans and visited two candidates. For the first playlist page, PostgreSQL performed 200,013 membership probes to return 12 channels and check for a next page. It now reads 13 memberships. The page statement's shared buffer hits dropped from 803,369 to 61. These are repeated block accesses, not a count of distinct pages or a measurement of resident memory.

The separate guide benchmark used 4,000 channels and 2,016,000 programmes. The grid median was 5.14 ms and p95 was 7.12 ms. A broad search crossing into the next time slot with half the channels hidden took 26 ms. An earlier run logged 1,442 ms for that request under different host load. The bounded search checks at most 4,096 channels before falling back to the full match query.

Exact totals still count qualifying memberships. Manually reordered channels, sparse favourites, short or very common search terms, and installations without trigram indexes can require more work. Index maintenance costs disk space and import time. Check [request diagnostics](deployment.md#debugging-requests-in-docker) alongside database CPU, memory, I/O and import timings on representative hardware. These local runs do not establish production resource savings.
