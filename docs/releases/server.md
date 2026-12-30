# Nuvora Server 0.2.0-beta.5

Nuvora Server now runs as a single Rust executable. It serves the Dashboard and web bundle, manages playback and reads signed SMB shares. The Linux amd64 and arm64 runtime images no longer include Node.js or Java.

This is a server-only beta. Keep your Android installation. Connect protocol 4, sync version 5 and database migration 51 are unchanged.

In five paired tests on a Linux amd64 host, importing 2.6 million synthetic entries in 26 batches used 85.3% less peak server memory and took 12.5% less time than beta 4. Both servers had a two-CPU limit and 1 GiB of memory. PostgreSQL ran separately.

## Upgrade from server beta 4

1. Stop writes and save a verified PostgreSQL dump, the private environment including the original media key, backups and the previous deployment files. Keep the same Compose project and volumes.
2. Check the downloaded files against `SHA256SUMS`. Use the new `compose.yaml` with your existing private configuration. Check for an old `NUVORA_IMAGE` override if you use the repository Compose file.
3. Start one server against the existing database. Check `/health` and `/api/status`, reload the Dashboard and verify an existing session, playback, a saved favorite and a backup preview.

If you ran beta 4 locally with embedded PGlite, first [transfer an offline copy to PostgreSQL](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/rust-migration.md#rehearsing-pglite-transfer). Keep the original home and key.

## Rollback

Stop beta 5 before starting [server beta 4](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.4) with the same PostgreSQL database and media key. Both use schema 51. If recovery from a dump is necessary, restore into a separate empty database and verify it before switching. Changes since the dump are absent from that copy.

The [migration guide](https://github.com/NuvoraClient/nuvora/blob/server-v0.2.0-beta.5/docs/rust-migration.md) covers verification, maintenance commands and measured memory use on synthetic workloads.
