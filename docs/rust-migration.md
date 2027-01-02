# Nuvora Server Rust migration

Rust is the server implementation in this checkout. The beta 6 candidate preserves the published beta 4 API and adds catalog lookup version 4. This checkout includes Android picker changes. PostgreSQL advances from schema 51 to 65. The earlier Android build remains compatible. Keep [server beta 5](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.5) or [server beta 4](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) available for rollback. Never run both binaries against the same writable library.

## Development

Install Rust 1.101.0 with rustfmt and Clippy, Node 24, npm, pkg-config, OpenSSL development headers and Docker. Run `npm ci` for the development tools. `npm run dev` installs them on first use when `node_modules` is absent. For Podman set `CONTAINER_ENGINE=podman`. From the repository root use these commands.

- `npm run server` and `npm run dev:rust` start the [persistent test library](local-library.md) on port 18787 using Docker Engine and systemd. Plain `npm run dev` reconnects to this library once configured. Use `npm test` on this workstation for live checks.
- Without a configured test library, or with an explicit `NUVORA_RUST_HOME`, `npm run dev` on Linux starts PostgreSQL 18 in a dedicated named volume and runs the server at http://127.0.0.1:8787. Requires Bash, flock and openssl. The local launcher also detects Cargo under ~/.cargo/bin and uses Podman if Docker is absent. Without OpenSSL headers it builds the locked OpenSSL source using a C toolchain, make and Perl. The container image still links the Alpine libraries. Use Ctrl+C to stop it. Run the same command to resume. Keep the private directory under `$XDG_DATA_HOME/nuvora-rust` (default `~/.local/share/nuvora-rust`) together with the PostgreSQL volume shown on startup. It holds the volume identifier, encryption key, database password and backups. Keep using the same container engine. Set NUVORA_RUST_HOME to choose a separate empty directory and NUVORA_PORT to change the port. Never point it at a production home.
- Reserve `infrastructure/rust-postgres.sh` for isolated automated checks. It deletes its database on exit. Never use it with a real library.
- `npm run test:rust` runs workspace, HTTP and PGlite transfer checks. `npm run test:parity` also builds a separate beta 4 comparison server in `dist/beta4` from commit `d10573c91050700dc68e54d297a0f299f5eea07f`. Fetch the tag with `git fetch origin tag server-v0.2.0-beta.4` in a shallow checkout. It checks both rollout directions, a transferred database, all 65 upgrade boundaries, a database disconnect during restore and local restart. Every test server uses a disposable PostgreSQL database except the PGlite source in the migration test. Inspect test skips and run the dedicated signed SMB fixture.
- `npm run check` runs Biome, rustfmt, Clippy, strict TypeScript, production builds and tests. For just the reference API run `npm run prepare:beta4` once, then `bash infrastructure/rust-postgres.sh node tests/rust-contract.ts --node`. The comparison server and migration tools stay outside the runtime image.
- On Linux with Podman, build the signed test share once with `podman build -t localhost/nuvora-test-samba:latest -f infrastructure/Dockerfile.samba-test - </dev/null`. Run `npm run test:providers`. The test uses an internal network, an empty temporary share, throwaway keys and PostgreSQL 18. A synthetic HTTP service checks gzip feeds, WebDAV, Plex, Jellyfin tracks, HLS, DASH, artwork revocation, Xtream episode caching, Stalker registration, addon restrictions and metadata. Add `-- --ipv6` on a dual-stack Podman host to exercise SMB over a private IPv6 address. Both modes check signed requests crossing 4 GiB on a sparse file and interruption of a paused reader when the connection is disabled. Add `-- --schedule` to verify the server retries a failed guide independently after a timer tick. It needs the local `docker.io/library/postgres:18` and `docker.io/library/node:24-bookworm-slim` images. Node drives HTTP requests from a separate container.
- `npm run e2e` runs the Dashboard and playback suite in headless Chrome with FFmpeg. It builds the beta 5 Dashboard under `dist/web`. Plex authorization is simulated in the browser.
- `npm run test:android` runs Android ServerContractTest against Rust over local HTTPS using the Android development toolchain. Its separate debug build uses authenticated loopback replies for synthetic providers. This feature fails compilation in a release build. Use `NUVORA_GRADLE_OFFLINE=1` with a populated Gradle cache.
- `npm run image:rust` builds a local Alpine image from the locked workspace on native Linux amd64 or arm64. The runtime uses distribution OpenSSL and musl, the Rust executable and static Dashboard. The image check uses Python 3.9 or newer on the host to inspect the exported filesystem. It verifies the non-root user, directory permissions, CA certificates and package inventory. The runtime omits the shell, BusyBox, Java, Node and SQLite. Scan both the image and dist/rust-sbom.cdx.json. The latter includes Cargo packages for the target, including transitive dependencies that may only be used by build tools. To run the private integration suite against the image on Podman use `NUVORA_TEST_IMAGE=localhost/nuvora-server:rust-candidate bash infrastructure/rust-providers.sh --schedule`.
- For persistent experiments use a dedicated empty database and a private random 32-byte hexadecimal media key. Set NUVORA_DATABASE_URL, NUVORA_MEDIA_KEY and NUVORA_HOME and run `cargo run --locked -p nuvora-server`. Protect the environment. A non-loopback bind also requires NUVORA_ORIGIN and a private setup code at least 24 characters long.

