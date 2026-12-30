# PostgreSQL and large Xtream catalogs

To use the indexed picker, upgrade Nuvora Server and install an Android build from this checkout. Older clients can keep using the earlier API. A client using catalog version 4 can request a matching movie directly or resolve a series and episode in three calls. Ready choices remain playable. One 45-second deadline covers the entire Android check, including work waiting for a worker. Closing the picker or choosing **Refresh** cancels its calls.

With a million titles on a local Xtream fixture, the movie lookup took **2.22 ms p95** and the three requests for a cached episode took **3.97 ms p95**. During a movie edit, 16 concurrent viewers completed 800 mixed checks at **10.05 ms p95** and 21.90 ms maximum. The server recorded zero busy responses, timeouts or interrupted database calls in this run.

If a movie or episode still shows **Checking…** after installing both builds, start with [one isolated check](#monitoring). The server logs identify database waits and the Android picker shows which sources could not finish. Importing a playlist is a separate operation and can keep the database busy for minutes.

## Item-level refreshes on schema 53

The [managed benchmark](../tests/managed-benchmark.ts) exercised the same generated feed on the schema 52 release binary built from `bf974a3` and a schema 53 release build. Both used PostgreSQL 18.7 in an uncapped local Podman container. The feed had 900,000 movies and 100,000 shows assigned to one profile. Import and edit results are single observations. CPU is the entire database container delta, including background work. Temporary blocks are statement writes across the database during each operation.

| Operation | Elapsed before → after | PostgreSQL CPU before → after | Temporary blocks before → after |
| --- | ---: | ---: | ---: |
| Initial import | 116.93 s → 81.59 s | 115.13 s → 69.43 s | 243,730 → 0 |
| Identical feed | 3.55 s → 3.81 s | 4.09 ms → 26.95 ms | — |
| One series timestamp changed | 7.04 s → 4.25 s | 2,837 ms → 239 ms | 8,748 → 0 |
| One movie renamed | 93.79 s → 5.26 s | 87,547 ms → 884 ms | 97,251 → 0 |

- **Small changes.** The [comparison](../server/src/managed/manifest.rs) staged one changed row per profile for either edit, down from 100,000 shows or 900,000 movies. Unchanged input staged zero rows. The comparison adds some overhead on that path. Eight concurrent opens of the changed series shared one provider expansion and took 30.56 ms p95. The movie edit generated 139,782 bytes of statement WAL, down from 512,351,776.
- **First import.** [Direct publication](../server/src/sql/initial-xtream.sql) used 39.7% less PostgreSQL CPU. New playlists with unique entries skip the staging table after the entire feed validates. The database used 70,656,000 bytes for comparison and expiry records including indexes. This was 6.04% of the remaining database after excluding transient staging. The benchmark checks a 10% budget on fixtures of at least 100,000 titles. This ratio can vary with title length and duplicate frequency.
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

The following sections record the earlier schema 52 measurements for comparison. See [schema 53](#item-level-refreshes-on-schema-53) for the current refresh and concurrency results.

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

1. **Full downloads and large publications.** Xtream still supplies complete lists. Every refresh reads and hashes them. The first refresh of an upgraded playlist and a change to the connection revision require a full publication. Missing records, excessive duplicates in one partition or changes reaching 20% of the incoming section trigger a section rebuild. The legacy M3U fallback compares the entire feed. Large imports and full replacements still need CPU and disk space.
2. **Legacy clients and providers.** An older Android client still pages through version candidates. Upgrade both ends to use exact lookups. When a provider omits a reliable series modification time, a successful catalog refresh expires its expanded episodes. The next open fetches them again. Check provider wait separately from SQL before changing timeouts.
3. **Filtered counts and deeper guide searches.** Filters can still require exact scans. A moved or hidden anchor, a failure or a timeout leaves the grid usable without a count. A sparse programme search may still need the full text query if an hour of corrected programme times cannot fill a page.
4. **Memory pressure.** Check file cache, anonymous memory, pressure and OOM counters during each operation. Use those deltas to size the database and schedule heavy imports. Container memory usage alone cannot establish that a process is leaking.

## Deployment

1. Back up PostgreSQL, the server key, configuration and backups volume. Verify recovery on a separate installation. Stop the previous server. Keep PostgreSQL and the same Compose project. Only one binary should write to the database.
2. Start the new server. Migration 52 builds indexes, backfills Xtream series keys and creates totals under the migration lock. Migration 53 adds the staged upload index and empty comparison tables. On the 900,000-entry schema 51 fixture, startup to readiness took 12.50 s and database growth was 110.4 MiB. After rolling back to schema 52, startup to schema 53 took 20 ms. Allow space for tables, indexes, temporary files and WAL.
3. Schedule the first managed refresh after upgrade away from peak use. It builds the comparison records for existing playlists. Allow writes to `NUVORA_HOME` for the temporary encrypted feed and about 64 bytes of digest data per input row per assigned profile. A title section is limited to one million entries or 1 GiB, whichever comes first. The category limit stays at 500,000 entries and 512 MiB.
4. Install the matching Android build. Reconnect to pick up `catalogVersion: 4` and `guideCountsVersion: 1`. Check a short movie, an episode, a missing result, a restricted profile and a canceled check. Confirm the guide is usable before its count appears.
5. Follow the [offline downgrade procedure](rust-migration.md#rollout-and-rollback) **using the new image first**. Use `rollback-refresh` for the schema 52 Rust build or `rollback-catalog` for beta 4 at schema 51. Both remove the derived comparison data and preserve media, favorites, settings, provider credentials and sessions.

## Monitoring

Start with a single picker action outside an import. Repeat during refresh. Use the same title and a missing title. Note the request IDs, elapsed times and whether the response included a provider failure or timeout. Avoid sharing logs containing URLs, headers, credentials or SQL bind values.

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
