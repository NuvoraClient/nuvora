# Nuvora Server Rust migration

The production server remains beta 4 (reference commit `d10573c`). Rust implements the beta 4 API for a server-only beta 5 candidate. Native arm64 qualification and cutover are pending. Keep the existing release available for rollback. Do not connect both binaries to a writable library.

## Development

Install Rust 1.101.0 with rustfmt and Clippy, Node 24, npm, pkg-config, OpenSSL development headers and Docker. Run `npm ci`. For Podman set `CONTAINER_ENGINE=podman`. From the repository root use these commands.

- `npm run local:rust` on Linux starts PostgreSQL 18 in a dedicated named volume and runs the candidate at http://127.0.0.1:8787. Requires Bash, flock and openssl. The local launcher also detects Cargo under ~/.cargo/bin and uses Podman if Docker is absent. Without OpenSSL headers it builds the locked OpenSSL source using a C toolchain, make and Perl. The container image still links the Alpine libraries. Use Ctrl+C to stop it. Run the same command to resume. Keep the private directory under `$XDG_DATA_HOME/nuvora-rust` (default `~/.local/share/nuvora-rust`) together with the PostgreSQL volume shown on startup. It holds the volume identifier, encryption key, database password and backups. Keep using the same container engine. Set NUVORA_RUST_HOME to choose a separate empty directory and NUVORA_PORT to change the port. Never point it at a production home.
- `npm run dev:rust` starts a local server on loopback with a disposable PostgreSQL 18 container. Stop with Ctrl+C. Its key, files and database are temporary.
- `npm run test:rust` runs workspace tests and separate disposable HTTP and transfer checks. Use `npm run test:parity` for the paired reference, rollback on PostgreSQL and after PGlite transfer, all 51 historical upgrade boundaries, a database disconnect during restore and the original connected, profile, session, sync and client version tests over HTTP. The profile fixture uses a private LAN interface when available. Inspect the skip count.
- `cargo fmt --all --check` and `cargo clippy --workspace --all-targets --locked` check Rust. Use `bash infrastructure/rust-postgres.sh node tests/rust-contract.ts --node` for the matching beta 4 HTTP run. Run `npm run check` for the reference, clients and baseline fixtures.
- On Linux with Podman, build the signed test share once with `podman build -t localhost/nuvora-test-samba:latest -f infrastructure/Dockerfile.samba-test - </dev/null`. Run `npm run test:providers`. The test uses an internal network, an empty temporary share, throwaway keys and PostgreSQL 18. A synthetic HTTP service checks gzip feeds, WebDAV, Plex, Jellyfin tracks, HLS, DASH, artwork revocation, Xtream episode caching, Stalker registration, addon restrictions and metadata. Add `-- --ipv6` on a dual-stack Podman host to exercise SMB over a private IPv6 address. Both modes check signed requests crossing 4 GiB on a sparse file and interruption of a paused reader when the connection is disabled. Add `-- --schedule` to verify the server retries a failed guide independently after a timer tick. It needs the local `docker.io/library/postgres:18` and `docker.io/library/node:24-bookworm-slim` images. Node drives HTTP requests from a separate container.
- `npm run e2e:rust` runs the Dashboard and playback suite in headless Chrome with FFmpeg. It builds the beta 5 Dashboard under dist/rust-web and leaves the reference bundle alone. Plex authorization is simulated in the browser.
- `npm run test:android:rust` runs Android ServerContractTest against Rust over local HTTPS using the Android development toolchain. Its separate debug build uses synthetic provider replies and disallows that feature in release builds. Use NUVORA_GRADLE_OFFLINE=1 with a populated Gradle cache.
- `npm run image:rust` builds a local Alpine image from the locked workspace on native Linux amd64 or arm64. The runtime uses distribution OpenSSL and musl, the Rust executable and static Dashboard. The image check verifies the non-root user and excludes Java, Node and SQLite. Scan both the image and dist/rust-sbom.cdx.json. The latter includes Cargo packages for the target, including transitive dependencies that may only be used by build tools. To run the private integration suite against the image on Podman use `NUVORA_TEST_IMAGE=localhost/nuvora-server:rust-candidate bash infrastructure/rust-providers.sh --schedule`.
- For persistent experiments use a dedicated empty database and a private random 32-byte hexadecimal media key. Set NUVORA_DATABASE_URL, NUVORA_MEDIA_KEY and NUVORA_HOME and run `cargo run --locked -p nuvora-server`. Protect the environment. A non-loopback bind also requires NUVORA_ORIGIN and a private setup code at least 24 characters long.

Inspect the candidate's /api/openapi.json for currently registered HTTP operations. The paired suite compares the registered paths and schemas against all 174 reference operations on 145 paths. Registration alone does not certify parity. Cover the sync WebSocket, static assets and the schema endpoint separately.

