# PostgreSQL and large libraries

For measurements on this workstation, [start the saved library](local-library.md) with `npm run server` and run `npm test`. Report only counts, timings and status. The synthetic benchmarks below use separate databases.

To use the indexed picker, upgrade Nuvora Server and install an Android build from this checkout. Older clients can keep using the earlier API. A client using catalog version 4 can request a matching movie directly or resolve an already expanded series and episode in two match calls per playlist. Ready choices remain playable. One 45-second deadline covers the initial Android check, including queued work. Two workers rotate between playlists, taking the next edition as soon as a slot opens. Each background check has its own 45 seconds. A timeout leaves existing results playable and the other checks running. Closing the picker or choosing **Refresh** cancels its calls.

On [schema 60](#schema-60-measurements), a million synthetic Xtream titles became usable for browsing, exact source checks and playback in **7.07 seconds**. The five-second goal remains open. Broad search indexes finish in the background. Refresh starts a fresh count. Only confirmed choices appear. When a provider fails, use **Retry** beside the incomplete count.

If a movie or episode still shows **Checking…** after installing both builds, start with [one isolated check](#monitoring). The server logs identify database waits and the Android picker shows which sources could not finish. Importing a playlist is a separate operation and can keep the database busy for minutes.

## Schema 60 measurements

### Import time

Run `npm run bench:managed -- 1000000 1` on an isolated PostgreSQL 18 installation. The same local response contained 900,000 movies and 100,000 shows. The table compares medians from four completed baseline runs and five updated release runs. One baseline run was interrupted. The earlier [schema 59 series](#schema-59-measurements) was a separate benchmark.

| Measurement | Before | Updated |
| --- | ---: | ---: |
| Import to publication | 8.31 s | 7.07 s |
| Remaining background search indexing | 6.16 s | 6.20 s |
| PostgreSQL CPU to publication | 8.03 s | 8.14 s |
| Peak anonymous database memory to publication | 146 MiB | 181 MiB |
| Server high water over the run | 59,868 KiB | 58,652 KiB |
| Temporary blocks to publication | 37,987 | 37,987 |
| Persistent overhead reported by the fixture | 8.21% | 8.22% |
| Unchanged refresh | 295 ms | 284 ms |
| Movie p95, 24 samples | 2.90 ms | 2.84 ms |
| Cached episode p95, 24 samples | 5.91 ms | 5.88 ms |

Index workers now run alongside preparation of assignments and the import manifest. Publication still waits for both. Standard Xtream paths reuse the parsed origin when computing the source key. Unusual paths use the general parser. Publication took 7.00–7.61 seconds, about 15% faster at the median, with higher anonymous database memory. Container limits and worker counts stayed fixed.

With two profiles and `--changed --viewers --sustained`, 192 mixed cached checks at concurrency 16 took 14.08 ms p95 during refresh, with zero busy responses or timeouts. A separate `--home` run measured SQL at 0.261 ms p95, 32.1 shared hits per read, zero temporary blocks and HTTP at 23.79 ms p95. These runs included other workstation activity.

### Configuration recovery

Run `npm run bench:managed -- 100000 2 --recovery`, then substitute 1000000 and 2600000. A profile export, streamed upload, preview and Replace restore round-trip a favorite. Both profiles retain shared assignments and the server queues one refresh per eligible connection. The largest fixture uses four connections of 650,000 titles each. The smaller fixtures use one each.

| Titles | Export bytes | Recovery bytes | Export | Preview | Recovery + restore | PostgreSQL CPU during recovery + restore | Peak server RSS |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100,000 | 1,680 | 2,580 | 74 ms | 64 ms | 153 ms | 166 ms | 51,408 KiB |
| 1,000,000 | 1,684 | 2,580 | 74 ms | 70 ms | 160 ms | 183 ms | 63,764 KiB |
| 2,600,000 | 3,644 | 6,500 | 80 ms | 69 ms | 175 ms | 217 ms | 66,376 KiB |

Each row is a single run. RSS includes import. Total temporary blocks were 887, 37,989 and 110,672. Final database sizes were 91,403,967, 745,649,855 and 2,036,201,151 bytes. File size depends on personal changes and connections. These timings exclude background downloads. A fresh installation needs to fetch the libraries again.

### Manual refresh on the SHIELD

The updated LAN service handled 30 warm requests each for Home, movies and episodes at 6.93, 4.00 and 4.04 ms p95 respectively. The 66 picker reads recorded no interruptions, busy responses or timeouts. These API measurements cover local lookups. A full device search also contacts external providers.

On the SHIELD, open **Sources** for one movie and **Choose source** for one episode. Wait for the checks to finish before pressing the refresh control twice. All six runs showed **Incomplete** and offered **Retry**. The table gives confirmed counts only. Unavailable providers could have supplied additional matches.

| Selection | Confirmed on open and two retries | First playable choice in ms | Finished checking in seconds |
| --- | --- | --- | --- |
| Movie | 205, 205, 205 | 253, 194, 204 | 13.50, 12.49, 12.40 |
| Episode | 191, 191, 191 | 377, 242, 226 | 27.23, 23.77, 17.58 |

The first playable choice reached the UI within 500 ms each time. A changed provider response can still change the count. Isolated tests repeated three stable responses 50 times each and verified that removing an addon link reduced its count. The earlier playback sample below predates the manual refresh change.

## Live picker measurements

On 2026-12-31 the SHIELD used the saved library over the LAN. The debug APK measured from the viewer action until the main thread updated the manual picker with at least one playable choice. This excludes the next display frame and video startup. First open means the first selection of that type after launching the updated client. No app or database cache was cleared.

| SHIELD selection | First open | Two refreshes | Target |
| --- | ---: | ---: | ---: |
| Cached movie | 235 ms | 211, 201 ms | 500 ms |
| Cached episode | 407 ms | 233, 204 ms | 500 ms |

A previously unplayed episode had a choice after 201 ms in an earlier build that timed delivery to the UI. Other sources could answer while the provider worked. All checks took 21.03 s. In the earlier manual build, **Check more** changed 175 choices to 178 and 73 remaining versions to 70. Focus stayed on the button. In another run a failed batch left 187 choices available and focus intact. The selected episode played afterward. Brief movie and episode playback produced 55 and 56 new video frames respectively across two-second sampling intervals. Refresh and dismissal during checks returned control to the viewer. Automated tests also exercised the full deadline, blocked sockets and late results.

### Automatic episode checks

In a follow-up SHIELD run on the same day, the first result appeared after **404 ms**. The picker finished with 224 choices after 55.41 s. Focusing a connection with zero matches showed an empty message. Returning to **All** showed the count without a warning.

On another episode, the first playable result appeared after **251 ms**. Without further input the count grew from **131 to 187**. The search finished in **201.62 s**. A viewer could choose from the available results throughout. A long search can span several batches even though each batch has a deadline.

On the last batch-based build, an uncached selection returned its first result in **1.33 s**. The SHIELD showed 148 sources with 33 checks left, then 172 with one left. At **61.91 s**, the counter cleared and 173 sources remained. The D-pad could focus the list.

A separate read-only run measured 30 warm requests per media type at 3.66 ms p95 for movies and 3.57 ms p95 for episodes. Database size and persistent media counts were unchanged across those reads.

### Provider and database measurements

The [live command](local-library.md#source-picker-checks) uses the local API. During the comparison the library had 1,081,402 movie memberships and four assigned playlists. Before deployment, a sequential replay expanded five versions, then returned four matches after **4,573 ms**. Provider work totaled 4,342 ms. The new flow checked three uncached versions from a ten-version series. The first new episode arrived after **719 ms** and **1,131 ms** in two separate batches, below the three-second target. Both published three versions. These measurements start after identifying candidates. The samples used different uncached versions to preserve the library. Provider conditions vary, so they do not establish a fixed speedup.

| Local API measurement | Before | Updated server |
| --- | ---: | ---: |
| Warm movie match p95, 30 requests | 3.95 ms | 4.98 ms |
| Warm episode match p95, 30 requests | 3.72 ms | 4.80 ms |
| Interactive pool wait, cumulative | 5 ms | 5 ms |
| Provider work, cumulative | 4,342 ms | 3,991 ms |
| Interactive database time, cumulative | 839 ms | 318 ms |
| Match SQL, cumulative | Unavailable | 180 ms |
| Episode publication including reconciliation | Unavailable | 54 ms |
| Reconciliation within publication | Unavailable | 4 ms |

The totals include sampling and browse requests. Concurrent waits overlap. In a separate **20.22 s** normal refresh, 192 movie matches took **4.84 ms median and 6.43 ms p95**, below the 15 ms target. Simultaneous track reads shared one provider request per pair. Movie and episode inspection left physical media at 240,535 and pins at one.

Read-only plan probes showed a first series page visiting 233,057 headers across partitions. Selecting the authorized generation before sorting, allowing for shadowed references and disabling JIT inside interactive transactions reduced execution from 364 to 45 ms on the same data. Skipping runs without playable episodes reduced an episode versions query from 89 to 1.5 ms. These are SQL timings, separate from HTTP response times. No index, schema or container resource limit changed.

| PostgreSQL sample | CPU seconds | Anonymous MiB | File cache MiB | Temp writes MiB | Database MiB |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sequential baseline | 7.75 | 54.9 → 107.7 | 2,813.3 → 2,814.5 | 262.9 | 2,253.61 → 2,254.13 |
| Three uncached versions, final build | 3.71 | 160.3 → 165.5 | 271.6 → 302.0 | 87.6 | 2,254.79 → 2,254.89 |
| Track inspection | 1.51 | 137.9 → 158.5 | 268.9 → 298.0 | 0 | 2,254.76 → 2,254.76 |
| Normal refresh and reads | 16.47 | 24.3 → 63.1 | 149.0 → 183.1 | 701.1 | 2,254.14 → 2,254.15 |

Both memory pressure stall totals stayed flat within each sample. The container restarted between builds, so file cache residency differs. These are container and database totals, including background activity. Temporary writes also occurred outside the timed checks. Attribution of the refresh writes remains open. The database grew from 2,363,086,527 bytes before the sequential replay to 2,364,438,207 after TV verification, **0.057%** against the 10% budget. The earlier addition of a separate library assignment is excluded. These short checks do not establish long-term growth, phone or tablet performance.

## Automatic library upgrades

Schema 59 enables shared managed catalogs and private M3U storage automatically. No environment switch is required. A new server **version** takes one inventory of assigned managed and proxied libraries on first startup. The worker contacts those providers in the background even when scheduled refresh is off. Prepare for that network traffic before upgrading. Direct connections stay on the device. New connections added later follow their normal import and scheduling rules. Rebuilding an image with the same package version does not start another upgrade.

**Before updating**, verify a backup and keep the same media key. Reserve temporary space for the old and new copies, encrypted downloads, comparisons, index builds and WAL. Run a single Nuvora Server against the installation. The API can serve requests during the download and index build. The last committed data remains readable during preparation. Publication still needs locks, and the first full refresh can be substantially slower than later changes.

**Track progress** under **Overview → Library upgrade**. Successful jobs stay complete on restart. When an older managed library moves to shared storage, Nuvora fetches fresh data, validates it and replaces all eligible assignments together. A failed download, malformed feed or revoked assignment leaves the previous catalog intact. An interrupted build starts over. Once the switch commits, retired rows disappear from library reads, counts and backups. A worker removes them in transactions of up to 4,096 entries and pauses under load. Cleanup resumes on restart without fetching that library again. PostgreSQL can reuse freed space internally even if the volume stays the same size.

**What stays** includes playlists, permissions, enabled groups, settings, favorites, progress and playback reservations. The server only looks up previous stream addresses when they carry activity, an active stream or a shared reference. If an active item would disappear, the replacement waits for a retry. Untouched videos can receive new IDs. You may need to redo manual matches saved only on a device. Libraries already in shared storage keep their normal incremental refresh path.

**Retries** run after 5, 30 and 120 minutes, checking once a minute when idle. Use **Refresh now** to retry a repaired connection. A manual refresh during an update waits for the current job. Normal schedules stay configured.

**Storage and isolation** apply per connection. Profiles retain separate IDs, grants, enabled categories, progress and favorites. New grants can reuse a current video-only feed. Live and radio channels keep their physical guide keys. Videos listed in several categories keep one slot and the extra memberships. Cross-section duplicates, duplicate series references and highly concentrated keys retain the original publisher. Named personal video uploads of at least 5,000 entries can use private catalogs. Older eligible named playlists convert from encrypted local data. Quick imports, mixed personal lineups, overlapping addresses and append operations can still require individual media rows.

**Refresh work** depends on what the provider sends. A strong validator can avoid a list download. Otherwise the server must read the complete response. It requests gzip for provider playlist and Xtream title downloads and checks limits on the decoded data. A provider can still return an uncompressed response. Xtream validates the account, categories and formats and compares blocks of up to 256 rows. It verifies the digest of the exact bytes, including the final delimiter, before skipping decoding. An older comparison without byte lengths needs one normal scan of the next full response. It parses changed blocks and checks their ordered identities and groups before updating comparison buckets. A structural change, invalid comparison data or more than 16 changed blocks can require a full parse. Within that refresh the server can replay encrypted sections already received with HTTP 200. Sections skipped with HTTP 304 or affected by changed dependencies can still need a download. Repeated videos require a complete comparison. A successful refresh expires undated expanded series for revalidation when next opened. Unchanged managed XMLTV skips database staging when the lineup and guide settings still match.

Jellyfin, Emby and Plex request up to 1,000 entries per page, with at most two reads at once. Short pages and recoverable failures reduce the request size or concurrency. A first private M3U upload pipelines parsing with one pending encrypted binary write. The server still validates every upload. A replacement with at most eight changed frames can reuse matching identities and groups. Quick uploads commit the first 250 rows and can grow to 1,000 when there is spare capacity. Large initial imports can overlap encrypted staging and binary COPY with the download. Two index builds can run together on a private table when capacity allows. They split the PostgreSQL maintenance memory budget and disable nested workers. New builds fall back to a single worker under pressure. Docker settings are unchanged.

**Search after publication.** Large new partitions publish with their browsing, exact lookup and playback indexes. A full-text index and, where available, a trigram index build one at a time in the background. Common searches can return a complete page immediately. When a page cannot be proven complete, Android shows **Search indexing** and retries every two seconds until the query changes, the screen closes or results are ready. Older clients may show a temporary error. See **Overview** for catalogs still indexing and failed build attempts. Failed builds retry with backoff and pending work survives restart.

**Sharing downloads.** Simultaneous managed refreshes for Xtream, M3U, Jellyfin, Emby and Plex can read the same provider response when credentials, provider options, requested content, network policy and comparison state match. They still publish separate catalogs and check their own permissions. A later refresh performs a fresh check.

**Personal replacements.** Connected Android compares complete files against the encrypted block record from an eligible video-only upload. It still reads the entire file or provider response. Allow 1 GiB of free device cache space to enable encrypted replay. At most eight changed blocks and 1 MiB of source bytes use the shorter path. New URLs, layout changes, missing comparison data, older servers or insufficient cache space can require a full upload. Append, Quick and mixed live lineups use the regular path.

**Database rollback** requires the original media key. Stop Nuvora Server and follow the [offline downgrade procedure](rust-migration.md#rollout-and-rollback). Use `rollback-episodes` for schema 64, `rollback-lookup` for schema 63, `rollback-indexes` for schema 62, `rollback-schedule` for schema 61, `rollback-progress` for schema 60, `rollback-recovery` for schema 59, `rollback-search` for schema 58, `rollback-keys` for schema 57, `rollback-rebuild` for schema 56, `rollback-upgrade` for schema 55 or `rollback-storage` for schema 54. Starting a schema 65 server on the older database upgrades it again.

### Schema 64 shared title lookup

On a synthetic million-title catalog assigned to five profiles, saving a title could scan 900,000 rows while the background search index waited for old snapshots. Under sustained use this exceeded the index build lock timeout. Migration 64 resolves the requesting profile’s range before looking up the generation and slot. It retains the public ID and permission checks. On the same fixture the lookup fell from 8,489.6 ms to 0.45 ms and from 27,042,610 buffer accesses to 25. This measures one database query, excluding provider and playback time. The sustained and conversion runs completed with no index failures.

### Schema 59 measurements

These are Linux amd64 release builds on the same development machine with synthetic sources and disposable PostgreSQL 18 containers. Docker limits were unchanged. Each row shows medians from three fresh million-title databases. The first column ends at the successful publication response. The next measures the remaining wait for broad search indexes, starting after the initial checks. Indexing can already have started at that point.

| One million titles | Usable | Remaining index wait | Identical refresh | One movie changed |
| --- | ---: | ---: | ---: | ---: |
| Xtream with 900,000 movies and 100,000 series, no validators | 7.81 s | 6.12 s | 292 ms | 279 ms |
| Managed M3U with strong ETag | 5.96 s | 7.09 s | 30 ms | 2.42 s |
| Personal M3U with block comparison | 7.50 s | 7.08 s | 15 ms | 60 ms |

**Time to playback.** A fresh schema 58 control took 11.26 seconds, including 6.06 seconds of synchronous indexing. The new Xtream median was 31% faster to publication. Preparing common exact keys in Rust, collecting totals during COPY and keeping GIN work off the publication path reduced the foreground index phase to 3.31 seconds. The first three runs with the final worker budget ranged from 7.76 to 7.88 seconds. The five-second target remains open. A separate check played a movie and an expanded episode before indexing finished.

**PostgreSQL work.** The control used 13.23 CPU-seconds through publication with all indexes. The new Xtream fixture used 7.59 CPU-seconds through publication and another 6.21 during the measured background wait. Total work through broad search readiness can increase. Managed and personal M3U used 5.99 and 5.90 CPU-seconds to publish and 7.14 and 7.15 during their respective waits. A full unchanged Xtream refresh used 13 ms of database CPU. With the same 100 MB of JSON already prepared the median unchanged refresh took 105 ms elapsed. Real provider response times and bandwidth will vary.

**Memory and storage.** Across the three Xtream trials the container peaked at 1,644 MiB through publication and 2,041 MiB including background indexing. Separate peaks were 1,840 MiB file memory and 166 MiB anonymous memory. The kernel includes shared memory in the file counter. These runs recorded no full memory pressure or OOM kills. After indexing and one movie change the database used about 804 MB compared with 777 MB in the control, an increase of 3.4%. Refresh and comparison records represented at most 8.69% of the other database bytes across the one- and five-profile imports. The 10% budget applies to persistent records. Allow additional space for WAL, private builds, scratch files and old rows.

**Interactive use.** Median p95 for one profile was 2.31 ms for a movie and 5.26 ms for a cached episode. With 16 simulated viewers during repeated refreshes, mixed p95 ranged from 11.68 to 12.19 ms. A separate five-profile run took 8.93 seconds to publish. Its 1,392 checks of an existing library during import took 7.93 ms p95. The 256 mixed checks during subsequent changes took 15.95 ms p95, above the 15 ms goal. That run overlapped other local verification. No source check timed out or returned busy.

**Personal M3U.** The replacement times cover two local API requests with preselected changes. They exclude reading, hashing and encrypting the file on an Android device. An unchanged replacement omitted 87,777,788 raw input bytes. One movie edit omitted 87,693,984 bytes. The client still sends comparison requests and base64 for any changed blocks. Previous clients can continue sending full uploads.

**Android.** The HTTPS JVM fixture refreshed 100,000 live channels in 7.72 seconds. A mid-refresh favorite and stream check took 21 ms. Importing 500,000 movies through Android and the debug server took 44.98 seconds. The first broad search retried once and returned in 2.04 seconds. For a separate 5,000-title M3U, the client used block comparisons for an unchanged file, a title edit and an address edit. Only the address edit triggered a full upload. These tests used synthetic data and a JVM, with other verification running on the same host.

**Upgrade and recovery.** With scheduled refresh off, 100,000 titles per profile and concurrent local tests, one legacy profile switched in 2.12 seconds and five switched in 3.83 seconds. They had 89,999 and 449,999 retired entries respectively. Subsequent cleanup took 5.03 and 13.77 seconds. Cold 16-viewer picker checks while deletion was pending reached 17.84 and 17.10 ms p95. These are single runs. Restart recovered interrupted work and preserved the pinned favorite. At 10,000 titles the archive round trip passed. With 100,000 titles and a second profile assignment, export and preview worked but restore returned HTTP 413 when creating the recovery copy. This was the previous 128 MiB archive limit. The [larger recovery runs](#stabilization-measurements) below passed with the [new limit](backups.md). Use a PostgreSQL backup and preserve the installation key for large deployments. The [million-title legacy upgrade figures](#upgrading-existing-libraries) below were measured on schema 58.

### Schema 58 measurements

These tests used a local Linux amd64 release build, generated libraries and PostgreSQL 18 in disposable containers with default resource settings. Each row in the first table uses medians from three new databases. The [prior measurements](#schema-57-measurements) came from the same host in a separate session. These timings include client and provider work.

| One million titles | Schema 57 first import | Schema 58 first import | Identical refresh | One movie changed |
| --- | ---: | ---: | ---: | ---: |
| Xtream, 900,000 movies and 100,000 series, no validator | 17.12 s | 12.79 s | 285 ms | 270 ms |
| Managed M3U with a strong ETag | 14.29 s | 11.43 s | 24 ms | 2.43 s |
| Personal M3U upload | 15.27 s | 12.35 s | 2.29 s | 2.40 s |

**Where time went.** Initial Xtream publication took 12.74–12.84 s. With bytewise comparison of normalized keys, the median time building and attaching indexes fell from 9.26 s to 7.07 s. PostgreSQL used 17.88 CPU-seconds, down from 20.10. The median unchanged refresh used 12.11 ms of PostgreSQL CPU. A series timestamp edit took 258 ms elapsed and 20.54 ms of PostgreSQL CPU. A movie edit used 25.10 ms of PostgreSQL CPU. Median results met the 15 s import, 18 CPU-second, 300 ms unchanged and 350 ms movie edit targets. The slowest unchanged response took 303 ms.

**Provider costs.** The normal fixture generates JSON on each request. With exactly the same 100,265,573 bytes of movie and series lists served from prepared files, the median identical refresh took 91 ms. Each trial timed three complete downloads. Generating the JSON by itself took a median 211 ms. These operations can overlap. A real service can be slower, especially when a full download is required. Keeping byte lengths in the encrypted validator allows the server to check a whole block with a single digest before decoding any titles.

**M3U.** Both median initial imports met their targets of 14 s for managed and 18 s for personal libraries. Managed M3U can avoid a download with a valid ETag. A personal upload still has to send, validate and stage every frame before the server knows which playlist will use it. With encrypted binary frames the unchanged personal upload took 728 ms of PostgreSQL CPU. The largest measured persistent comparison and validator overhead for the three workloads was 8.07% of the other database bytes, within the 10% budget. That ratio excludes temporary files, WAL and old copies waiting for cleanup.

**Interactive checks.** Each trial measured 24 movie and 24 cached episode lookups. Median p95 values were 2.67 and 5.39 ms. During nine consecutive movie edits, 16 simulated viewers made 144–160 mixed checks per run. The three p95 results were 10.67, 13.70 and 10.08 ms, all below 15 ms. The server recorded zero busy responses, timeouts or interruptions. The test uses prepared responses during concurrent requests so synchronous provider JSON generation cannot delay the timing client.

**Memory and disk.** Across these initial Xtream imports, peak container memory reached 3,277 MiB, including 3,121 MiB file memory. Anonymous memory peaked at 160 MiB. No memory pressure or OOM kills were recorded during those imports. File memory includes shared memory. Pressure was higher during the [five-profile cleanup](#upgrading-existing-libraries). Docker limits did not change.

#### Upgrading existing libraries

The test first expanded a shared catalog offline into the older per-profile layout. It disabled scheduled refresh, restarted the server and timed the automatic provider refresh through publication. The database byte counts come from `pg_database_size` at the indicated checkpoints and exclude WAL. They do not measure peak space during the rebuild. The cleanup timer and statement WAL counters start after checking the replacement.

| One million titles per profile | One profile | Five profiles |
| --- | ---: | ---: |
| Restart through publication | 21.03 s | 46.98 s |
| Old movie memberships queued at publication | 899,999 | 4,499,999 |
| Subsequent cleanup | 41.18 s | 169.08 s |
| PostgreSQL CPU during cleanup | 30.28 s | 163.61 s |
| Database before restart | 1.17 GB | 5.07 GB |
| Database at publication | 1.90 GB | 5.88 GB |
| Database after cleanup | 1.90 GB | 5.88 GB |
| Statement WAL during measured cleanup | 649 MB | 3.04 GB |

These were individual development runs with overlapping verification. The saved movie kept its ID, only one address needed matching, and restart did not re-fetch the completed job. Cleanup wrote no temporary blocks in the measured intervals. During the larger cleanup the container peaked at 7,143 MiB, with separate peaks of 6,808 MiB file memory and 234 MiB anonymous memory. Full pressure accumulated for 214 ms. There were no OOM kills. Plan for both copies, index construction, scratch space and WAL even with automatic background reclamation. PostgreSQL can reuse the freed space without shrinking the volume.

**Search during cleanup.** The first five-profile rehearsal exposed a 5.16 s scoped search for “Movie”. A query plan showed 810,000 matches in the shared branch alone. The revised query starts physical managed movie lookups from pins and tries up to 1,024 ordered shared rows before a complete text search. With one million titles and 899,999 queued memberships in the one-profile rehearsal, the first common page took 14.2 ms and the saved favorite took 36.5 ms. These are different fixtures. The cold burst of 96 direct match requests at 16-way concurrency took 31.86 ms p95 in that run. Global searches can also seek between retired ranges. If the remaining physical library exceeds the bounded probe, the full index handles it. With two 100,000-title profiles and 179,999 memberships queued, the final global search returned the same IDs in 23.17 ms and the retained favorite in 20.46 ms. This test also verified the saved favorite after cleanup. A separate 300,000-entry test across three playlists started 2,048 movies from the end. Over 24 requests per term, “Movie” and “Star” took 4.76 and 5.16 ms p95 respectively with no temporary block writes.

**Five profiles during regular imports.** Two trials with one million titles each and 16 viewers took 15.08–15.29 s to publish a new library, including the assignment of five separate ID ranges. While importing, 2,320 and 2,368 checks of an existing playlist took 5.82 and 5.67 ms p95. During nine consecutive movie changes, 272 and 256 mixed checks of the managed library took 10.35 and 10.46 ms p95. Neither trial recorded a busy response, timeout or interrupted read. Under overlapping workloads a full unchanged response took 310 ms and one movie edit took 361 ms in one run. Budget for slower responses during contention.

**Other imports and clients.** The 100,000-item Jellyfin fixture took 2.30 s to import, 0.894 s for an identical refresh and 0.941 s for one edit. Jellyfin, Plex and Emby simulated failures, short pages, throttling and changes of 1% and 20%. Separate 100,000-item runs during other checks took 10.74 s for duplicate-heavy M3U, 10.13 s for a mostly live lineup and 6.71 s for Quick import. These paths can still require physical per-profile records. The connected Android HTTPS JVM test refreshed 100,000 live channels in 7.00 s and imported 500,000 movies in 45.58 s. A mid-refresh favorite and stream check took 22 ms. No real subscriptions or physical client devices were used.

### Schema 57 measurements

These are local Linux amd64 release builds with PostgreSQL 18 in disposable containers. The table shows median elapsed seconds across three fresh databases for each generated workload. Some runs overlapped other local verification. Provider latency, storage, installed indexes and hardware can change the results. The baseline is the [previous build](#schema-56-measurements).

| Workload | Previous first import | New first import | Identical refresh | One movie changed |
| --- | ---: | ---: | ---: | ---: |
| Xtream without validators, 900,000 movies and 100,000 series | 21.44 | 17.12 | 0.307 | 0.309 |
| Managed M3U, 1,000,000 videos with strong ETag | 18.16 | 14.29 | 0.033 | 2.50 |
| Personal M3U, 1,000,000 videos | 23.60 | 15.27 | 2.74 | 2.66 |
| Jellyfin, 100,000 videos with 10 ms delay per page | 2.80 | 2.45 | 0.882 | 0.910 |

**Database work.** Fresh Xtream imports took 15.15–17.83 seconds. Index building and attachment took a median 9.26 seconds. The largest individual costs were the movie identity, full-text and trigram indexes. Median PostgreSQL CPU fell from 23.65 to 20.10 CPU-seconds. The unchanged refresh and the movie edit used 12.25 and 25.70 **milliseconds** of PostgreSQL CPU respectively. A series timestamp edit took 0.320 seconds elapsed. The 15-second fresh Xtream target, 18 CPU-second budget, 14-second managed M3U target and 300 ms unchanged Xtream target remain open. The personal M3U import and movie edit met their 18-second and 350 ms targets.

**Memory and disk.** Across the three initial Xtream runs, the largest sampled PostgreSQL container peak was 3,288 MiB, including 3,131 MiB file memory. Anonymous memory peaked at 155 MiB across runs. File memory includes shared memory. The peaks can occur at different times. Memory pressure was at most 1.21 ms during these imports and there were no OOM kills. Docker limits were unchanged. The largest measured comparison and validator overhead in the table was 8.07% of other persistent database bytes. The 10% budget excludes temporary files, WAL and copies awaiting deletion.

**Rebuilding older managed libraries.** Each test below expanded a shared catalog offline first, disabled scheduled refresh, then restarted the new server. The publication timer ends when the automatic job reports success. Cleanup was measured separately after checking the new library. These are individual rehearsals. The older one-million-entry conversion took 76.70 seconds before publication.

| Titles per profile | Profiles | Usable after restart | Old memberships queued | Subsequent cleanup |
| ---: | ---: | ---: | ---: | ---: |
| 100,000 | 2 | 5.38 s | 179,999 | 10.66 s |
| 100,000 | 5 | 6.84 s | 449,999 | 20.00 s |
| 1,000,000 | 1 | 25.69 s | 899,999 | 40.48 s |

The million-entry run met the 30-second publication target. The one saved movie kept its ID. Only its old address needed matching. Background cleanup used 30.64 PostgreSQL CPU-seconds and generated about 526 MB of WAL measured by statement statistics. It wrote no temporary blocks during that interval. See the [subsequent five-profile rehearsal](#upgrading-existing-libraries) for the multi-profile disk and timing measurements.

**Viewing during imports.** Across three single-profile runs, 16 viewers made 384–480 mixed checks per run during nine consecutive movie edits. The median of the three p95 values was 12.72 ms, with a range of 11.45–17.53 ms. One run exceeded the 15 ms target. With five profiles and a million entries, 16 viewers made 2,768 checks against an existing playlist at 7.53 ms p95 during a fresh import. They made 496 checks at 12.27 ms p95 during refresh. These runs recorded zero busy responses, timeouts or interrupted reads. With 179,999 old memberships queued, 96 direct movie and episode match requests took 13.31 ms p95. A separate 2.6-million-entry fixture across three playlists checked deep pages starting 2,048 movies from the end. The Movie and Star queries took 4.63 and 5.43 ms p95 respectively over 24 requests each and wrote no temporary blocks.

**Provider and client checks.** In one 10,000-entry gzip fixture, 57,658 response bytes decoded to 962,751 bytes. Repeated tests with and without strong validators exercised a structural change without downloading the same 200 response twice. Truncated gzip, failed downloads and a missing active stream left the previous library usable. In separate 100,000-entry runs, a duplicate-heavy M3U import took 6.34 seconds, a mostly live lineup took 9.97 seconds and a Quick import took 5.95 seconds. The Android HTTPS JVM fixture refreshed 100,000 live channels in 7.82 seconds. A favorite and stream request during refresh took 29 ms. The connected upload of 500,000 movies took 50.73 seconds including debug client work. Physical devices and live provider accounts remain unverified.

### Schema 56 measurements

These measurements use a Linux amd64 release build and PostgreSQL 18 in disposable local containers. The table shows median seconds across three fresh databases per workload during development. Other local verification work overlapped some runs. Treat these as estimates for generated data. They exclude device rendering and real provider latency.

| Workload | First import | Identical refresh | One movie changed |
| --- | ---: | ---: | ---: |
| Xtream without validators, 900,000 movies and 100,000 shows | 21.44 | 0.317 | 0.381 |
| Managed M3U, 1,000,000 videos, strong ETag | 18.16 | 0.034 | 2.68 |
| Personal M3U, 1,000,000 videos | 23.60 | 3.01 | 2.94 |
| Jellyfin, 100,000 videos with 10 ms delay per page | 2.80 | 0.914 | 0.941 |

The first Xtream import ranged from 19.35 to 30.93 seconds. The median missed the 20-second target. PostgreSQL used a median 23.65 CPU-seconds on that first import, up from 20.07 in the earlier single run. With an unchanged feed it used 14.57 **milliseconds** of CPU, and with a movie edit 54.97 ms. These refresh measurements predate the final change that avoids rewriting identical encrypted validators. A series timestamp edit took 0.344 seconds. Comparison records and encrypted validators used at most 8.09% of other persistent database bytes in the table. This budget excludes temporary files, WAL and the old copy retained during conversion.

The largest sampled PostgreSQL memory peak during the three initial Xtream imports was 3,138 MiB, including 2,982 MiB file memory. Peak anonymous memory across the runs was 124 MiB. File memory includes shared memory. Separate peaks need not add up. There were zero OOM kills and at most 0.02 ms of measured memory pressure during those imports.

Movie and cached episode checks took 4.17 and 7.47 ms p95 respectively, using the median of three runs. With 16 concurrent viewers during one short refresh, p95 ranged from 13.51 to 20.00 ms. After sharing simultaneous cached episode reads, a five-profile run with nine consecutive movie edits served 640 checks at **14.82 ms p95**. No busy responses, timeouts or interrupted database calls were recorded. A single run cannot guarantee the 15 ms target on other hardware.

With 100,000 M3U videos and 20,000 additional category memberships, the first import took 7.25 seconds and one edit took 0.39 seconds. An earlier implementation took 69.74 and 73.23 seconds because it repeatedly checked unchanged categories. A separate mixed lineup of 99,999 live channels and one movie took 10.05 seconds initially and 0.43 seconds for a single change. Quick import of 100,000 entries took 6.25 seconds. The Android HTTPS fixture with 100,000 channels and 500,000 films completed a connected live refresh in 9.30 seconds. A favorite and stream request during refresh took 22 ms. The connected movie upload took 69.00 seconds in this debug fixture, including client work.

Converting an existing one-profile Xtream library with 900,000 movies and 100,000 shows took **76.70 seconds** from restart through publication in one run. PostgreSQL spent 1.91 seconds reading the 900,000 movie identities in 220 batches. The test kept scheduled refresh disabled, verified a favorite's ID and checked restart and interrupted job recovery. Separate conversions of 100,000 entries took 7.83 seconds for one profile, 11.86 seconds for two and 26.07 seconds for five. A first conversion also retires old rows, which can delay concurrent writes. We have not timed conversion of a million entries across several existing profiles.

A separate search fixture kept 2.6 million entries across three playlists in the older per-profile tables. One playlist had independent search text and two shared the media text index. With 16 viewers, a movie check took 3.93 ms p95 and a cached episode check across all three playlists took 13.08 ms p95 for all nine HTTP calls. Eight first-page search cases covered common, rare and missing terms with and without the movie filter. The slowest p95 was 6.10 ms for the rare movie. Each case used 24 requests, averaged at most 221 PostgreSQL shared buffer accesses per request and wrote zero temporary blocks.

### Schema 58 checks

Run these locally on generated data. Each command creates a disposable PostgreSQL database. The `--convert` fixture prepares a previous layout using offline expansion, then measures restart through automatic publication. Add `--cleanup` to measure subsequent physical deletion and check that the picker can read the replacement. Use `--prepared` with `--changed --viewers` and no validators to time three identical full responses separately and record JSON generation alone. The viewer test serves prebuilt fixture files during concurrent checks to avoid delaying HTTP clients with JSON generation on the same event loop.

```sh
npm run bench:managed -- 10000 2 --share
npm run bench:managed -- 100000 1 --changed --restart-index
npm run bench:managed -- 1000000 1 --during-index
npm run bench:imports -- 10000 jellyfin --share
npm run bench:imports -- 10000 personal --exercise --delta
npm run bench:imports -- 1000000 personal --delta
npm run bench:managed -- 10000 2 --changed --verify --validators --gzip
npm run bench:managed -- 10000 2 --changed --verify --gzip
npm run bench:managed -- 100000 2 --convert --cleanup
npm run bench:managed -- 100000 5 --convert --cleanup
npm run bench:managed -- 1000000 1 --changed --viewers --sustained --prepared
npm run bench:managed -- 1000000 5 --changed --viewers --during-import
npm run bench:managed -- 1000000 5 --changed --viewers --sustained
npm run bench:managed -- 1000000 1 --convert --cleanup
npm run bench:managed -- 1000000 5 --convert --cleanup
npm run bench:catalog -- 300000 3 --mixed-search
npm run bench:catalog -- 2600000 3 --mixed-search
npm run bench:xtream
npm run bench:imports -- 1000000 personal
npm run bench:imports -- 10000 personal --exercise
npm run bench:imports -- 1000000 m3u
npm run bench:imports -- 100000 m3u --duplicates
npm run bench:imports -- 100000 m3u --live
npm run bench:imports -- 100000 quick
npm run bench:imports -- 100000 jellyfin --exercise
```

## Shared catalogs on schema 55

These results describe the previous experimental release. Schema 56 supersedes its rollout procedure.

To compare the original three storage strategies in isolation, run the following commands on generated data.

```sh
npm run bench:storage -- legacy 1000000
npm run bench:storage -- typed 1000000
npm run bench:storage -- copy 1000000
```

### Synthetic results

Linux amd64, PostgreSQL 18.7, pg_trgm, local Podman, default database settings and no container limits. These are individual release-build runs on generated data during development. Some fixtures predate the final index and record-size adjustments. Schema 54 Xtream comparisons below use the earlier three-run medians. Provider latency, storage and ongoing maintenance can all change these times.

| Workload | Schema 54 | Schema 55 opt-in |
| --- | ---: | ---: |
| 900,000 Xtream movies and 100,000 shows, one profile | 62.64 s | 23.34 s |
| PostgreSQL CPU for that import | 57.17 s | 20.07 s |
| Database bytes after that import | 1,186,207,423 | 773,314,239 |
| Five profiles, same feed, 16 concurrent viewers | — | 23.95 s |
| Grant another profile access to that feed | — | 247 ms |
| Unchanged Xtream, strong validators on both lists | — | 11 ms |
| Unchanged Xtream, no validators, five profiles | — | 2.83 s |
| One movie edit, five profiles | — | 3.02 s |
| Managed M3U, one million entries, initial / identical / one edit | 80.45 s / 30 ms / 2.62 s | 21.61 s / 13 ms / 2.51 s |
| Named M3U, one million entries, initial / identical / one edit | 105.10 s / 26.71 s / 67.06 s | 76.08 s / 3.22 s / 5.11 s |
| Jellyfin, 100,000 entries, initial / identical / one edit | — | 3.52 s / 1.39 s / 1.44 s |

The isolated storage comparison used three fresh databases per strategy and excluded provider parsing. Median publication took 58.31 s with the original schema 54 layout, 32.46 s with typed writes into compact tables and 12.86 s with binary COPY followed by index construction. That justified testing the new layout in the server. The production path also verifies provider input and constructs profile assignments. Its one-profile million-title run spent 15.18 s building indexes, wrote 682.6 MB of WAL and peaked at 3,070 MiB in the PostgreSQL container, including 2,974 MiB of file memory and 104 MiB anonymous. No OOM kills were observed. File memory includes shared memory. These independently sampled peaks need not add up.

At one million titles, movie and cached episode p95 were 2.74 and 5.86 ms. During the five-profile initial import, 16 viewers made 3,696 checks against an existing playlist at 4.69 ms p95. During a refresh, 432 concurrent checks on the managed catalog took 11.11 ms p95. Both tests share concurrent identical requests and exclude device rendering. The comparison records consumed 7.50% of other persistent data for five profiles. Managed M3U initially exceeded the 10% budget at 10.62%. The revised 48-byte records brought it to 8.08%. The named M3U and Jellyfin timings were measured before this last record-size adjustment.

On a separate 900,000-entry search fixture across three playlists, the movie filter took 5.87 ms p95 for a rare title, 3.74 ms for “Star”, 2.50 ms for “Movie” and 4.46 ms for a miss. Each case used 24 HTTP requests. None wrote temporary blocks. The server tries the first 1,024 ordered memberships and uses those results only if they fill a complete page including its next-page marker. Otherwise the full text indexes supply the results. Reproduce with `npm run bench:catalog -- 900000 3 --mixed-search`.

The earlier release needed a full comparison on changed Xtream lists and staged all XMLTV rows. Its 10,000-title conversion with three assignments took 3.98 seconds. The schema 56 worker allows ten minutes for a provider download and can finish local publication independently.

The administrator overview reports `compactAssignments` and `libraryImports.compactEnabled`. Import counters include `catalogBuildMs`, `indexMs`, `cleanupMs`, `generations` and `sharedAssignments`. Use differences between snapshots. Encoding, building and indexing can occur within publication, so avoid adding the times together.

## Library imports on schema 54

The server reads and validates a managed catalog once per connection. Each assigned profile keeps its own media, visibility, activity and comparison records. A new managed playlist can publish unique entries without staging. After comparison, a small change replays only the encrypted blocks containing the changed identities. Xtream still requires the full provider download. Managed M3U can skip it when a strong ETag is available.

### Million-title Xtream comparison

The release benchmarks used PostgreSQL 18.7 in disposable local Podman containers, default database settings, no container limits and generated catalogs. The [Xtream fixture](../tests/managed-benchmark.ts) served 900,000 movies and 100,000 shows to one profile. The table compares medians from three runs of `98df99a` and three runs of the new server. Each run used a fresh database. The CPU columns include background work in the PostgreSQL container.

| Operation | Elapsed 53 → 54 | PostgreSQL CPU 53 → 54 |
| --- | ---: | ---: |
| Initial import | 79.21 s → 62.64 s | 69.04 s → 57.17 s |
| Identical feed | 3.90 s → 2.78 s | 25.79 ms → 22.41 ms |
| One series timestamp changed | 4.32 s → 2.81 s | 32.84 ms → 31.68 ms |
| One movie renamed | 5.34 s → 2.84 s | 562.08 ms → 30.46 ms |

The three new imports took 64.22, 62.64 and 61.90 seconds. Elapsed time fell 21% and database CPU fell 17%. All three met the 65-second elapsed goal. The 50-second stretch goal and 55 CPU-second target remain open. The median publication phase alone took 55.86 seconds. No temporary blocks were written during the measured imports or edits. Each edit staged one row. None of these single-title edits overlapped a sampled autovacuum worker.

Median database size immediately after import fell from 1,240,176,319 to 1,186,207,423 bytes, down 4.35%. Comparison and expiry records including indexes used 6.34% of the other persistent data, within the 10% budget.

A 100,000-title run with two profiles staged one row per profile for each single-title edit. Its comparison data took 6.45% of the remaining persistent database. On 900,000 entries a changed series took 2.97 s and a movie edit took 2.91 s. Both used about 27 ms of PostgreSQL CPU.

### Responsiveness and memory

- During a separate million-title initial import, 16 simulated viewers sent 13,072 single-request movie and episode matches against two existing entries. The p95 was **24.94 ms** and the maximum was 79.79 ms. The test recorded zero busy responses, timeouts or interruptions. It measures the authenticated HTTP picker lookup. Opening a show that needs an upstream episode fetch adds provider time and can also wait for a publication lock.
- On 2.6 million entries across three playlists, 16 viewers checking a cached episode across all three took **24.42 ms p95**. This covers nine calls per viewer. One playlist used independent text and two used the canonical media index. Broad playlist searches for “Star” and “Movie” took 3.90 and 2.53 ms p95 respectively. A search for a missing term took 2.20 ms. A rare “Aurora” search with a movie filter reached 85.27 ms p95. A separate query plan probe showed PostgreSQL combining a three-hit text lookup with an index scan over 100,000 IDs. Rare scoped searches still need work.
- Disk contention matters. In a separate group of three million-title runs sharing the host with other large test databases, median first import rose to 89.37 s. The slowest run of concurrent checks during a refresh reached 77.49 ms p95. Independent server processes do not share the in-process writer queue.
- Three repeated movie edits and three series edits staged one row each. A worker sampled in PostgreSQL activity overlapped changes costing 816–1,007 ms of container CPU. The last two edits, with no worker sampled, cost 19.65 and 22.23 ms of CPU and 10 and 12 ms of tracked statement time. The sampler runs every 500 ms and can miss short tasks. Leave autovacuum enabled.
- Median peak PostgreSQL container memory during import fell from 4,589 to 4,386 MiB. The file component fell from 4,475 to 4,266 MiB and anonymous memory rose from 38 to 46 MiB. The file counter includes shared memory. All three new imports had zero recorded memory pressure stall time and zero OOM events. The Rust server's median high-water mark over the whole run rose from 76,132 to 91,828 KiB. No container limits or database settings changed.

### Other libraries

Three paired runs per service used 10,000 synthetic movies and 10 ms of simulated delay per listing request. Each pair ran the schema 53 build followed by schema 54. The new paged adapters made 20 listing requests with a peak of two simultaneous reads. The earlier Plex fixture returned its whole bounded section at once. Initial import elapsed time fell by 64% for Jellyfin, 67% for Emby and 40% for Plex. The runs shared a host with other tests. Actual provider delays and rate limits will affect the result.

| 10,000 movies | Initial elapsed before → after | Initial PostgreSQL CPU before → after | Identical elapsed before → after | One edit before → after |
| --- | ---: | ---: | ---: | ---: |
| Jellyfin | 2.92 s → 1.05 s | 1.42 s → 0.77 s | 1.92 s → 164 ms | 1.92 s → 188 ms |
| Emby | 3.28 s → 1.07 s | 1.43 s → 0.74 s | 1.94 s → 171 ms | 1.90 s → 193 ms |
| Plex | 2.38 s → 1.42 s | 1.49 s → 1.08 s | 946 ms → 169 ms | 875 ms → 201 ms |

A single larger run per service gave these elapsed times. For the managed M3U rows the server received HTTP 304 on the identical refresh. Without a usable validator it must still read the playlist. The personal cases include upload, staging and publication.

| Library | Entries | Initial | Identical | One edit |
| --- | ---: | ---: | ---: | ---: |
| Jellyfin | 100,000 | 8.61 s | 1.45 s | 1.49 s |
| Emby | 100,000 | 8.56 s | 1.43 s | 1.50 s |
| Plex | 100,000 | 9.67 s | 1.37 s | 1.44 s |
| Managed M3U | 100,000 | 10.69 s | 27 ms | 745 ms |
| Managed M3U | 1,000,000 | 80.45 s | 30 ms | 2.62 s |
| Quick upload | 100,000 | 7.53 s | 3.16 s | 2.95 s |
| Personal named M3U | 100,000 | 12.31 s | 2.69 s | 11.20 s |
| Personal named M3U | 1,000,000 | 105.10 s | 26.71 s | 67.06 s |

The first million-entry personal test exposed 8,507,900 temporary blocks in the media writer. The new [bounded query](../server/src/sql/publish-media.sql) seeks past gaps and limits the input range before sorting. The repeat measured **zero temporary blocks in that statement**, down from about 65 GiB. Total first import fell from 332.74 s to 105.10 s. Other statements can still spill. An identical replacement skips membership rebuilding after staging. A changed personal file still goes through full reconciliation. Quick uploads preserve incremental commits and skip updates to identical memberships.

On 100,000 entries the comparison tables measured 6.01% of other persistent data for managed M3U and 5.75% for Jellyfin. The 10% check uses fixture measurements and excludes transient staging. Duplicate density and row size can change the ratio. No million-entry claims are made for SMB, WebDAV, Stalker or cloud services.

### Batch choice and guide

A [transport comparison](../server/examples/import_transport.rs) inserted 100,000 generated rows with the same 19 fields into a temporary destination. Median milliseconds over three trials were 255, 275 and 351 using typed arrays of 1,000, 4,096 and 8,192 entries. Binary COPY into a second temporary table followed by insertion and truncation took 394, 308 and 305 ms respectively. Typed batches of 1,000 won this test. Production publication also has to maintain indexes, grants and counts.

The [guide fixture](../tests/guide-benchmark.ts) held 2,016,000 programmes and hid half of 4,000 channels. A filtered grid took 7.96 ms p95. Concurrent exact counts with 16 viewers took 20.09 ms p95. Deep common searches took 35.98 ms p95. Separate assertions verified the next page over several hours and a sparse match ten days away, taking 157 and 94 ms. The server checks an hour after the cursor and widens to six hours when that density could fill a page. The full search handles sparse matches. Exact counts only share work while an identical request for the same profile is active.

### Reproduce the import checks

Use generated data on a development host with an available private IPv4 address. Run the commands individually to keep workloads separate. The scripts start disposable instances. Set `CONTAINER_ENGINE=podman` for Podman. For the paged test replace `jellyfin` with `emby` or `plex`. The exercise flag adds throttling, capped and repeated pages, truncation, 1% edits and 20% edits.

```sh
npm run bench:managed -- 1000000 1 --changed --viewers
npm run bench:managed -- 1000000 1 --changed --during-import --viewers --repeat
npm run bench:catalog -- 2600000 3 --viewers --mixed-search
npm run bench:imports -- 10000 jellyfin --exercise
npm run bench:imports -- 1000000 m3u
npm run bench:imports -- 1000000 personal
npm run bench:imports -- 100000 quick
npm run bench:transport
NUVORA_RUST_BINARY=target/release/nuvora-server bash infrastructure/rust-postgres.sh node tests/guide-benchmark.ts
```

## Item-level refreshes on schema 53

In the schema 53 tests with a million titles on a local Xtream fixture, the movie lookup took **2.22 ms p95** and the three requests for a cached episode took **3.97 ms p95**. During a movie edit, 16 concurrent viewers completed 800 mixed checks at **10.05 ms p95** and 21.90 ms maximum. The server recorded zero busy responses, timeouts or interrupted database calls in this run.

The [managed benchmark](../tests/managed-benchmark.ts) exercised the same generated feed on the schema 52 release binary built from `bf974a3` and a schema 53 release build. Both used PostgreSQL 18.7 in an uncapped local Podman container. The feed had 900,000 movies and 100,000 shows assigned to one profile. Import and edit results are single observations. CPU is the entire database container delta, including background work. Temporary blocks are statement writes across the database during each operation.

| Operation | Elapsed before → after | PostgreSQL CPU before → after | Temporary blocks before → after |
| --- | ---: | ---: | ---: |
| Initial import | 116.93 s → 81.59 s | 115.13 s → 69.43 s | 243,730 → 0 |
| Identical feed | 3.55 s → 3.81 s | 4.09 ms → 26.95 ms | — |
| One series timestamp changed | 7.04 s → 4.25 s | 2,837 ms → 239 ms | 8,748 → 0 |
| One movie renamed | 93.79 s → 5.26 s | 87,547 ms → 884 ms | 97,251 → 0 |

- **Small changes.** The [comparison](../server/src/managed/manifest.rs) staged one changed row per profile for either edit, down from 100,000 shows or 900,000 movies. Unchanged input staged zero rows. The comparison adds some overhead on that path. Eight concurrent opens of the changed series shared one provider expansion and took 30.56 ms p95. The movie edit generated 139,782 bytes of statement WAL, down from 512,351,776.
- **First import.** [Direct publication](../server/src/sql/initial-library.sql) used 39.7% less PostgreSQL CPU. New playlists with unique entries skip the staging table after the entire feed validates. The database used 70,656,000 bytes for comparison and expiry records including indexes. This was 6.04% of the remaining database after excluding transient staging. The benchmark checks a 10% budget on fixtures of at least 100,000 titles. This ratio can vary with title length and duplicate frequency.
- **Memory.** Peak PostgreSQL container use during import fell from 4,895 to 4,117 MiB. File peaks were 4,774 and 4,021 MiB, anonymous peaks 81 and 37 MiB. The new import measured zero memory pressure stall time and zero OOM events. The Rust server high-water mark across the new run was 70,608 KiB. Check [pressure on the deployment host](#monitoring) before drawing conclusions about a Docker memory graph.
- **Full replacements.** On 900,000 personal entries, [bounded inserts](../server/src/sql/publish-media.sql) wrote zero temporary blocks for `playlist.publish`, down from 24,047 in the earlier test. Other publication statements can still spill. The replacement ran for 21.17 s while 16 viewers made 2,192 movie and episode checks at 3.95 ms p95. On a separate 2.6-million-entry fixture, 16 viewers checking a cached episode across three playlists took 18.07 ms p95 for all nine calls.
- **Guide.** With 4,000 channels, half hidden, and 2,016,000 programmes, the filtered grid after position 3,200 took 3.21 ms p95. Inline counts took the page to 4.25 ms p95. The separate exact count took 2.87 ms p95. Requesting both separately adds work, so Android waits 200 ms after display and cancels the request on dismissal. Deep programme pages took 25.31 ms p95. These are 24 HTTP samples per case, excluding Android rendering.

The schema 52 warm checks on this fixture took 1.37 ms p95 for movies and 3.62 ms for cached episodes. Both builds use indexed lookups. The largest improvement was in the competing database work during a refresh. Android checks also include network, queue and provider time, so these figures cannot predict a particular household's end-to-end latency.

At 100,000 titles with two assigned profiles, both single-title edits staged two rows apiece. PostgreSQL used 44 ms for the series and 53 ms for the movie. The comparison tables used 6.19% of the other persistent data.

### Variation during repeated edits

With 900,000 titles, the first run used 363 ms of container CPU for a changed series. A second run used 23 ms for that edit and 19 ms for the movie edit. With `--repeat`, three more edits of each kind followed the concurrent checks. All six staged exactly one entry and wrote zero temporary blocks. The database container still exceeded the 250 ms CPU target on several runs.

| Repeated edits | Series | Movie |
| --- | ---: | ---: |
| Elapsed time | 3.97–4.03 s | 4.77–4.92 s |
| Sum of tracked statement execution time | 9–153 ms | 9–89 ms |
| PostgreSQL container CPU | 424–882 ms | 24–2,061 ms |

Statement execution time includes waits. Container CPU includes background processes working during the full feed download. Use both readings when diagnosing high CPU. The `statementRows` counter includes rows read by queries. The staging sequence checks in the benchmark verify how many provider rows were actually staged.

On a separate one-million-title run, sampling the [PostgreSQL activity and progress views](#monitoring) every 500 ms showed an autovacuum worker scanning or analyzing the lineup, media, playlist items, shows and refresh records between 90 and 113 seconds into the run. One movie refresh during that interval used 2,307 ms of container CPU with 17 ms of tracked statement execution. The three edits after the worker finished used 33, 31 and 35 ms of container CPU, with 10, 10 and 7 ms of statement execution. This establishes overlap on the fixture. To check whether it explains a household spike, compare a check during the first import, one during maintenance and one after the worker finishes. Leave autovacuum enabled.

## Ranked findings from the original audit

The baseline was the Rust server at `1134ed4` on a disposable database. The revised server and tests are at `ecb1e5d`. Measurements use generated titles and a local mock provider. They identify work the code can do at this scale. They cannot identify the exact query active on a particular household server.

| Priority | Where the time went | Change and evidence |
| --- | --- | --- |
| 1 | The picker paged through a broad word from the title. Short titles could produce an empty filter. Unrelated versions and series accumulated before Android could verify a match. | [Android resolution](../apps/android/app/src/main/java/dev/nuvora/player/Cinema.kt) uses [indexed candidates](../server/src/sql/matches.sql) and [series keys](../server/src/sql/matching-shows.sql). At 900,000 entries an exact movie, episode and show lookup touched 19, 21 and 16 PostgreSQL buffers respectively, with zero temporary blocks written. |
| 2 | A first episode expansion could select, prune and reconcile an entire playlist. Estimates left by a large import could also make a ten-row insert join the whole media table. | [Episode publication](../server/src/playlists.rs) probes the unique fingerprints and reconciles changed IDs in one transaction. An old four-statement maintenance probe used 3,342 ms of PostgreSQL CPU on 800,000 media rows. Staging and appending ten episodes used 5.26 ms of database CPU per batch on average at 900,000 entries. The p95 elapsed time was 10.04 ms. The old figure covers only the maintenance subset. |
| 3 | A refresh repeated database work for every assigned profile and could evict previously expanded shows. | [Section comparison](../server/src/managed/snapshot.rs) reuses the published section when the ordered content and connection revision agree. With one changed show in 900,000 entries, section comparison reduced elapsed time from 89.62 s to 6.51 s and database CPU from 84.77 s to 2.69 s. The comparison used an intermediate build that already supported this feed size. |
| 4 | Playlist searches scanned memberships. Playlist counts, library totals and some guide totals reread large tables. | [Scoped search](../server/src/library.rs) uses the membership text index and a separate branch for edited channel names. [Transactional counters](../packages/database/migrations/052.sql) serve exact plain totals. The rare playlist query went from 383–395 ms to 2.27 ms p95. Listing playlists went from about 150 ms to 0.81 ms p95. |
| 5 | Repeated probes, lock waits and blocking network calls extended the picker. Profile locks also delayed unrelated work. | [Interactive queries](../server/src/catalog.rs) share identical in-flight matches within one profile. A blocked eight-request test observed one SQL read and eight timeout responses. An aborted client released its blocked read. Existing sync snapshots and backup export also completed during a profile publication lock. |
| 6 | Live channel substring search, broad programme search, track metadata and assignment edits could revisit many rows. | Channel titles have optional trigram indexes. The guide can bound the earliest adjusted airtime and stop after a page. Xtream tracks use an indexed series relationship. Assignment edits recalculate visibility only for changed playlists. |

A separate stress fixture at the old revision contained 100,000 films, 100,000 episodes and 100,000 shows. Simulating broad picker paging took 15.37 s for 201 show requests, 45.26 s for 120 episode pages and 8.96 s for 40 movie pages. These were bounded probes of the old HTTP endpoints. A slow provider, a queued source or a second playlist could further increase elapsed time. The earlier timeout started after acquiring a worker and a blocking HTTP read could outlive it. The new timer starts when the picker opens. It can finish the visible check even while a device is still unwinding a network read.

## Managed Xtream results

The following sections record the earlier schema 52 measurements for comparison. See [schema 54](#library-imports-on-schema-54) for the current import and concurrency results.

Both fixtures used a single server-managed Xtream connection in Full proxy mode with one profile. The 900,000-title feed contained 810,000 movies and 90,000 shows. The million-title feed contained 900,000 movies and 100,000 shows. The original server rejected movie sections above 500,000 titles. The measurements use the higher limit. A separate boundary test passed a million input objects with a valid movie in the last position. It also verified that exceeding the limit by one object returns a size error and leaves the previous movie and expanded episode intact.

The fixture streams Xtream JSON through the provider adapter, signs in with synthetic credentials and verifies movie and episode bytes through the relay. It checks that an unchanged refresh never advances the staging sequence. Changing one series modification time stages only the series section. Eight simultaneous requests to reopen that series cause one additional provider expansion.

| Operation | 900,000 elapsed | PostgreSQL CPU | 1,000,000 elapsed | PostgreSQL CPU |
| --- | ---: | ---: | ---: | ---: |
| Initial managed import | 109.19 s | 105.20 s | 113.36 s | 110.77 s |
| First ten-episode expansion with local provider | 44.67 ms | 21.60 ms | 32.42 ms | 19.91 ms |
| Movie lookup | 2.10 ms p95 | 1.32 ms mean | 1.82 ms p95 | 0.93 ms mean |
| Cached episode lookup, three calls | 4.09 ms p95 | 2.33 ms mean | 3.69 ms p95 | 2.24 ms mean |
| Identical feed | 3.26 s | 4.29 ms | 3.54 s | 20.37 ms |
| One changed series, same movies | 6.51 s | 2.69 s | 7.03 s | 2.78 s |
| Eight viewers reopening the changed series | 29.72 ms p95 | 67.07 ms total | 33.81 ms p95 | 60.72 ms total |

Warm lookups use 24 samples. Import and refresh figures are single observations. Real provider and device latency will add to these times. The 900,000-title managed measurement preceded the last reduction in index size. The million-title measurement uses the final indexes. For comparison, an earlier million-title run took 119.25 s for the import, 2.04 ms p95 for movies, 3.85 ms p95 for cached episodes and 4.96 ms of PostgreSQL CPU for an unchanged refresh. Container CPU includes background work.

One changed show staged 90,000 or 100,000 series rows respectively. At 100,000 titles with two profiles, it staged 20,000 series rows and took 1.74 s. Identical feeds still require a provider download and comparison. A changed movie section can still require staging the entire movie list for each affected profile.

### Container memory

These peaks are in MiB. Each column records its own maximum and the peaks can occur at different times. Warm measurements include the cache left by the import.

| Titles | Operation | PostgreSQL total | File | Anonymous |
| ---: | --- | ---: | ---: | ---: |
| 900,000 | Initial import | 4,197 | 4,085 | 73 |
| 900,000 | Repeated import on a fresh database | 4,409 | 4,294 | 73 |
| 900,000 | Warm movie and episode checks | 3,239 | 3,112 | 73 |
| 1,000,000 | Initial import | 6,648 | 6,499 | 82 |
| 1,000,000 | Warm movie and episode checks | 5,040 | 4,882 | 72 |

The Rust server peaked at 37.2 MiB on the first 900,000-title run and 37.8 MiB at one million. An earlier million-title import measured 6,387 MiB total for PostgreSQL, with 6,219 MiB file and 84 MiB anonymous at their respective peaks. File cache usage varied substantially between runs.

Linux [cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html) reports shared memory within the file category. Do not add `shmem` again. These samples include file cache and PostgreSQL shared memory. They cannot establish how much memory a host could reclaim or rule out pressure on another machine.

## Viewer and search measurements

The catalog benchmark seeds roughly seven films and one episode per series row in Server-managed mode. The 900,000-entry fixture has 700,000 movies, 100,000 episodes and 100,000 shows. It measures authenticated requests to a release server, with 24 single-viewer samples and six batches at each higher concurrency. The batches run in ascending order on the same process. Short runs include connection setup and can have higher p95 at four viewers than at eight. The table reports nearest-rank p95 milliseconds. Each row represents one run. The cached episode column measures one playlist per viewer, rotating through the available playlists. “It” exercises a short title and release year. Distinct films use different names across requests. A cached episode includes a series lookup, an expansion cache check and a version lookup.

| Entries | Playlists | Viewers | It | Distinct films | Cached episode |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 100,000 | 1 | 1 | 1.43 | 1.29 | 3.53 |
| 100,000 | 1 | 4 | 10.14 | 20.01 | 5.61 |
| 100,000 | 1 | 8 | 3.01 | 1.85 | 5.31 |
| 100,000 | 1 | 16 | 2.51 | 3.12 | 6.19 |
| 900,000 | 1 | 1 | 1.56 | 1.35 | 3.68 |
| 900,000 | 1 | 4 | 9.64 | 19.42 | 5.68 |
| 900,000 | 1 | 8 | 3.58 | 1.98 | 5.21 |
| 900,000 | 1 | 16 | 2.68 | 3.15 | 6.29 |
| 2,600,000 | 3 | 1 | 1.95 | 1.59 | 3.83 |
| 2,600,000 | 3 | 4 | 1.87 | 1.56 | 7.89 |
| 2,600,000 | 3 | 8 | 1.75 | 1.79 | 4.55 |
| 2,600,000 | 3 | 16 | 2.17 | 3.14 | 6.41 |

A separate three-playlist check queried all three shows, expansion caches and episode versions in parallel for each viewer. Nuvora Server handled nine API calls per viewer across 2.6 million entries. The p95 for the entire group was 11.33 ms with one viewer, 8.06 ms with four, 8.31 ms with eight and 14.20 ms with sixteen. Every run returned three distinct episode choices. The slowest of the eight scoped search cases at this size took 3.10 ms p95, with no temporary blocks written.

At 900,000 entries, four viewers completed 400 movie checks during a 15.32 s full personal playlist publication. Lookup p95 was 2.71 ms and maximum latency was 3.86 ms. The publication still required substantial database work. The media insert wrote 24,047 temporary blocks. The 192 separate playlist search requests wrote none. Opening a single show avoids the full publication path.

### Playlist search at 900,000 entries

Each row covers 24 requests for the first page. “Aurora” has one hit, “Star” matches about a tenth of the movies and “Movie” matches nearly all the rest. The last column counts average shared buffer accesses, including cache hits.

| Filter | Term | HTTP p95, ms | Mean PostgreSQL CPU, ms | Buffers |
| --- | --- | ---: | ---: | ---: |
| Movies | Aurora | 2.27 | 1.18 | 11 |
| Movies | Star | 2.83 | 2.14 | 217.13 |
| Movies | Movie | 1.91 | 1.30 | 210 |
| Movies | Missing | 1.54 | 1.02 | 6 |
| All | Aurora | 2.47 | 1.51 | 13 |
| All | Star | 3.17 | 2.36 | 218 |
| All | Movie | 2.55 | 1.71 | 212 |
| All | Missing | 1.83 | 1.27 | 8 |

A second fixture used 200,000 movies and 50,000 live channels with a highly repetitive vocabulary. PostgreSQL walked 250,000 memberships for one rare title, taking 145 ms with a movie filter. A first change helped the filtered query, but searching across kinds still took 168–193 ms. Isolating the membership sort fixed this case but raised the p95 for a common word to 423 ms at 900,000 entries. The final query lets PostgreSQL plan the join and limits each branch after the visibility filters. Only the playlist search transaction disables JIT and parallel workers. Three fresh databases returned the rare title in 1–2 ms with a movie filter and 2 ms across kinds, including a cursor after item 140,000. A missing title took 1–2 ms, the common word “Title” took 2 ms and a numbered live channel took 3 ms. Channel substring search took 1–2 ms. These are rounded medians of three requests after one warm-up with plan collection enabled.

On 4,000 channels with 2,016,000 programmes the grid measured 7.61 ms p95. A broad programme search took 10.26 ms on the first page and 9.69 ms on the next. A specific search had a 29.79 ms median and 40.24 ms maximum. Filtered guide counts, later cursors and broad searches can still need more work than a plain first page.

### Quick import comparison with beta 4

A first build indexed the same channel text twice. The 100,000-channel comparison measured a 21.2% larger database and a 20.8% slower import than beta 4. New quick imports now use the existing library indexes. Named playlists keep their independent titles and categories, even when two playlists contain the same URL.

The following five-pair check passed the existing thresholds after this change. It used one warm-up pair, alternating process order, a server limit of two CPUs and 1 GiB, and a separate uncapped PostgreSQL container. The table shows the median of each metric. The search rows cover the global library and use 50 measured requests per process. CPU and peak RSS here describe the server process. The managed results above measure PostgreSQL separately.

| Metric | Beta 4 | Revised Rust server | Change |
| --- | ---: | ---: | ---: |
| Database size, bytes | 101,324,479 | 108,074,687 | +6.66% |
| Import elapsed, ms | 6,061 | 6,057 | −0.07% |
| Import CPU, ms | 1,442 | 501 | −65.26% |
| Peak RSS, KiB | 272,312 | 51,892 | −80.94% |
| Single-title search p95, ms | 3.57 | 1.74 | −51.26% |
| Common search p95, ms | 2.65 | 1.46 | −44.91% |

### Mixed library after 26 quick uploads

A separate Rust run imported 100,000 live channels, 500,000 films and two million episodes in batches of 100,000. Every title starts with the word “Channel”. This tests whether a rare term can use the text index and whether a common term can stop after one page in the selected kind.

An intermediate build searched by walking IDs. Single-title search p95 rose to 1,325.05 ms. After restoring the global page cursor, one episode filter still took 822 ms and one movie filter took 206 ms. The revised query passes the media kind through the page as well. On the fresh import, global single-title search p95 was 1.22 ms and common-term p95 was 1.98 ms across 50 requests each. The following filtered HTTP timings are p95 milliseconds over 24 requests per case after one warm-up.

| Kind | Scope | Unique | Missing | Common |
| --- | --- | ---: | ---: | ---: |
| Movie | Global | 1.06 | 1.30 | 1.38 |
| Movie | Quick playlist | 11.22 | 1.66 | 1.95 |
| Episode | Global | 1.09 | 1.17 | 1.51 |
| Episode | Quick playlist | 1.58 | 1.51 | 1.91 |
| Live channel | Global | 1.18 | 1.13 | 10.64 |
| Live channel | Quick playlist | 4.41 | 2.07 | 2.82 |

The final import took 222.41 s, used 16.93 s of server CPU and reached 52,456 KiB peak server RSS. The database occupied 2,609,723,071 bytes. Removing redundant ID columns from two indexes saved about 69 MiB compared with the intermediate build. On 300,000 generated episodes a full `ANALYZE playlist_items` took 592–612 ms. Analyzing only membership, kind and visibility columns took 373–390 ms. Quick imports now use the narrower set and keep full statistics on the canonical media table. Named and managed playlists keep independent title statistics.

This single run was 5.04% slower to import and used 8.77% more database space than the [historical beta 4 medians](rust-migration.md#reproduce-the-measurements). The earlier Rust build imported these entries in 185.21 s before it maintained the new catalog indexes and counts. The five-pair mixed comparison has not been repeated on this revision.

## Remaining costs and next steps

1. **Full downloads and large publications.** Without strong validators Xtream supplies complete lists on every refresh. A playlist without a comparison baseline or with a changed provider data revision requires a full publication. Missing records, excessive duplicates in one partition or changes reaching 20% of the incoming section trigger a section rebuild. The legacy M3U fallback compares the entire feed. Large imports and full replacements still need CPU and disk space.
2. **Legacy clients and providers.** An older Android client still pages through version candidates. Upgrade both ends to use exact lookups. When a provider omits a reliable series modification time, a successful catalog refresh expires its expanded episodes. The next open fetches them again. Check provider wait separately from SQL before changing timeouts.
3. **Filtered counts and deeper guide searches.** Filters can still require exact scans. A moved or hidden anchor, a failure or a timeout leaves the grid usable without a count. A sparse programme search may still need the full text query if the bounded probes cannot fill a page.
4. **Memory pressure.** Check file cache, anonymous memory, pressure and OOM counters during each operation. Use those deltas to size the database and schedule heavy imports. Container memory usage alone cannot establish that a process is leaking.
5. **Search and cleanup.** A sparse search, restrictive group filter or many gaps between retired ranges can still need a complete indexed query. The [2.6 million-entry checks](#schema-57-measurements) cover the first page and two deeper searches on the earlier version. Test provider-specific titles and mixed private and shared catalogs during an upgrade. See the [cleanup measurements](#upgrading-existing-libraries) before sizing the volume or WAL archive.

## Deployment

1. Back up PostgreSQL, the server key, configuration and backups volume. Verify recovery on a separate installation. Stop the previous server. Keep PostgreSQL and the same Compose project. Only one binary should write to the database.
2. Start the new server. Migration 52 builds indexes, backfills Xtream series keys and creates totals under the migration lock. Migration 53 adds the staged upload index and empty comparison tables. Migration 54 adds nullable revision and validator fields, a playlist search flag and an equivalent fast path for simple movie keys. Migration 55 adds shared storage, guide artwork comparisons and encrypted uploads. Migration 56 adds the [automatic upgrade queue](#automatic-library-upgrades), personal catalogs and alternate groups. Migration 57 clears incomplete managed identity checkpoints, records private builds and tracks retired rows. Migration 58 rebuilds the normalized movie and episode key index, indexes progress and switches unclaimed upload frames to binary. Migration 59 preserves existing per-partition search indexes, rebuilds the exact key index and adds a durable queue and encrypted comparison columns. Migration 60 creates storage for unresolved personal changes and two partial indexes on media. Downgrading removes pending changes. Save a configuration backup first. Migration 61 records progress for the most recent managed refresh. Migration 62 shares refresh timing between the worker and Dashboard. Migration 63 rebuilds the media reference and provider indexes. Migration 64 changes shared title lookups. Migration 65 indexes episodes by series and orders matching episodes at read time. These migrations run before readiness. On the 900,000-entry schema 51 fixture, startup to readiness took 12.50 s and database growth was 110.4 MiB. After rolling back to schema 52, startup to schema 53 took 20 ms. Allow space for tables, indexes, temporary files and WAL.
3. Schedule the update away from peak use. The first managed refresh starts automatically. It builds comparison records for playlists that lack a baseline. Allow writes to `NUVORA_HOME` for the temporary encrypted feed and about 68 bytes of comparison data per input row per assigned profile on the legacy path, or one 68-byte record per row per shared connection. During Xtream comparisons allow scratch space for an additional encrypted copy of the decoded responses. An Xtream title section is limited to one million entries or 1 GiB, whichever comes first. The category limit stays at 500,000 entries and 512 MiB.
4. Install the matching Android build. Reconnect to pick up `catalogVersion: 4`, `guideCountsVersion: 1` and `playlistDeltaVersion: 1`. Check a short movie, an episode, a missing result, a restricted profile and a canceled check. Confirm the guide is usable before its count appears.
5. Follow the [offline downgrade procedure](rust-migration.md#rollout-and-rollback) **using the new image first**. Use `rollback-episodes` for schema 64, `rollback-lookup` for schema 63, `rollback-indexes` for schema 62, `rollback-schedule` for schema 61, `rollback-progress` for schema 60, `rollback-recovery` for schema 59, `rollback-search` for schema 58, `rollback-keys` for schema 57, `rollback-rebuild` for schema 56, `rollback-upgrade` for schema 55, `rollback-storage` for schema 54 and `rollback-imports` to return to schema 53. This can rebuild independent playlist search text for new managed libraries. Use `rollback-refresh` for the schema 52 Rust build or `rollback-catalog` for beta 4 at schema 51. The latter two commands remove the derived comparison data and preserve media, favorites, settings, provider credentials and sessions.

## Monitoring

Start with a single picker action outside an import. Repeat during refresh. Use the same title and a missing title. Note the request IDs, elapsed times and whether the response included a provider failure or timeout. Avoid sharing logs containing URLs, headers, credentials or SQL bind values.

- Administrator `GET /api/overview` reports cumulative `libraryImports` counters since startup. Compare deltas. `providerMs` includes download and parsing, `spoolMs` covers hashing and encrypted scratch writes, and `comparisonMs` covers identity and bucket checks. `queueMs`, `encodingMs`, `stagingMs`, `publicationMs`, `maintenanceMs` and `commitMs` locate the remaining work. Staged publication can include statistics work. Timings include failed attempts and overlap when work runs concurrently. Adding them does not give elapsed time.
- `downloadBytes` counts received response body bytes on instrumented catalog reads, `decodedBytes` counts bytes after decompression and `savedBytes` reports the nonnegative difference. They exclude transport overhead. `indexMs` measures index and attachment work. `rebuildMs` measures preparation and remapping during a managed replacement. `cleanedEntries` and `cleanupMs` measure cleanup since startup. The durable `libraryUpgrade.cleanupEntries` gauge shows remaining rows.
- `received` counts managed rows processed from the final download. Unchanged blocks can skip parsing. `skippedBlocks` reports these skips and `mappedEntries` counts protected identities checked during replacement. `added`, `modified`, `removed`, `unchanged` and `rebuilt` track managed publications across profiles. Rebuilt rows have no item-level diff. `notModified` counts whole feeds reused after validation, including unchanged Xtream blocks and HTTP 304 responses. `unchangedGuides` counts skipped guide publications. `fallbacks` reports missing or invalid comparison data, high churn and concentrated duplicates. Use the library totals for inventory. They exclude provider URLs, validators, titles and account identifiers.
- Administrator `GET /api/overview` exposes cumulative `sourceChecks` for this server process. Compare deltas across the action. `reads` counts interactive reads, `shared` counts concurrent match requests that reused one, and `appends` counts managed episode append attempts. `poolWaitMs` sums acquisition wait time. `busy` counts rejected lookups or timed-out pool waits. `timeouts` counts timed-out transactions. `interrupted` counts abandoned transactions. These reset on restart.
- `databaseMs` measures elapsed time in interactive transactions after pool acquisition, including database waits. `expansionWaitMs` tracks waiting for the episode expansion lock. `providerMs` covers episode requests and parsing. Concurrent durations can overlap. Android debug builds log `Picker worker wait` in milliseconds under the Nuvora tag without source details.
- Use `X-Request-Id` to correlate [slow request logs](deployment.md#debugging-requests-in-docker) with the API call. Look for `catalog.matches`, `catalog.shows`, `catalog.episodes`, `playlist.append`, `playlist.episodes` and `library.page`. Check `pickerPoolWaitMs` and `pickerCancellations` before attributing all elapsed time to query execution.

Use the before and after readings to decide what to investigate next.

| Observation during a check | Next step |
| --- | --- |
| Repeated `library.versions` reads with no `catalog.matches` | Check that the connected server advertises `catalogVersion` 4 in `GET /api/me`. Confirm the Android build and reconnect. Older clients and servers use the earlier search. |
| `busy` or `poolWaitMs` rises before a match | Compare the request with and without a refresh. Check how many database connections are busy and how many are waiting on a lock. |
| `timeouts` rises while an episode is opening | Check whether the lock affects `playlist.append` or `catalog.episodes`. Compare a new show with a previously opened show. |
| The first episode request takes much longer than the next, with little database work | Check provider reachability and response time. Only a cache miss needs to fetch the episode list. |
| `interrupted` rises when closing the picker | This is expected when an in-progress database read is abandoned. Check for work that continues after dismissal. |

Check container use and pressure separately. On a Linux cgroup v2 host using the repository Compose file, the following read-only commands show counters without query text.

```sh
docker stats --no-stream "$(docker compose ps -q db)"
docker compose exec -T db sh -c '
  cd /sys/fs/cgroup || exit 1
  cat cpu.stat memory.current memory.max memory.events memory.pressure
  grep -E "^(anon|file|shmem|inactive_file|file_dirty) " memory.stat
'
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -X' <<'SQL'
SELECT backend_type, state, wait_event_type, wait_event, count(*) AS processes
FROM pg_stat_activity
WHERE datname = current_database() AND pid <> pg_backend_pid()
GROUP BY backend_type, state, wait_event_type, wait_event ORDER BY processes DESC;
SELECT relid::regclass AS relation, phase FROM pg_stat_progress_vacuum
WHERE datname = current_database();
SELECT relid::regclass AS relation, phase FROM pg_stat_progress_analyze
WHERE datname = current_database();
SELECT relname, n_live_tup, n_dead_tup, last_autoanalyze, last_autovacuum
FROM pg_stat_user_tables
WHERE relname IN ('media','playlist_items','playlist_shows','playlist_stage','lineup',
                  'refresh_buckets','unversioned_expansions');
SQL
```

Compare `usage_usec` across an interval for container CPU time. Check memory pressure and increases in `oom` or `oom_kill`. Account for other applications on the host. The benchmark left the container uncapped and used the default 4 MiB `work_mem`. Raising [work_mem](https://www.postgresql.org/docs/18/runtime-config-resource.html) globally can increase memory across simultaneous sorts and joins. This change leaves container limits and PostgreSQL memory settings alone.

If the database already tracks `pg_stat_statements`, run the following query in that database before and after one operation. It prints labels and aggregate counters without exposing the SQL text or bind values. Compare the deltas and leave shared counters intact. Execution time includes waits. Use the cgroup readings for CPU.

```sql
SELECT substring(query FROM '/\* ([a-z.]+) \*/') AS operation,
       sum(calls) AS calls, round(sum(total_exec_time)::numeric,1) AS execution_ms,
       sum(shared_blks_hit) AS hits, sum(shared_blks_read) AS reads,
       sum(temp_blks_written) AS temporary_blocks
FROM pg_stat_statements
WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
  AND query ~ '/\* (catalog|playlist|library|guide)\.' AND query NOT LIKE 'EXPLAIN%'
GROUP BY 1 ORDER BY 1;
```

## Reproducing the checks

Use Node 24, the pinned Rust toolchain and Docker or local Podman. Run from the repository root after `npm ci`. For Podman export `CONTAINER_ENGINE=podman`. These commands create and remove private PostgreSQL fixtures. The managed test needs a local private IPv4 address for the mock service. It uses no subscription or personal playlists.

```sh
npm run bench:managed -- 100000 2 --changed --viewers
npm run bench:managed -- 900000 1 --changed --viewers --repeat
npm run bench:managed -- 1000000 1 --changed --viewers
npm run bench:catalog -- 100000 1 --refresh
npm run bench:catalog -- 900000 1 --refresh --viewers
npm run bench:catalog -- 2600000 3
npm run bench:upgrade -- 900000
NUVORA_RUST_BINARY=target/release/nuvora-server NUVORA_EXPLAIN=1 bash infrastructure/rust-postgres.sh node tests/browse-benchmark.ts
NUVORA_RUST_BINARY=target/release/nuvora-server bash infrastructure/rust-postgres.sh node tests/guide-benchmark.ts
```

The quick import comparisons additionally require a systemd user session and the [beta 4 benchmark prerequisites](rust-migration.md#reproduce-the-measurements). Run these separately on an idle host. The second command measures only the Rust build. It also checks filtered global and playlist searches after the import.

```sh
NUVORA_SOAK_SECONDS=0 npm run bench:rust -- 100000 5 --gate
NUVORA_SOAK_SECONDS=0 npm run bench:rust -- 2600000 1 --rust-only --batch
```

These measurements used local Linux amd64, PostgreSQL 18.7, Podman and [pg_trgm](https://www.postgresql.org/docs/18/pgtrgm.html). A separate restricted-role test covers migration without the extension. The benchmark prints PostgreSQL CPU and memory only when it can read the local container's cgroup. Memory sampling runs every 20 ms plus the endpoints and can miss short peaks. CPU includes worker processes and background maintenance, so divide by the number of operations only for a single workload. The full replacement and concurrent lookup run intentionally overlap. For each scoped search term the catalog test prints mean shared buffer accesses and total temporary blocks written across the samples. The counts come from differences in `pg_stat_statements` inside the private fixture. A shared buffer access can be a cache hit.

The Android tests exercise blocking reads, retries, dismissal and isolation between pickers. An Android HTTPS test uses a Server-managed assignment and checks that the picker sends one match request for a movie or a miss, and three scoped catalog requests for a cached episode. These counts exclude the small playlist and assignment listings. All four picker invocations finish without paging through the library. Timings above exclude device rendering, network latency outside the fixture and third-party provider response times. No live subscription, production database or physical Android device was used.

## Stabilization measurements

Run `npm run bench:managed -- 1000000 2 --home` on a disposable installation with PostgreSQL 18. The fixture has 900,000 movies and 100,000 series shared by two profiles. The baseline used the preceding release binary with the same fixture and `--baseline`. These short warm runs overlap background indexing. CPU and memory include other database work. Execution times use per-call pg_stat_statements deltas in a separate loop from HTTP timing.

| Home | Before (3 requests) | After (30 requests) |
| --- | ---: | ---: |
| SQL p95 | 1,241 ms | 0.143 ms |
| API p95 | 1,293 ms | 7.65 ms |
| Shared hits per read | 3,604,613 | 32 |
| Temporary blocks per read | 5,248 | 0 |
| PostgreSQL CPU per API call | 2,267 ms | 6.23 ms |
| Peak anonymous database memory | 98 MiB | 92 MiB |
| Server high water including import | 55,948 KiB | 59,564 KiB |
| Database bytes after import | 720,623,295 | 720,869,055 |

The earlier review's 2,343 ms and 87.6 MiB were a separate read on the populated installation. No persistent tables, indexes, container limits or database settings changed. The Android idle policy now requests one reconciliation per 120 seconds after the first successful sync instead of four per 120 seconds on a healthy socket. Changes and reconnection bypass that interval.

The two post-import sizes differ by 0.034%. Both samples precede completion of background indexing. Android keeps its normal membership checks and sync cadence. Pending edits retry after 100 ms, idle polling waits 30 seconds on a live socket or five seconds on fallback, and transport failures back off from one to 60 seconds. The change reduces shelf reads without delaying journal retries.

### Refresh, guide and synchronization

Run `npm run bench:managed -- 1000000 2 --changed --viewers`. The initial full download was 100,265,657 bytes. Publication took 9.79 s and background search had 6.07 s remaining. This still misses the separate five-second import goal. A second full download with identical contents took 326 ms. PostgreSQL wrote 37,987 temporary blocks during initial import and zero in each subsequent interval for unchanged content, a changed series and a single movie edit. Counts are deltas from the isolated database and include overlapping work.

The cached movie and episode mix took 11.25 ms p95 for 16 concurrent samples during a refresh. Adding `--sustained` ran nine refreshes. The 208 checks at concurrency 16 measured 8.00 ms median, 14.90 ms p95 and 15.37 ms maximum. This leaves little margin against the 15 ms p95 goal. The exact series plan used bitmap indexes on the shared partition. The sequential scans returned one local series and ten local items in this fixture. These readings give no reason to build another persistent index. Recheck the plan with a large private series table before generalizing.

With `NUVORA_QUERY_STATS=1` on the guide benchmark above, 50 windows across 4,000 channels and 2,016,000 programmes took 11.80 ms p95. The sync snapshot and 24 idle change reads wrote zero temporary blocks, as did the guide windows. Idle reads took 4.38 ms p95 and consumed 15.83 ms of database CPU in total.

### Shared-library recovery before schema 60

These historical measurements include media in both archives. For current results see [configuration recovery](#configuration-recovery).

Run `npm run bench:managed -- 100000 2 --recovery` and substitute 1000000 and 2600000 for the title count. Each run exports one profile, streams the attachment to the upload endpoint, previews it, changes a favorite and restores the profile with Replace. The checks cover the favorite, membership count and remaining shared assignments on the other profile. Recovery includes both profiles. The previous 100,000-title restore failed at the 128 MiB ceiling.

| Titles | Export bytes | Recovery bytes | Export | Preview | Recovery + restore | PostgreSQL CPU during recovery + restore | Peak server RSS |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100,000 | 107,192,492 | 214,789,352 | 1.26 s | 1.97 s | 14.80 s | 9.09 s | 57,568 KiB |
| 1,000,000 | 1,079,371,448 | 2,162,787,268 | 11.74 s | 19.89 s | 127.36 s | 84.62 s | 63,468 KiB |
| 2,600,000 | 2,813,430,144 | 5,628,244,656 | 47.35 s | 55.49 s | 385.97 s | 280.18 s | 68,012 KiB |

The largest single feed returned HTTP 502 during import. Its movie count exceeded the provider parser's one-million-row limit per response. Four catalogs of 650,000 titles each exercised recovery without changing that limit. After seeing repeated growing-table scans, we stopped the initial two larger restores and switched Replace to insert directly into the cleared library. The table shows successful reruns. These single runs overlapped other local tests. RSS includes import. The server's final metadata guard was verified separately by regression tests.

Whole-fixture temporary blocks were 3,331, 146,455 and 445,379 respectively. Final database sizes were 223,598,271, 1,998,337,727 and 4,680,767,167 bytes. Restore materializes logical memberships for the selected profile. These sizes include that restored data. Allow space for WAL, encrypted staging and the recovery copy as described in [backup operations](backups.md).

### Dashboard and physical TV

The Chrome test downloaded a synthetic 129 MiB attachment. The page's JavaScript heap plus backing stores grew by about 206 KiB between samples. This measures the endpoints only and excludes browser download-manager memory. A superseded directory request was canceled, a 10,000-account search rendered ten rows, and Overview stopped polling at zero pending jobs and on close.

On the updated LAN service, 30 warm requests per operation measured 8.42 ms p95 for Home, 4.37 ms for movies and 3.75 ms for episodes. The 66 picker reads recorded no busy responses, interruptions or timeouts. These were read-only probes. Concurrent refresh measurements used an isolated server.

| SHIELD first playable choice | Earlier first open | Updated first open | Updated refreshes |
| --- | ---: | ---: | ---: |
| Movie | 235 ms | 323 ms | 224, 230 ms |
| Episode | 407 ms | 217 ms | 196, 203 ms |

All six updated selections met the 500 ms target. Different selections and cache states preclude attributing a timing change to the queue alone. The last episode search completed in 26.94 s. A two-second interval during manual episode playback showed 51 new presentation timestamps, compared with 56 frames in the earlier test. Playback closed normally. This short run does not establish long-session reliability or cover an outage on the live service. The failed reservation read was tested in isolation.
