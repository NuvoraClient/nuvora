# Nuvora Server Rust migration

The production server remains beta 4 (reference commit `d10573c`). Rust is an incomplete candidate for a server-only beta 5. Keep the existing release available for rollback. Do not connect both binaries to a writable library.

## Development

Install Rust 1.101.0 with rustfmt and Clippy, Node 24, npm, pkg-config, OpenSSL development headers and Docker. Run `npm ci`. For Podman set `CONTAINER_ENGINE=podman`. From the repository root use these commands.

- `npm run dev:rust` starts a local server on loopback with a disposable PostgreSQL 18 container. Stop with Ctrl+C. Its key, files and database are temporary.
- `npm run test:rust` runs workspace tests and separate disposable HTTP and transfer checks. Use `npm run test:parity` for the paired reference, rollback on PostgreSQL and after PGlite transfer, all 51 historical upgrade boundaries and the original connected, profile, session, sync and client version tests over HTTP. The profile fixture uses a private LAN interface when available. Inspect the skip count.
- `cargo fmt --all --check` and `cargo clippy --workspace --all-targets --locked` check Rust. Use `bash infrastructure/rust-postgres.sh node tests/rust-contract.ts --node` for the matching beta 4 HTTP run. Run `npm run check` for the reference, clients and baseline fixtures.
- On Linux with Podman, build the signed test share once with `podman build -t localhost/nuvora-test-samba:latest -f infrastructure/Dockerfile.samba-test - </dev/null`. Run `npm run test:providers`. The test uses an internal network, an empty temporary share, throwaway keys and PostgreSQL 18. A synthetic HTTP service checks gzip feeds, WebDAV, Plex, Jellyfin tracks, HLS, DASH, artwork revocation, Xtream episode caching, Stalker registration, addon restrictions and metadata. Add `-- --schedule` to verify the server retries a failed guide independently after a timer tick. It needs the local `docker.io/library/postgres:18` and `docker.io/library/node:24-bookworm-slim` images. Node drives HTTP requests from a separate container.
- `npm run e2e:rust` runs the Dashboard and playback suite in headless Chrome with FFmpeg. It builds the beta 5 Dashboard under dist/rust-web and leaves the reference bundle alone. Plex authorization is simulated in the browser.
- `npm run test:android:rust` runs Android ServerContractTest against Rust over local HTTPS using the Android development toolchain. Its separate debug build uses synthetic provider replies and disallows that feature in release builds. Use NUVORA_GRADLE_OFFLINE=1 with a populated Gradle cache.
- `npm run image:rust` builds a local Alpine image from the locked workspace on native Linux amd64 or arm64. The runtime uses distribution OpenSSL and musl, the Rust executable and static Dashboard. The image check verifies the non-root user and excludes Java, Node and SQLite. Scan both the image and dist/rust-sbom.cdx.json. The latter includes Cargo packages for the target, including transitive dependencies that may only be used by build tools. To run the private integration suite against the image on Podman use `NUVORA_TEST_IMAGE=localhost/nuvora-server:rust-candidate bash infrastructure/rust-providers.sh --schedule`.
- For persistent experiments use a dedicated empty database and a private random 32-byte hexadecimal media key. Set NUVORA_DATABASE_URL, NUVORA_MEDIA_KEY and NUVORA_HOME and run `cargo run --locked -p nuvora-server`. Protect the environment. A non-loopback bind also requires NUVORA_ORIGIN and a private setup code at least 24 characters long.

Inspect the candidate's /api/openapi.json for currently registered HTTP operations. The paired suite compares the registered paths and schemas against all 174 reference operations on 145 paths. Registration alone does not certify parity. Cover the sync WebSocket, static assets and the schema endpoint separately.

## Rehearsing PGlite transfer

Use only a trusted, stopped installation. Make a private offline copy of the entire home, including database, media.key and backups. Keep the original and its matching release intact. The utility copies the database again to a private temporary directory, upgrades that copy, then uses PGlite pg_dump to import data into a fresh PostgreSQL schema in a transaction. Allow temporary disk space and memory for a full SQL export. This utility buffers the dump.

Set NUVORA_MEDIA_KEY from the copied media.key without printing it. Set NUVORA_DATABASE_URL to an empty dedicated PostgreSQL database and run `npm run transfer:pglite -- /path/to/offline-copy`. The destination must have an empty public schema. Table counts and sequence states are checked before commit. Keep using the same key and preserve the copied backups directory in the new server home. Verify account access, private media playback and scheduled backup recovery before accepting a transfer. Do not switch a live installation to the candidate yet.

