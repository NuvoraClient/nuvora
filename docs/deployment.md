# Self-hosting Nuvora Server

This is a development deployment. The Compose file keeps PostgreSQL private and publishes the application on loopback. Run commands at the repository root with Docker Compose v2 or newer. The standalone Compose executable accepts `docker-compose` in place of `docker compose`.

1. Copy `.env.example` to a new private `.env` file and restrict its permissions to the server operator. For each blank generate a different value with `openssl rand -hex 32`. The database password must be URL-safe. Preserve the media key across deployments.
2. Run `docker compose config --quiet`, then `docker compose up -d --build`. Check `docker compose ps` and `curl -fsS http://127.0.0.1:8787/health`. Allow time for the initial migrations.
3. Open `http://127.0.0.1:8787`, enter the setup code and create the administrator. The unique database constraint prevents a second owner.
4. For a trusted HTTPS reverse proxy, set `NUVORA_ORIGIN` to the exact public origin without a trailing slash. Forward the Host header. Disable proxy buffering on playlist and TV guide uploads and match the API size and timeout limits. Keep direct access private. Changing `NUVORA_PORT` requires a matching origin for direct connections.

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