## Rehearsing PGlite transfer

Use only a trusted, stopped installation. Make a private offline copy of the entire home, including database, media.key and backups. Keep the original and its matching release intact. The utility copies the database again to a private temporary directory, upgrades that copy, then uses PGlite pg_dump to import data into a fresh PostgreSQL schema in a transaction. Allow temporary disk space and memory for a full SQL export. This utility buffers the dump.

For a new local candidate on Linux, run `npm run local:rust -- --from-pglite /path/to/offline-copy`. The launcher copies the media key and backups, runs the transfer and opens the server on loopback. On subsequent starts use `npm run local:rust` without arguments. A transfer into a pre-existing local installation is refused. To rehearse alongside another local installation, use a different NUVORA_RUST_HOME and port.

For a separately managed database, set NUVORA_MEDIA_KEY from the copied media.key without printing it. Set NUVORA_DATABASE_URL to an empty dedicated PostgreSQL database and run `npm run transfer:pglite -- /path/to/offline-copy`. The destination must have an empty public schema. Table counts and sequence states are checked before commit. Keep using the same key and preserve the copied backups directory in the new server home. Verify account access, private media playback and scheduled backup recovery before accepting a transfer. Do not switch a live installation to the candidate yet.

For the Rust maintenance CLI stop the server, retain the same database environment, and use `nuvora-server recover-owner OWNER` or `nuvora-server transfer-owner OWNER MEMBER`. Enter passwords only at the private prompts. These commands require a current schema.

## Compatibility matrix

| Milestone | Evidence from synthetic installations |
| --- | --- |
| 1. Baseline | Beta 4 OpenAPI snapshot, all 174 HTTP operations on 145 paths, SQL and validation schema checks |
| 2. Foundation | Health, startup, shutdown, request IDs and slow query correlation without user data |
| 3. Database | All 51 populated upgrade boundaries, advisory lock, PGlite transfer, login and restart |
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
| 16. Release | Native amd64 Alpine image and scans, emulated arm64 contracts, beta 4 rollback |

These checks use synthetic providers and files. They do not certify physical NAS models, playback on physical Android hardware or external accounts.

## Reproduce the measurements

Use Linux with a systemd user session and cgroup v2. The harness verifies 2 CPUs and 1 GiB per server. PostgreSQL 18 runs outside that scope. Each run uses a fresh database and private server directory. Process order alternates and the first pair warms up both servers. A gate run requires five measured repetitions. Check the JSON failures array for each run. The gate evaluates the median for each metric and allows 2 ms for short requests.

| Command | Workload |
| --- | --- |
| `npm run bench:rust -- 100000 5 --gate` | Sign in, idle, import 100,000 channels and measure 50 searches after five warm-up searches |
| `npm run bench:rust -- 2600000 5 --batch --gate` | Import 26 successive batches. Verify 100,000 channels, 500,000 movies and 2 million episodes in 100,000 series |
| `npm run bench:rust -- 2600000 1 --rust-only` | Exercise a single Rust upload without producing paired results |
| `npm run bench:rust -- 100000 5 --suite --gate` | Add 1, 4, 8 and 16 viewers, 2,016,000 programmes, 100,000 restored activity rows and 100,000 sync edits |
| `npm run soak:rust` | Run for eight hours. Rotate 1, 4, 8 and 16 synthetic sessions through direct playback, searches, heartbeats and release. Verify no leftover reservations after each round |

Soak sessions have a ten-hour lifetime in the disposable database. No media is downloaded. Record storage separately. Each peak RSS is the lifetime high-water mark at that point, including setup. CPU time comes from the server cgroup. The guide test uses 4,000 channels and 504 programmes per channel. Run the paired workloads sequentially on an otherwise idle host for release qualification.

### Linux amd64 results

The [complete median report](rust-benchmarks.json) compares release-mode GNU Rust at `6359a99` with compiled beta 4 on Node 24. Both gates passed. The measured servers ran sequentially against separate fresh databases on one host. Two low-rate soak fixtures ran concurrently under separate limits. The results measure server memory and CPU. PostgreSQL and load generators are outside those limits.

| Mixed library, 26 uploads of 100,000 entries | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| Idle RSS, KiB | 131876 | 19732 | −85.04% |
| Peak RSS through import, KiB | 357872 | 51892 | −85.50% |
| Import elapsed, ms | 178988 | 161472 | −9.79% |
| Import CPU, ms | 35940 | 17216 | −52.10% |
| Search p95, ms | 1357.01 | 1350.96 | −0.45% |
| PostgreSQL size, bytes | 2399819455 | 2402588351 | +0.12% |