For the Rust maintenance CLI stop the server, retain the same database environment, and use `nuvora-server recover-owner OWNER` or `nuvora-server transfer-owner OWNER MEMBER`. Enter passwords only at the private prompts. These commands require a current schema.

## Compatibility matrix

| Milestone | Current evidence | Remaining gate |
| --- | --- | --- |
| 1. Baseline | Captured OpenAPI and SQL fixtures | Paired behavior and constrained reference measurements |
| 2. Foundation | Rust workspace, Axum, health, startup and shutdown | Qualify slow-query aggregation and load |
| 3. Database | All 51 scripts, advisory lock and offline transfer | Populated versions 1–51 and embedded rollback passed. Verify large installations |
| 4. Accounts | Setup, sign-in, refresh replay, pairing, restart, owner recovery | Owner transfer, concurrent reset and upgrade checks passed. Repeat in candidate images |
| 5. Administration | Profiles, grants, devices, appearance templates, audit and overview | Profile options, sync settings, policy templates and provider assignments tested. Exercise concurrent edits |
| 6. Library | Home shelves, search, versions, paging, episodes, favorites and progress | Opt-in provider progress verified. Repeat at scale |
| 7. IPTV | Quick and staged encrypted streams, manual publication, refresh, sections and playlist order | Managed refresh and credentialed artwork tested privately. Repeat at scale |
| 8. Guide | Streamed programme records, schedules, overrides, artwork, channels, groups, search and paging | XMLTV tested privately. Qualify replay and scale |
| 9. Integrations | Connection administration, assigned HTTP catalogs, scheduled XMLTV, visibility and direct client activity | External account, caption and metadata coverage |
| 10. SMB | Native private signed Samba scan, refresh, opaque relay, byte ranges and revocation | Large-file soak, IPv6 and NAS hardware |
| 11. Playback | Direct reservations, account and provider capacity, pause, history, capture, episodes and replay checks | HTTP, HLS, DASH and SMB tested privately. Verify replay and revocation under load |
| 12. Sync | Version 5, earlier writers, leases, settings and authenticated WebSocket | Cross-device soak, upgrade and bulk edits |
| 13. Backups | Four original scenarios against Rust with PostgreSQL 18, v1/v2 files, family mapping, rollback and retention | Large restore, restart and outage rehearsal |
| 14. Dashboard | Production HTML, compressed assets, Chrome suite and all seven Android HTTPS contracts | Physical client and external provider checks |
| 15. Performance | Paired 100k import and search at c163f79 | Full workloads and eight-hour soak on feature-complete builds |
| 16. Release | Local amd64 image, runtime and dependency scans, disposable beta 4 → Rust → beta 4 rollback | Native arm64, release rebuild, full gates and cutover |

## Preliminary paired benchmark

On Linux with a systemd user session and cgroup v2, run `npm run bench:rust -- 100000 5`. The harness verifies the 2 CPU and 1 GiB limits for each server. It uses a separate PostgreSQL 18 container and a new database per run. It alternates process order and excludes one warm-up pair. Each server signs in, idles briefly, imports the same generated channels and answers 50 measured searches after five warm-up searches. Peak RSS is the process high-water mark through import, including setup. CPU is server time during upload. Set the first argument to 2600000 for the full mixed import. Reserve space for all runs in the disposable database container.

Linux amd64 results for the partial candidate at `05c5a3e`, compared with compiled beta 4 on Node 24, were as follows. Each cell is the median over five 100,000-channel runs.

| Metric | Node | Rust |
| --- | ---: | ---: |
| Idle RSS, KiB | 132232 | 13224 |
| Peak RSS, KiB | 255972 | 45380 |
| Import elapsed, ms | 5526 | 4743 |
| Import CPU, ms | 1506 | 501 |
| Search p95, ms | 3.73 | 3.17 |

The database was outside the measured scope. The current result excludes managed providers and scheduled backups in Rust. Repeat the full comparison before cutover.

## Cutover gates

Run five measured repetitions after warm-up on one host, with identical data, 2 CPU cores and 1 GiB per server. Measure PostgreSQL separately. Compare median completion, p95 latency, CPU, idle and peak RSS for 2.6M M3U entries, 100k channels, 500k movies, 100k series, 2M episodes, 2,016,000 programmes, 100k restores and sync edits, and 1/4/8/16 viewers. Require at least 25% lower idle or large-import memory. Reject slowdowns over 10% allowing 2 ms for short requests. Verify sustained operation for eight hours.

Keep Node as the default until the complete suite passes, grants and private data survive upgrade and rollback, both native Linux amd64 and arm64 images pass, and no High or Critical shipping findings remain. The final runtime must exclude Node, Java and the SQLite workaround. Do not publish automatically.
