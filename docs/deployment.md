# Self-hosting Nuvora Server

This is a development deployment. The Compose file keeps PostgreSQL private and publishes the application on loopback. Run commands at the repository root with Docker Compose v2 or newer. The standalone Compose executable accepts `docker-compose` in place of `docker compose`.

1. Copy `.env.example` to a new private `.env` file and restrict its permissions to the server operator. For each blank generate a different value with `openssl rand -hex 32`. The database password must be URL-safe. Preserve the media key across deployments.
2. Run `docker compose config --quiet`, then `docker compose up -d --build`. Check `docker compose ps` and `curl -fsS http://127.0.0.1:8787/health`. Allow time for the initial migrations.
3. Open `http://127.0.0.1:8787`, enter the setup code and create the administrator. The unique database constraint prevents a second owner.
4. For a trusted HTTPS reverse proxy, set `NUVORA_ORIGIN` to the exact public origin without a trailing slash. Forward the Host header. Disable proxy buffering on playlist uploads and match the API size and timeout limits. Keep direct access private. Changing `NUVORA_PORT` requires a matching origin for direct connections.

## Backups and upgrades

For development recovery, stop writes with `docker compose stop server`, then run `docker compose exec -T db pg_dump -U nuvora -Fc nuvora > nuvora.dump` in a private location. Store the encrypted media key backup separately. Dumps include account hashes and session records. Never share them. Restart with `docker compose start server`.

Rehearse restores in an isolated project with an empty database. Start only the database and pipe the dump into `docker compose exec -T db pg_restore -U nuvora -d nuvora --exit-on-error --single-transaction`. Use the original media key and revoke restored sessions before reconnecting clients. Verify accounts and playback. Full backup tooling and restore qualification remain open.

Before upgrading, keep the old image, configuration and a verified backup. Rebuild and start the new version. Migrations run at startup. Check health and logs. Restore into an empty database with the matching previous image if rollback is needed. Avoid removing the database volume.
