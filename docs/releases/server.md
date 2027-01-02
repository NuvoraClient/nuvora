# Nuvora Server 0.2.0-beta.5

**Draft pending qualification.** Check the [current audit](../release-audit.md) for promotion blockers and measurements on schema 65. The historical numbers below describe the earlier build.

**Beta 5 imported 2.6 million entries using less than half the memory beta 4 used sitting idle.**

My goal for the Rust rewrite was to cut server memory use by 25%. In the largest import test, **peak memory fell by 85.3%**, from 347 MiB to just 51 MiB.

Android beta 4 remains compatible. Connect protocol 4 is unchanged. The current sync version is 9. The server migrates PostgreSQL to schema 65 and adds indexed movie and episode lookups. On first start after an update it [refreshes assigned server-managed libraries](../catalog-performance.md#automatic-library-upgrades) once in the background, including those without timers. For an older managed library it downloads a fresh copy, verifies it and switches before clearing old rows. Allow room for both copies. Saved activity stays with the profile. Device-only matches for untouched titles may need to be set again. Small managed library changes update individual entries, and connected Android guides can display channels while the exact count loads. The Android build from the same checkout uses these lookups and places a 45-second limit on the whole source check.

In a separate local test of one million synthetic Xtream titles, a fresh import took a median **12.79 seconds**. The source picker took **10.67 ms p95** during repeated edits with 16 simulated viewers. Provider download time and server load affect both results.

[Large Xtream tests](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/catalog-performance.md) measured PostgreSQL separately. The Rust comparison and playback soak below predate the schema 52 change.

## One title in 2.6 million

The test library held 100,000 live channels, 500,000 movies and 2 million episodes. The biggest speedup came after the import.

In the median run, beta 5 answered 95% of single-title searches in **1.80 milliseconds or less**. Beta 4 needed **1.61 seconds** to hit the same mark. Even when the search term matched every entry, beta 5 returned a page of 50 results in 1.83 ms at the 95th percentile (p95).

| Same library, same hardware | Beta 4 | Beta 5 | Reduction |
| --- | ---: | ---: | ---: |
| Server memory at idle | 128.6 MiB | **19.7 MiB** | 84.7% |
| Peak server memory during import | 346.6 MiB | **51.0 MiB** | 85.3% |
| Time to import all 2.6 million entries | 3 min 32 s | **3 min 5 s** | 12.5% |
| Server CPU time during import | 35.8 s | **17.4 s** | 51.5% |
| Single-title search time (p95) | 1,605.38 ms | **1.80 ms** | 99.89% |
| Broad search time (p95) | 2.43 ms | **1.83 ms** | 24.7% |

These are medians from five paired runs on one Linux amd64 host. Each server had a limit of two CPUs and 1 GiB of RAM and imported the same synthetic data in 26 batches. The CPU and memory figures exclude PostgreSQL. [See the individual runs and reproduce the tests](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/rust-migration.md#reproduce-the-measurements).

## Eight hours, 13,775 playback starts, zero stuck slots

With 16 simulated viewers searching a 100,000-channel library at once, search time at p95 fell **58%**, from 8.97 ms to 3.75 ms. Syncing 100,000 edits took **44% less time**, down from 25.9 seconds to 14.4 seconds.

In a separate eight-hour test, simulated viewers started 13,775 playback sessions, ran 68,875 searches and sent just as many heartbeats. **All 1,900 rounds ended with every playback slot free.** This tested session handling without streaming video.

## One Rust executable, same library

The entire server now runs in Rust. A single executable serves the Dashboard and web bundle, manages playback and reads signed SMB shares. The Linux runtime excludes Node.js, Java and the shell.

Compatibility tests cover the 174 beta 4 operations and the catalog lookup, guide count, personal M3U comparison and background refresh extensions. The schema 65 upgrade and rollback checks preserve sessions, grants and playback activity.

## Upgrade from server beta 4

1. Stop writes and save a verified PostgreSQL dump, the private environment including the original media key, backups and the previous deployment files. Keep the same Compose project and volumes.
2. Check the downloaded files against `SHA256SUMS`. Use the new `compose.yaml` with your existing private configuration. Check for an old `NUVORA_IMAGE` override if you use the repository Compose file.
3. Start one server against the existing database. Allow time and disk space for the new indexes. Check `/health` and `/api/status`, reload the Dashboard and verify an existing session, playback, a saved favorite and a backup preview.

If you ran beta 4 locally with embedded PGlite, first [transfer an offline copy to PostgreSQL](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/rust-migration.md#rehearsing-pglite-transfer). Keep the original home and key.

## Rollback

Stop beta 5 and keep PostgreSQL running. With the beta 5 image still selected, follow the [offline rollback procedure](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/rust-migration.md#rollout-and-rollback) to return to schema 51. After the command succeeds, switch to [server beta 4](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) with the same database and media key. Restore a dump only into an empty database and verify it before switching. Changes since the dump are absent from that copy.

The [migration guide](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/rust-migration.md) covers verification, maintenance commands and measured memory use on synthetic workloads.
