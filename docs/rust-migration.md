# Nuvora Server Rust migration

The production server remains beta 4 (reference commit `d10573c`). Rust is an incomplete candidate for a server-only beta 5. Keep the existing release available for rollback. Do not connect both binaries to a writable library.

## Development

Install Rust 1.101.0 with rustfmt and Clippy, Node 24, npm, OpenSSL and Docker. Run `npm ci`. For Podman set `CONTAINER_ENGINE=podman`. From the repository root use these commands.

- `npm run dev:rust` starts a local server on loopback with a disposable PostgreSQL 18 container. Stop with Ctrl+C. Its key, files and database are temporary.
- `npm run test:rust` runs workspace tests and separate disposable HTTP and transfer checks. Use `npm run test:parity` to repeat the HTTP scenarios on beta 4 as well.
- `cargo fmt --all --check` and `cargo clippy --workspace --all-targets --locked` check Rust. Use `bash infrastructure/rust-postgres.sh node tests/rust-contract.ts --node` for the matching beta 4 HTTP run. Run `npm run check` for the reference, clients and baseline fixtures.
- For persistent experiments use a dedicated empty database and a private random 32-byte hexadecimal media key. Set NUVORA_DATABASE_URL, NUVORA_MEDIA_KEY and NUVORA_HOME and run `cargo run --locked -p nuvora-server`. Protect the environment. A non-loopback bind also requires NUVORA_ORIGIN and a private setup code at least 24 characters long.

Inspect the candidate's /api/openapi.json for currently registered HTTP operations. Each registration uses the matching request schema from the captured contract. The reference has 174 operations on 145 paths. Registration alone does not certify parity. Cover the sync WebSocket, static assets and the schema endpoint separately.

## Rehearsing PGlite transfer

Use only a trusted, stopped installation. Make a private offline copy of the entire home, including database, media.key and backups. Keep the original and its matching release intact. The utility copies the database again to a private temporary directory, upgrades that copy, then uses PGlite pg_dump to import data into a fresh PostgreSQL schema in a transaction. Allow temporary disk space and memory for a full SQL export. This utility buffers the dump.

Set NUVORA_MEDIA_KEY from the copied media.key without printing it. Set NUVORA_DATABASE_URL to an empty dedicated PostgreSQL database and run `npm run transfer:pglite -- /path/to/offline-copy`. The destination must have an empty public schema. Table counts and sequence states are checked before commit. Keep using the same key and preserve the copied backups directory in the new server home. Verify account access, private media playback and scheduled backup recovery before accepting a transfer. Do not switch a live installation to the candidate yet.

For the Rust maintenance CLI stop the server, retain the same database environment, and use `nuvora-server recover-owner OWNER` or `nuvora-server transfer-owner OWNER MEMBER`. Enter passwords only at the private prompts. These commands require a current schema.

## Compatibility matrix

| Milestone | Current evidence | Remaining gate |
| --- | --- | --- |
| 1. Baseline | Captured OpenAPI and SQL fixtures | Paired behavior and constrained reference measurements |
| 2. Foundation | Rust workspace, Axum, health, startup and shutdown | Qualify slow-query aggregation and load |
| 3. Database | All 51 scripts, advisory lock and offline transfer | Populated upgrade matrix and full library transfer rehearsal |
| 4. Accounts | Setup, sign-in, refresh replay, pairing, restart, owner recovery | Owner transfer verified. Concurrent limits and full upgrade checks pending |
| 5. Administration | Profiles, grants, devices, appearance templates, audit and overview | Profile options, sync settings and policy templates tested. Provider assignment remains |
| 6. Library | Home shelves, search, versions, paging, episodes, favorites and progress | Provider progress reports |
| 7. IPTV | Quick and staged encrypted streams, manual publication, refresh, sections and playlist order | Managed refresh and credentialed artwork |
| 8. Guide | Streamed programme records, schedules, overrides, artwork, channels, groups, search and paging | Provider XMLTV parsing, replay qualification and scale |
| 9. Integrations | Pending | All assigned providers and addon resources |
| 10. SMB | Pending | Signed read-only native client with private Samba fixture |
| 11. Playback | Direct reservations, account and provider capacity, pause, history, capture, episodes and replay checks | Managed sources, proxy, ranges, playback revocation under load |
| 12. Sync | Version 5, earlier writers, leases, settings and authenticated WebSocket | Cross-device soak, upgrade and bulk edits |
| 13. Backups | Pending | v1/v2 interoperability, restore, scheduling and rollback |
| 14. Dashboard | Production HTML, Brotli and gzip assets and cache headers | Chrome and Android HTTPS contracts |
| 15. Performance | Pending | Paired workloads and eight-hour soak |
| 16. Release | Pending | Both CPU architectures, scans, rollback and cutover |

## Cutover gates

Run five measured repetitions after warm-up on one host, with identical data, 2 CPU cores and 1 GiB per server. Measure PostgreSQL separately. Compare median completion, p95 latency, CPU, idle and peak RSS for 2.6M M3U entries, 100k channels, 500k movies, 100k series, 2M episodes, 2,016,000 programmes, 100k restores and sync edits, and 1/4/8/16 viewers. Require at least 25% lower idle or large-import memory. Reject slowdowns over 10% allowing 2 ms for short requests. Verify sustained operation for eight hours.

Keep Node as the default until the complete suite passes, grants and private data survive upgrade and rollback, both native Linux amd64 and arm64 images pass, and no High or Critical shipping findings remain. The final runtime must exclude Node, Java and the SQLite workaround. Do not publish automatically.