Inspect `/api/openapi.json` for currently registered HTTP operations. The paired suite compares the registered paths and schemas against all 174 reference operations on 145 paths. Registration alone does not certify parity. Cover the sync WebSocket, static assets and the schema endpoint separately.

## Rehearsing PGlite transfer

Use only a trusted, stopped installation. Make a private offline copy of the entire home, including database, media.key and backups. Keep the original and its matching release intact. The utility copies the database again to a private temporary directory, upgrades that copy, then uses PGlite pg_dump to import data into a fresh PostgreSQL schema in a transaction. Allow temporary disk space and memory for a full SQL export. This utility buffers the dump.

For a new local installation on Linux, run `npm run dev -- --from-pglite /path/to/offline-copy`. The launcher copies the media key and backups, runs the transfer and opens the server on loopback. On subsequent starts use `npm run dev` without arguments. The launcher refuses a transfer into an existing installation. To rehearse alongside another local installation, use a different `NUVORA_RUST_HOME` and port.

For a separately managed database, set NUVORA_MEDIA_KEY from the copied media.key without printing it. Set NUVORA_DATABASE_URL to an empty dedicated PostgreSQL database and run `npm run transfer:pglite -- /path/to/offline-copy`. The destination must have an empty public schema. Table counts and sequence states are checked before commit. Keep using the same key and preserve the copied backups directory in the new server home. Verify account access, private media playback and scheduled backup recovery before accepting a transfer. Keep the source intact until the transfer is verified.

