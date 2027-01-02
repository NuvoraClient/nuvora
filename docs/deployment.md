# Self-hosting Nuvora Server

For the local Docker test library and SHIELD on port 18787, use [`npm run server`](local-library.md). The Compose instructions below create a separate deployment.

For the downloadable package, start with the [beta installation guide](beta-4.md). This checkout builds the Rust server and static web assets. For an earlier embedded installation, [transfer a stopped copy to PostgreSQL](rust-migration.md#rehearsing-pglite-transfer) first. The following build commands apply to a source checkout. The Compose file keeps PostgreSQL private and publishes the application on loopback by default. Run commands at the repository root with Docker Compose v2 or newer. The standalone Compose executable accepts `docker-compose` in place of `docker compose`.

1. Copy `.env.example` to a new private `.env` file and restrict its permissions to the server operator. For each blank generate a different value with `openssl rand -hex 32`. The database password must be URL-safe. Preserve the media key across deployments.
2. Run `docker compose config --quiet`, then `docker compose up -d --build`. Check `docker compose ps` and `curl -fsS http://localhost:8787/health`. Allow time for the initial migrations.
3. Open `http://localhost:8787`, enter the setup code and create the administrator. The unique database constraint prevents a second owner.
4. For a trusted HTTPS reverse proxy, set `NUVORA_ORIGIN` to the exact public origin without a trailing slash. Forward the Host header. Disable proxy buffering on playlist and TV guide uploads and match the API size and timeout limits. Keep direct access private. For direct HTTP, leave `NUVORA_ORIGIN` unset so Compose derives it from the bind address and port.

## Private LAN access for Android

Open the Dashboard at [http://localhost:8787](http://localhost:8787) on the host. To also accept connections from the SHIELD, set one entry in the existing private `.env` and recreate the server using the commands below. Use the host’s LAN IPv4 address.

```dotenv
NUVORA_HOST=192.168.1.5
```

With this example, enter `http://192.168.1.5:8787` on the SHIELD. On a TV, `localhost` points to the TV itself. Compose keeps the local Dashboard and adds the selected address on the same port. PostgreSQL stays private. Remove `NUVORA_HOST` to return to localhost only.

`NUVORA_PORT` defaults to 8787. Compose uses the host and port to derive `NUVORA_ORIGIN`, the URL used for relay streams and artwork. Set an explicit origin only if clients use a different URL, such as a reverse proxy.

Allow incoming TCP 8787 only from the SHIELD or other trusted clients. Verify the effective network rules for your container runtime. Keep the port off the public internet. HTTP can expose passwords, session tokens and media. Use HTTPS on untrusted networks. Android asks before sending credentials over HTTP. The Dashboard also warns when you enter an HTTP provider or XMLTV address. A provider’s **Allow private addresses on the server’s LAN** option controls outbound server access and is independent of this port.

## Remote access

Nuvora does not configure remote access. Arrange routing and access rules independently, for example through your own Tailscale or NetBird network. Use a single origin reachable by all Android clients for artwork, playlist relays and playback. With a trusted HTTPS proxy, preserve Host, both Set-Cookie fields and WebSocket upgrades for `/api/sync/events` and [watch parties](watch-party.md) at `/api/watch-parties/events`. Disable access logging of private URLs. Do not expose the database or uninitialized Dashboard. Verify login, artwork, playback, revocation and reconnection from each network you choose to support.

## Testing with real data via Compose

1. Keep the same Compose project, named database and backup volumes, database password and media key. Never replace an existing `.env` with the example. For a fresh install follow the initial setup above.
2. With the database running, update the application from the repository root. This restarts only Nuvora Server. Allow active edits and playback to finish first.

   ```sh
   docker compose config --quiet
   docker compose up -d --build --no-deps server
   docker compose ps
   curl -fsS http://localhost:8787/health
   ```

   On the development host using rootless Podman and standalone Compose, use the following commands.

   ```sh
   systemctl --user start podman.socket
   export DOCKER_HOST="unix://${XDG_RUNTIME_DIR}/podman/podman.sock"
   docker-compose config --quiet
   podman build --format docker -f infrastructure/Dockerfile -t localhost/nuvora-server:local .
   docker-compose up -d --no-deps --no-build --pull never --force-recreate server
   docker-compose ps
   ```

3. Check for `{"status":"ok"}` at `/health`. The operator adds real connections, grants access to a test profile and confirms when testing can start. Until then, limit deployment checks to service health and bindings. Run automated tests separately with disposable fixtures. Never point `NUVORA_TEST_DATABASE_URL` or a reset script at this database.
4. After the operator gives the go-ahead, use the agreed profile and authorized media. Check sign-in from the SHIELD, a provider refresh, guide and artwork, a short playback and resume. Respect stream limits and agree on any interruption, data changes or extra playback first. Record timings and symptoms without credentials, private URLs, viewing details or session data.
5. Keep the data in place between runs. Use `docker compose stop` and `docker compose start` if needed. Avoid `down -v`, app data wipes and database resets. Back up PostgreSQL and the media key separately before any destructive work.

## Debugging requests in Docker

For a large Xtream library, compare [source check counters and PostgreSQL measurements](catalog-performance.md#monitoring) before and after a lookup. The Dashboard’s server memory reading excludes the PostgreSQL container.

Run `docker compose logs --since=15m -f server` and reproduce the problem once. Match the response header `X-Request-Id` to `requestId` in `server_error` and `slow_database` events or `fields.request_id` in a request summary. For example, a cancelled PostgreSQL query on the guide could produce this entry.

```json
{"event":"server_error","requestId":"4e66a72f-9866-4c79-8f25-70cb3815e6db","method":"GET","route":"/api/guide","status":500,"durationMs":3012,"type":"DatabaseError","code":"57014","message":"Query cancelled or timed out"}
```

- `server_error` records HTTP 5xx failures. Look for an error code, table, column, constraint, SQL character position, upstream status, application frames and nested causes when available. `backup_failed` and `refresh_failed` cover background jobs.
- `slow_database` identifies requests that spend at least 250 ms in database calls, including successful responses. `databaseMs` sums query times as seen by the server, including waits. Concurrent queries can overlap and exceed `durationMs`. `queryCount`, `slowestMs` and `query` identify repeated work and the longest statement. `queryId` is a short hash of the SQL text generated by Nuvora. It is independent of PostgreSQL's query ID.
- For a short investigation, set `NUVORA_SLOW_QUERY_MS=50` in the private `.env` and recreate the server with `docker compose up -d --no-deps server`. Restore 250 afterward or set 0 to disable timing warnings. Older Compose files need the new environment entry under `server`.
- Nuvora uses route templates and withholds unknown error text. Request bodies, cookies, query strings, SQL values and private URLs should stay out of these events. Keep logs private and review any excerpts before sharing.

## Recover the owner password

Use a private terminal on the server host. Confirm the deployment and backup first. Replace `OWNER_USERNAME` with the existing administrator username. The command needs direct access to the current database schema. It cannot create an owner, change a member’s role or recover a missing media key.

- **Local development** — Stop the launcher and run `npm run dev -- recover-owner OWNER_USERNAME` from the same user account with the original `NUVORA_RUST_HOME` and container engine. The launcher starts only the database for maintenance.
- **Separate PostgreSQL installation** — Stop the service, keep its `NUVORA_DATABASE_URL` and run `target/release/nuvora-server recover-owner OWNER_USERNAME` from the matching built checkout.
- **Compose** — Leave PostgreSQL running. Run `docker compose stop server`, then `docker compose run --rm --no-deps server /srv/server recover-owner OWNER_USERNAME`.

Enter the new password twice at the hidden prompts. Use 12–256 characters. Never put passwords in command arguments. Recovery invalidates all owner sessions and pairing codes and records an `owner_recovery` audit event. Member sessions remain active.

Restart with `npm run dev`, `npm start` or `docker compose start server` as appropriate. Sign in with the new password and verify Dashboard access. If recovery fails, check the username, database and release version before retrying.

## Transfer ownership

Use this procedure when an existing active member will take over the server. Verify both identities, arrange a private console session and make a backup first. Stop the application and use the same release and database as for owner recovery.

1. Run `npm run dev -- transfer-owner OWNER_USERNAME MEMBER_USERNAME` for local development or `target/release/nuvora-server transfer-owner OWNER_USERNAME MEMBER_USERNAME` for a separate PostgreSQL installation. With Compose use `docker compose run --rm --no-deps server /srv/server transfer-owner OWNER_USERNAME MEMBER_USERNAME`.
2. Check both names in the prompt. The current owner enters their password. The incoming owner enters a new password twice. It must differ from both current passwords.
3. Restart the application. Check the incoming owner can access Dashboard and the former owner can sign in as a regular member. Each retains their own library.

The operation clears the incoming owner’s theme lock, group membership and device limit and grants playlist imports. It signs both accounts out, invalidates pairing codes and records an `ownership_transfer` audit event. A failed database write rolls back the entire change.

## Backups and upgrades

For development recovery, stop writes with `docker compose stop server`, then run `docker compose exec -T db pg_dump -U nuvora -Fc nuvora > nuvora.dump` in a private location. Store the encrypted media key backup separately. Dumps include account hashes and session records. Never share them. Restart with `docker compose start server`.

Rehearse restores in an isolated project with an empty database. Start only the database and pipe the dump into `docker compose exec -T db pg_restore -U nuvora -d nuvora --exit-on-error --single-transaction`. Use the original media key and revoke restored sessions before reconnecting clients. Verify accounts and playback. For example, while the restored app is stopped, run `docker compose exec -T db psql -v ON_ERROR_STOP=1 -U nuvora -d nuvora -c 'DELETE FROM sessions'` against the isolated restore. Check that the signed-in device list starts fresh. This signs out every restored login.

Keep the previous image, Compose file, environment and verified database backup. The server image includes Dashboard and web. No component checks for server upgrades. Download the chosen `server-v<version>` release, verify the files against its `SHA256SUMS` and review the Compose diff. Preserve the project name, private environment, media key, volumes and network bindings. The packaged Compose file pins its image directly. For a source checkout check any `NUVORA_IMAGE` override. With the packaged Compose file run `docker compose config --quiet`, `docker compose pull server` and `docker compose up -d --no-deps server`. For a source checkout rebuild the server instead.

Startup migrates PostgreSQL from schema 51 (beta 4 or beta 5) to schema 65. Allow time and disk headroom for [catalog index creation](catalog-performance.md#deployment). Schema 58 rebuilds the shared title key index and scans existing media for progress before the server starts accepting requests. Schema 59 rebuilds the exact key index to support keys prepared during ingestion and keeps existing search indexes. New large catalogs can finish broad search indexing after publication. For large imports reserve scratch space in `NUVORA_HOME` for encrypted snapshots and comparison records. Allow 68 bytes per incoming row per shared connection or per profile for the original layout. A [background upgrade](catalog-performance.md#automatic-library-upgrades) starts once per version and contacts every assigned server-managed library, even if its timer is off. Track publication and remaining cleanup on the Dashboard. Reserve temporary space for both catalogs, encrypted Xtream replay files, index builds and WAL. A failed download leaves the previous catalog usable. Background deletes make space reusable inside PostgreSQL. The container volume may stay the same size. Allow additional space for offline expansion before a downgrade. Before reverting to beta 4 or beta 5, stop the server and run the new image’s offline `rollback-catalog` command. Keep the previous deployment available, run only one server at a time and follow the [rollback procedure](rust-migration.md#rollout-and-rollback) if necessary. Verify `/health`, the deployed version and Android rules at `/api/status`, then reload the browser and check sign-in and playback.

Use [Dashboard backups](backups.md) for portable configuration archives. Preserve the separate backups volume during upgrades. Forward WebSocket upgrades for `/api/sync/events` and `/api/watch-parties/events`.

### Upgrading large libraries

Migrations 48, 49 and 52 build Live TV and source-picker indexes. Leave disk space and allow time for indexing on the first server start. Schedule a quiet period because writes may wait. Preserve the existing PostgreSQL volume and encryption key. The server attempts to install `pg_trgm` when available. The included PostgreSQL 18 image supports it. Restricted roles can still search without the optional substring indexes. Catalog version 4 uses separate indexes for exact movie and episode matches.

On external PostgreSQL at schema 52 or later, check `SELECT to_regclass('picker_titles'), to_regclass('picker_show_titles'), to_regclass('channel_titles'), to_regclass('playlist_channel_titles');` in the Nuvora database. If any index is missing after upgrade and the provider supports `pg_trgm`, a database administrator can enable the extension and build the missing indexes. Run each statement separately outside a transaction in the application schema.

```sql
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX CONCURRENTLY IF NOT EXISTS picker_titles
  ON media USING gin(lower(title) gin_trgm_ops)
  WHERE visible AND kind IN ('vod','episode');
CREATE INDEX CONCURRENTLY IF NOT EXISTS picker_show_titles
  ON playlist_shows USING gin(lower(title) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS channel_titles
  ON media USING gin(lower(title) gin_trgm_ops)
  WHERE visible AND kind='live';
CREATE INDEX CONCURRENTLY IF NOT EXISTS playlist_channel_titles
  ON playlist_items USING gin(lower(title) gin_trgm_ops)
  WHERE usable AND kind='live' AND NOT uses_media_text;
```
