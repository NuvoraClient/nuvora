# Nuvora Server Rust migration

The production server remains beta 4 (reference commit `d10573c`). Rust is an incomplete candidate for a server-only beta 5. Keep the existing release available for rollback. Do not connect both binaries to a writable library.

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

| Milestone | Current evidence | Remaining gate |
| --- | --- | --- |
| 1. Baseline | Captured OpenAPI and SQL fixtures | Paired behavior and constrained reference measurements |
| 2. Foundation | Rust workspace, Axum, health, startup and shutdown | Correlated query diagnostics verified during restore failure. Verify sustained load |
| 3. Database | All 51 scripts, advisory lock and offline transfer | Populated versions 1–51 and embedded rollback passed. Verify large installations |
| 4. Accounts | Setup, sign-in, refresh replay, pairing, restart, owner recovery | Owner transfer, concurrent reset and upgrade checks passed. Repeat in candidate images |
| 5. Administration | Profiles, grants, devices, appearance templates, audit and overview | Profile options, sync settings, policy templates and provider assignments tested. Exercise concurrent edits |
| 6. Library | Home shelves, search, versions, paging, episodes, favorites and progress | Opt-in provider progress verified. Repeat at scale |
| 7. IPTV | Quick and staged encrypted streams, manual publication, refresh, sections and playlist order | Managed refresh and credentialed artwork tested privately. Repeat at scale |
| 8. Guide | Streamed programme records, schedules, overrides, artwork, channels, groups, search and paging | XMLTV tested privately. Qualify replay and scale |
| 9. Integrations | Connection administration, assigned HTTP catalogs, scheduled XMLTV, visibility and direct client activity | External account, caption and metadata coverage |
| 10. SMB | Native private signed Samba scan, refresh, opaque relay, byte ranges and revocation | Signed IPv4 and IPv6, large offsets and active revocation passed. NAS hardware and long transfers remain |
| 11. Playback | Direct reservations, account and provider capacity, pause, history, capture, episodes and replay checks | HTTP, HLS, DASH and SMB tested privately. Verify replay and revocation under load |
| 12. Sync | Version 5, earlier writers, leases, settings and authenticated WebSocket | Cross-device soak, upgrade and bulk edits |
| 13. Backups | Four original scenarios against Rust with PostgreSQL 18, v1/v2 files, family mapping, rollback and retention | Interrupted restore, restart and retry passed. Large restore measurement pending |
| 14. Dashboard | Production HTML, compressed assets, Chrome suite and all seven Android HTTPS contracts | Physical client and external provider checks |
| 15. Performance | Paired 100k import and search at c163f79 | Full workloads and eight-hour soak on feature-complete builds |
| 16. Release | Local amd64 image, runtime and dependency scans, disposable beta 4 → Rust → beta 4 rollback | Native arm64, release rebuild, full gates and cutover |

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

### Preliminary amd64 results

For the candidate at `c163f79`, the medians of five measured 100,000-channel runs against compiled beta 4 on Node 24 were as follows. The Rust build used Linux GNU libraries. One slower Rust sample overlapped image building. Repeat on the release build before cutover.

| Metric | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| Idle RSS, KiB | 131696 | 19732 | −85.02% |
| Peak through import, KiB | 263588 | 51832 | −80.34% |
| Import elapsed, ms | 5511 | 4671 | −15.24% |
| Import CPU, ms | 1482 | 503 | −66.06% |
| Search p95, ms | 3.81 | 3.09 | −18.90% |

### Mixed import on amd64

A single 2.6 million entry upload to beta 4 returned HTTP 408. The paired comparison below used 26 consecutive 100,000-entry uploads per fresh database. SQL checks verified 100,000 channels, 500,000 movies and 2 million episodes in 100,000 series for every run. The GNU candidate at `df8cc7d` met the memory and regression thresholds in this workload. The playback soak ran concurrently in a separate cgroup. Some early repetitions overlapped correctness tests. This comparison excludes the single-upload case.

| Median of five measured runs after warm-up | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| Idle RSS, KiB | 132044 | 19724 | −85.06% |
| Peak through import, KiB | 350336 | 51576 | −85.28% |
| Import elapsed, ms | 178651 | 162635 | −8.96% |
| Import CPU, ms | 35977 | 17210 | −52.16% |
| Search p95, ms | 1352.31 | 1383.11 | +2.28% |
| PostgreSQL size, bytes | 2399835839 | 2402563775 | +0.11% |

A separate single Rust upload at the same revision completed in 156.095 s, with 51,516 KiB peak RSS. This was one diagnostic run. SQL checks confirmed all rows and series. Search p95 was 1,819.64 ms while other builds ran. Do not compare that sample with the paired medians.

### Guide, archives and sync

The five-run `--suite` comparison at `df8cc7d` passed every threshold. A separate small smoke run flagged slow preview. Investigation traced substantial one-time memory use to compiling the frozen JSON Schemas. Updating the validator from 0.33 to 0.68 with the same schemas reduced isolated archive and sync initialization from about 191 MiB to 14 MiB total RSS in a temporary debug probe. In a repeat of the small suite with five measured pairs, median preview time for 10,000 rows was 271 ms on Node and 187 ms on Rust, with high-water RSS through preview of 197112 and 51668 KiB respectively.

| Median elapsed time, ms | Node | Rust | Change |
| --- | ---: | ---: | ---: |
| 2,016,000 programmes | 33271 | 31706 | −4.70% |
| Guide page p95 | 2.89 | 2.27 | −21.45% |
| Preview of 100,000 activity records | 1790 | 1129 | −36.93% |
| Restore and recovery archive | 6097 | 5344 | −12.35% |
| 100,000 sync edits | 24503 | 13927 | −43.16% |
| 50-edit sync batch p95 | 14.42 | 7.91 | −45.15% |
| Search p95 at 16 viewers | 9.07 | 6.69 | −26.24% |
| Heartbeat p95 at 16 viewers | 5.67 | 2.29 | −59.61% |

## Cutover gates

Run five measured repetitions after warm-up on one host, with identical data, 2 CPU cores and 1 GiB per server. Measure PostgreSQL separately. Compare median completion, p95 latency, CPU, idle and peak RSS for 2.6M M3U entries, 100k channels, 500k movies, 100k series, 2M episodes, 2,016,000 programmes, 100k restores and sync edits, and 1/4/8/16 viewers. Require at least 25% lower idle or large-import memory. Reject slowdowns over 10% allowing 2 ms for short requests. Verify sustained operation for eight hours.

Keep Node as the default until the complete suite passes, grants and private data survive upgrade and rollback, both native Linux amd64 and arm64 images pass, and no High or Critical shipping findings remain. The final runtime must exclude Node, Java and the SQLite workaround. Do not publish automatically.
