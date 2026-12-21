# Self-hosting Nuvora Server

This is a development deployment. The Compose file keeps PostgreSQL private and publishes the application on loopback by default. Run commands at the repository root with Docker Compose v2 or newer. The standalone Compose executable accepts `docker-compose` in place of `docker compose`.

1. Copy `.env.example` to a new private `.env` file and restrict its permissions to the server operator. For each blank generate a different value with `openssl rand -hex 32`. The database password must be URL-safe. Preserve the media key across deployments.
2. Run `docker compose config --quiet`, then `docker compose up -d --build`. Check `docker compose ps` and `curl -fsS http://127.0.0.1:8787/health`. Allow time for the initial migrations.
3. Open `http://127.0.0.1:8787`, enter the setup code and create the administrator. The unique database constraint prevents a second owner.
4. For a trusted HTTPS reverse proxy, set `NUVORA_ORIGIN` to the exact public origin without a trailing slash. Forward the Host header. Disable proxy buffering on playlist and TV guide uploads and match the API size and timeout limits. Keep direct access private. For direct HTTP, leave `NUVORA_ORIGIN` unset so Compose derives it from the bind address and port.

## Private LAN access for Android

Use the repository’s single `compose.yaml`. For an existing installation, edit only the network entries in the existing private `.env`. Remove any old `COMPOSE_FILE` or direct HTTP `NUVORA_ORIGIN` override. Substitute the host’s LAN IPv4 address for the example below.

```dotenv
NUVORA_LAN_IP=192.168.1.5
NUVORA_PORT=8787
```

Compose binds only that interface and uses it for the Dashboard, Android, relay links and artwork. On both the host and SHIELD use **http://192.168.1.5:8787** with the actual host address. PostgreSQL stays private. To return to loopback, remove `NUVORA_LAN_IP` and recreate the server.

Allow incoming TCP 8787 only from the SHIELD or other trusted clients. Verify the effective network rules for your container runtime. Keep the port off the public internet. HTTP can expose passwords, session tokens and media. Use HTTPS on untrusted networks. Android asks before sending credentials over HTTP. The Dashboard also warns when you enter an HTTP provider or XMLTV address. A provider’s **Allow private addresses on the server’s LAN** option controls outbound server access and is independent of this port.

## Testing with real data via Compose

1. Keep the same Compose project, named database and backup volumes, database password and media key. Never replace an existing `.env` with the example. For a fresh install follow the initial setup above, using the LAN address throughout if enabled.
2. With the database running, update the application from the repository root. This restarts only Nuvora Server. Allow active edits and playback to finish first.

   ```sh
   docker compose config --quiet
   docker compose up -d --build --no-deps server
   docker compose ps
   curl -fsS http://192.168.1.5:8787/health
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

## Recover the owner password

Use a private terminal on the server host. Confirm the deployment and backup first. Replace `OWNER_USERNAME` with the existing administrator username. The command needs direct access to the current database schema. It cannot create an owner, change a member’s role or recover a missing media key.

- **Local installation** — Stop Nuvora Server. From the matching built release, use the same `NUVORA_HOME` or `NUVORA_DATABASE_URL` as the service. Run `node dist/server/recover-owner.js OWNER_USERNAME`. Never open the embedded database in two processes.
- **Compose** — Leave PostgreSQL running. Run `docker compose stop server`, then `docker compose run --rm --no-deps server node dist/server/recover-owner.js OWNER_USERNAME`.

Enter the new password twice at the hidden prompts. Use 12–256 characters. Never put passwords in command arguments. Recovery invalidates all owner sessions and pairing codes and records an `owner_recovery` audit event. Member sessions remain active.

Restart the service with `npm start` or `docker compose start server`. Sign in with the new password and verify Dashboard access. If recovery fails, check the username, database path and release version before retrying.

## Transfer ownership

Use this procedure when an existing active member will take over the server. Verify both identities, arrange a private console session and make a backup first. Stop the application and use the same release and database as for owner recovery.

1. Run `node dist/server/transfer-owner.js OWNER_USERNAME MEMBER_USERNAME`. With Compose use `docker compose run --rm --no-deps server node dist/server/transfer-owner.js OWNER_USERNAME MEMBER_USERNAME`.
2. Check both names in the prompt. The current owner enters their password. The incoming owner enters a new password twice. It must differ from both current passwords.
3. Restart the application. Check the incoming owner can access Dashboard and the former owner can sign in as a regular member. Each retains their own library.

The operation clears the incoming owner’s theme lock, group membership and device limit and grants playlist imports. It signs both accounts out, invalidates pairing codes and records an `ownership_transfer` audit event. A failed database write rolls back the entire change.

## Backups and upgrades

For development recovery, stop writes with `docker compose stop server`, then run `docker compose exec -T db pg_dump -U nuvora -Fc nuvora > nuvora.dump` in a private location. Store the encrypted media key backup separately. Dumps include account hashes and session records. Never share them. Restart with `docker compose start server`.

Rehearse restores in an isolated project with an empty database. Start only the database and pipe the dump into `docker compose exec -T db pg_restore -U nuvora -d nuvora --exit-on-error --single-transaction`. Use the original media key and revoke restored sessions before reconnecting clients. Verify accounts and playback. Full backup tooling and restore qualification remain open.

Before upgrading, keep the old image, configuration and a verified backup. Rebuild and start the new version. Migrations run at startup. Check health and logs. Restore into an empty database with the matching previous image if rollback is needed. Avoid removing the database volume.

Use [Dashboard backups](backups.md) for portable configuration archives. Preserve the separate backups volume during upgrades. Forward WebSocket upgrades for /api/sync/events.