For owner recovery or transfer, stop the service and follow [the maintenance commands](deployment.md#recover-the-owner-password). The CLI requires a current schema. The local launcher can start the persistent database for maintenance without starting the HTTP server.

## Compatibility matrix

| Milestone | Evidence from synthetic installations |
| --- | --- |
| 1. Baseline | Beta 4 OpenAPI snapshot, all 174 HTTP operations on 145 paths, SQL and validation schema checks |
| 2. Foundation | Health, startup, shutdown, request IDs and slow query correlation without user data |
| 3. Database | All 60 populated upgrade boundaries, advisory lock, PGlite transfer, login and restart |
| 4. Accounts | Owner recovery and transfer, session renewal and replay, pairing, password reset during login |
| 5. Administration | Profiles, grants, devices, templates, atomic changes, audit and overview |
| 6. Library | Home shelves, search, paging, series, favorites, progress and opt-in provider reports |
| 7. IPTV | Quick and staged uploads, encrypted sources, group order, refresh and mixed import |
| 8. Guide | Programme publication, XMLTV retry, overrides, artwork, lineups, search and playback checks |
| 9. Integrations | Managed and direct providers, protected metadata, addons, catalogs, headers and relay |
| 10. SMB | Signed read-only Samba, IPv4 and IPv6, offsets past 4 GiB and interruption of a revoked stream |
| 11. Playback | Reservations, capacity, pause, history, recording access, HTTP ranges, HLS and DASH |
| 12. Sync | Version 5, older writers, leases, settings, authenticated WebSocket and 100,000 edits |
| 13. Backups | Four original tests, v1/v2 interoperability, recovery, interrupted restore, restart and retry |
| 14. Dashboard | Compressed static assets, Chrome playback and seven Android HTTPS contracts |
| 15. Performance | Both five-pair workload gates and the eight-hour synthetic playback soak passed on Linux amd64 |
| 16. Release | Native Linux amd64 and arm64 image and inventory gates, beta 4 upgrade and rollback |

These checks use synthetic providers and files. They do not certify physical NAS models, playback on physical Android hardware or external accounts.

## Reproduce the measurements

Use Linux with a systemd user session and cgroup v2. The harness verifies 2 CPUs and 1 GiB per server. PostgreSQL 18 runs outside that scope. Each run uses a fresh database and private server directory. Process order alternates and the first pair warms up both servers. A gate run requires five measured repetitions. Check the JSON failures array for each run. The gate evaluates the median for each metric and allows 2 ms for short requests.

| Command | Workload |
| --- | --- |
| `npm run bench:rust -- 100000 5 --gate` | Sign in, sample idle RSS, import 100,000 channels and time both unique and common title searches |
| `npm run bench:rust -- 2600000 5 --batch --gate` | Import 26 successive batches. Verify 100,000 channels, 500,000 movies and 2 million episodes in 100,000 series |
| `npm run bench:rust -- 2600000 1 --rust-only` | Exercise a single Rust upload without producing paired results |
| `npm run bench:rust -- 100000 5 --suite --gate` | Add 1, 4, 8 and 16 viewers, 2,016,000 programmes, 100,000 restored activity rows and 100,000 sync edits |
| `npm run soak:rust` | Run for eight hours. Rotate 1, 4, 8 and 16 synthetic sessions through direct playback, searches, heartbeats and release. Verify no leftover reservations after each round |

Each search metric uses 50 requests after five warm-ups. Unique terms match a single title. The common term matches the entire library and alternates between the first page and a cursor near the end. Each run checks the next cursor and an empty result too. Repetition matters because PostgreSQL can reuse a single plan across terms with very different match counts. [Search after an import](performance.md#global-search-after-an-import) covers pending index writes and maintenance permissions.

Soak sessions have a ten-hour lifetime in the disposable database. No media is downloaded. Record storage separately. Each peak RSS is the lifetime high-water mark at that point, including setup. CPU time comes from the server cgroup. The guide test uses 4,000 channels and 504 programmes per channel. Run the paired workloads sequentially on an otherwise idle host for release qualification.

### Linux amd64 results

The release comparison and soak below describe the earlier Rust build. See the [catalog measurements](catalog-performance.md) for PostgreSQL CPU, memory and refresh costs on schemas 52–59.

The [measurements and individual runs](rust-benchmarks.json) compare the GNU release build of [45ff907](https://github.com/NuvoraClient/nuvora/commit/45ff907a9ddde7cdebb2fd6f9d72f705d5e225a8) with compiled [server beta 4](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) on Node 24.22.1 and PostgreSQL 18.7. Each workload used one warm-up pair and five measured pairs in alternating order. Both workloads passed. The memory and CPU figures cover the server process or its cgroup. The database and load generators ran separately on the same Linux host.

| Mixed library, 26 uploads of 100,000 entries | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| Idle RSS, KiB | 131712 | 20124 | −84.72% |
| Peak RSS through import, KiB | 354968 | 52248 | −85.28% |
| Import elapsed, ms | 211738 | 185212 | −12.53% |
| Import CPU, ms | 35816 | 17355 | −51.54% |
| Single-title search p95, ms | 1605.38 | 1.80 | −99.89% |
| Common search p95, ms | 2.43 | 1.83 | −24.69% |
| PostgreSQL size, bytes | 2399352511 | 2401736383 | +0.10% |

SQL checks verified all media counts and the number of distinct series. Rare searches on this library previously took about 1.35 seconds at p95 in both implementations. The server now plans global queries using the current term and [refreshes the text index after bulk changes](performance.md#global-search-after-an-import). Both workloads include late cursors and common terms.

The beta 4 single-upload attempt returned HTTP 408. In a separate run Rust accepted all 2.6 million entries in 172.85 seconds with 52,312 KiB peak RSS. Only the batched run supports a paired comparison.

| Extended workload, 100,000 channels | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| Idle RSS, KiB | 132040 | 20104 | −84.77% |
| Peak RSS through import, KiB | 254612 | 52280 | −79.47% |
| Peak RSS through sync, KiB | 368684 | 52280 | −85.82% |
| Import elapsed, ms | 5300 | 4464 | −15.77% |
| Import CPU, ms | 1527 | 497 | −67.45% |
| Single-title search p95, ms | 3.75 | 1.73 | −53.87% |
| Common search p95, ms | 2.65 | 1.54 | −41.89% |
| 2,016,000 programmes, ms | 32841 | 31667 | −3.57% |
| Guide page p95, ms | 2.45 | 2.32 | −5.31% |
| Preview of 100,000 activity rows, ms | 1726 | 968 | −43.92% |
| Restore and recovery archive, ms | 6126 | 5478 | −10.58% |
| 100,000 sync edits, ms | 25867 | 14434 | −44.20% |
| Sync batch p95, ms | 15.21 | 8.32 | −45.30% |
| Search p95 at 16 viewers, ms | 8.97 | 3.75 | −58.19% |
| Heartbeat p95 at 16 viewers, ms | 4.67 | 2.41 | −48.39% |

The first change to global search reduced latency on the mixed library but made a freshly imported channel library slower. That build failed the extended workload. Testing with autovacuum paused reproduced the problem. The current build passed under the original limits. The JSON lists five observations per runtime in round order for each comparison. The project tests recalculate every median and percentage and apply the gate to the recorded results.

### Eight-hour soak

The same release build completed 1,900 rounds in eight hours on 100,000 channels. The fixture reserved and started 13,775 synthetic playbacks, then sent five searches and five heartbeats per playback. All 68,875 search and heartbeat pairs completed. The playback table was empty after every round. This checks authorization, concurrency and cleanup without transferring media bytes.

| Sample | RSS, KiB |
| --- | ---: |
| First round end | 22360 |
| Highest round end | 23436 |
| Last round end | 14240 |
| Process high-water mark through initial import | 52352 |

The paired measurements, single upload and eight-hour test ran sequentially. Earlier builds at `df8cc7d` and `6359a99` also completed eight-hour runs. Physical NAS performance, sustained playback from external providers and lower-memory hardware still need separate checks.

### Platform evidence

The [combined verification of 45ff907](https://github.com/NuvoraClient/nuvora/actions/runs/52555131480) passed all six jobs, including Chrome, Android HTTPS contracts, PostgreSQL compatibility and native Linux amd64 and arm64 image tests. Both images passed signed SMB, scheduled guide recovery, upgrade, rollback and dependency scans. The [main verification workflow](../.github/workflows/check.yml) and manual release use the same production Dockerfile and image checks.

A local amd64 build passed an upgrade and rollback using the published beta 4 multi-platform image `ghcr.io/nuvoraclient/nuvora-server@sha256:e1fe8e15a0081ada779f49a232675bf10b670fb12bd19237d5cec16805c4f0a3`. The checks preserve an active login, provider credentials, media and a favorite written under Rust. They also restore a PostgreSQL dump into a separate database and decode generated media with FFmpeg. That earlier image scan reported no matches. See the [current audit](release-audit.md) for the schema 65 findings. The separate locked Cargo inventory reported two Medium records for rsa and no High or Critical findings. Keep the inventory and scan reports with the release review.

## Cutover gates

See the [current release audit](release-audit.md) for the latest paired measurements, remaining findings and separate Android decision.

Run five measured repetitions after warm-up on one host, with identical data, 2 CPU cores and 1 GiB per server. Measure PostgreSQL separately. Compare median completion, p95 latency, CPU, idle and peak RSS for 2.6M M3U entries, 100k channels, 500k movies, 100k series, 2M episodes, 2,016,000 programmes, 100k restores and sync edits, and 1/4/8/16 viewers. Require at least 25% lower idle or large-import memory. Reject slowdowns over 10% allowing 2 ms for short requests. Verify sustained operation for eight hours.

Before releasing, require compatibility, preserved grants and private data on upgrade and rollback, both native Linux images, and zero High or Critical shipping findings. The final runtime excludes Node, Java and SQLite. Use [manual server-only publication](release.md) after reviewing the verified commit.

## Rollout and rollback

1. Record the deployed beta 4 or beta 5 image digest, configuration, media key and backup directory. Take a consistent PostgreSQL backup and verify recovery on an isolated installation. For PGlite retain the stopped source and its key separately.
2. After qualification, stop the previous server and start only the candidate against the same PostgreSQL database, media key and backup volume. Preserve the public origin and port. Allow a maintenance window for [migrations 52–65](catalog-performance.md#deployment), including the first index build. The [one-time background refresh](catalog-performance.md#automatic-library-upgrades) can contact providers as soon as the server starts, including those with automatic refresh disabled. Keep the endpoint private until the checks pass.
3. Check health, the Dashboard, an existing sign-in, a restricted profile, encrypted media, sync, an archive preview and a scheduled refresh. Review redacted logs and memory. Stop on missing data, unexpected permissions, recurrent errors or a failed gate.
4. To return from schema 65, 64, 63, 62, 61, 60, 59, 58, 57, 56, 55, 54, 53 or 52 to beta 4 or beta 5, keep the new image selected. Stop all server processes and leave PostgreSQL running. Take a fresh backup. Run the following commands with the same Compose project, private environment and volumes.

```sh
docker compose stop server
docker compose run --rm --no-deps server /srv/server rollback-catalog
```

For schemas 55 through 65 the command first drains any pending row cleanup and expands shared catalogs in a locked transaction. It requires the original media key for these catalogs, and enough free space and WAL capacity to maintain one copy per profile. It preserves current media IDs and activity. It cannot restore old device-only matches for titles that received new IDs during an upgrade. The next locked transaction checks the migration ledger and removes derived objects. If expansion succeeds and the second step fails, the expanded data remains valid on the starting schema. Retry the command before switching binaries. Wait for the schema 51 success message before selecting the pinned schema 51 image and starting the server again. If the migration never ran, no downgrade is needed. A failed downgrade must be investigated before switching images.

To return to schema 64, use `rollback-episodes`. This rebuilds the previous four-column episode index. Both directions require a maintenance window and enough space for the index build.

To return to schema 63, use `rollback-lookup`. This restores the previous title lookup for shared libraries. It keeps the assignments and all existing media.

To return to schema 62, use `rollback-indexes`. This rebuilds the two previous media indexes and restores the default pending list limits for title search. Budget disk and maintenance time for the index builds in both directions. The change leaves media identifiers, profile permissions and schedules intact.

To return to schema 61, use `rollback-schedule`. This removes the shared schedule view and the last finish time recorded on each connection. Existing timers and queue entries remain intact.

To return to schema 60, use `rollback-progress`. This removes the job counters and timestamps. Wait for any running refresh to finish before stopping the service.

To return only to schema 59, run `rollback-recovery`. Any rollback below schema 60 removes unresolved activity and setting references. Save a configuration backup first. Older versions cannot read v3 files, so preserve the database copy as well.

To return only to schema 58, run `rollback-search`. This removes personal comparison records and restores the parent search indexes. PostgreSQL can reuse valid partition indexes. Allow time and disk for missing indexes and the exact key rebuild. To return only to schema 57, use `rollback-keys`. This replaces the lookup index and restores text encoding for unclaimed encrypted uploads without expanding shared catalogs. Allow time and space for index creation. To return only to schema 56, use `rollback-rebuild`. To return only to schema 55, use `rollback-upgrade`. To return only to schema 54, substitute `rollback-storage` for `rollback-catalog` above. Keep the current server image selected until this succeeds. Pending encrypted upload tokens are discarded. Submit those uploads again after startup.

To return to schema 53, substitute `rollback-imports` for `rollback-catalog` while the current image is still selected. This restores independent playlist search text for managed rows, removes the new comparison hints and restores the prior catalog key function. Allow disk space and time for the affected rows and indexes. Verify the schema 53 success message before changing images.

To return only to the schema 52 Rust build, substitute `rollback-refresh` for `rollback-catalog` above. This removes the refresh manifest and staging index. Undated expanded shows force a comparison on the next refresh. Verify the schema 52 success message before switching binaries. Reinstalling the current version builds the manifest on the next successful catalog refresh.

A local installation can run the current `target/release/nuvora-server rollback-catalog` with its original `NUVORA_DATABASE_URL`. Reuse the same PostgreSQL database, key and backups. The same procedure applies after a PGlite transfer. Reopening an old offline copy loses subsequent edits. For damaged data, preserve the failing installation and restore the matching backup into a separate installation before switching traffic.