The beta 4 single-upload attempt returned HTTP 408. Rust completed a separate single upload of all 2.6 million entries in 165.964 seconds with 51,720 KiB peak RSS. That diagnostic run overlapped a cross-build. Only the batched results support a paired comparison. SQL checks verified all media counts and the number of distinct series. Mixed-library search still takes about 1.35 seconds at p95 on both servers.

| Extended workload, 100,000 channels | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| Idle RSS, KiB | 132428 | 19628 | −85.18% |
| Peak RSS through import, KiB | 270292 | 51904 | −80.80% |
| Peak RSS through sync, KiB | 367984 | 51904 | −85.90% |
| Import elapsed, ms | 5173 | 4302 | −16.84% |
| 2,016,000 programmes, ms | 32471 | 31321 | −3.54% |
| Guide page p95, ms | 2.45 | 2.22 | −9.39% |
| Preview of 100,000 activity rows, ms | 1713 | 976 | −43.02% |
| Restore and recovery archive, ms | 6168 | 5298 | −14.11% |
| 100,000 sync edits, ms | 24327 | 13720 | −43.60% |
| Sync batch p95, ms | 14.18 | 7.86 | −44.57% |
| Search p95 at 16 viewers, ms | 8.76 | 6.57 | −25.00% |
| Heartbeat p95 at 16 viewers, ms | 4.37 | 2.26 | −48.28% |

A smaller test exposed high first-use memory and latency while the validator compiled the frozen schemas. Updating jsonschema from 0.33 to 0.68 retained the same schema checks. Five measured 10,000-row pairs then showed 187 ms median preview time in Rust and 271 ms in Node.

### Eight-hour soak

The updated GNU release build at `6359a99` completed 1,910 rounds in the eight-hour test on a 100,000-channel library. The fixture reserved and started 13,838 synthetic playbacks and issued five searches and heartbeats per playback. It verified an empty playback table after every round. This exercises authorization and session handling without transferring media bytes.

| Sample | RSS, KiB |
| --- | ---: |
| First round end | 22616 |
| Highest round end | 22984 |
| Last round end | 13864 |
| Process high-water mark through initial import | 52656 |

The earlier build at `df8cc7d` also completed its eight-hour run, with 1,911 clean rounds. The two runs overlapped. Neither constitutes continuous playback from an external provider or physical NAS.

### Platform evidence

The amd64 Alpine image `70adf827793c` passed signed SMB and provider checks including the scheduled XMLTV retry. Grype with the December 28 database reported no image matches. The separate Cargo inventory flagged two Medium rsa records and no High or Critical records.

The cross-built aarch64 musl executable ran under QEMU 8.2.2 with Alpine 3.24.4 libraries. HTTP and PostgreSQL checks passed, including all 51 populated upgrades, both rollback paths, interrupted restore, four backup scenarios and the 69 original workflow checks. A generic scan of the initial sysroot flagged musl. After including Alpine's signed release package, Grype identified Alpine 3.24.4 and reported no sysroot matches. The ARM64 Cargo inventory had the same two Medium records. Run the native image workflow on both architectures before publishing.

## Cutover gates

Run five measured repetitions after warm-up on one host, with identical data, 2 CPU cores and 1 GiB per server. Measure PostgreSQL separately. Compare median completion, p95 latency, CPU, idle and peak RSS for 2.6M M3U entries, 100k channels, 500k movies, 100k series, 2M episodes, 2,016,000 programmes, 100k restores and sync edits, and 1/4/8/16 viewers. Require at least 25% lower idle or large-import memory. Reject slowdowns over 10% allowing 2 ms for short requests. Verify sustained operation for eight hours.

Keep Node as the default until the complete suite passes, grants and private data survive upgrade and rollback, both native Linux amd64 and arm64 images pass, and no High or Critical shipping findings remain. The final runtime must exclude Node, Java and the SQLite workaround. Do not publish automatically.

## Rollout and rollback

1. Record the beta 4 image digest, configuration, media key and backup directory. Take a consistent PostgreSQL backup and verify recovery on an isolated installation. For PGlite retain the stopped source and its key separately.
2. After qualification, stop beta 4 and start only the candidate against the same PostgreSQL schema, media key and backup volume. Preserve the public origin and port. Keep the endpoint private until the checks pass.
3. Check health, the Dashboard, an existing sign-in, a restricted profile, encrypted media, sync, an archive preview and a scheduled refresh. Review redacted logs and memory. Stop on missing data, unexpected permissions, recurrent errors or a failed gate.
4. For rollback, stop Rust before restarting the pinned beta 4 image. Both programs use schema 51. Use the same PostgreSQL database and key so accepted edits survive. A PGlite migration can roll back to beta 4 on PostgreSQL too. Reopening an earlier offline copy discards later edits unless reconciled first. If data is damaged, preserve the failing instance for diagnosis and restore the matched backup into a separate installation before switching traffic.
