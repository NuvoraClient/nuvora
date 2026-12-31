# Persistent local library

Run this from the repository root as your normal Linux user, including after a reboot.

```sh
npm run server
```

Open [http://127.0.0.1:18787](http://127.0.0.1:18787) on the PC. Use the same address on the configured SHIELD. The command checks the database and reconnects the authorized TV over ADB. If the TV is offline, wake it and repeat the command. The PC server remains available.

The server runs in the background. You can close the terminal. Repeating the command leaves a healthy service running. Use **Dashboard → Connections** as `admin` to add your own libraries and grant access to **John**. No sample providers, playlists or media are installed.

| Command | Result |
| --- | --- |
| `npm run server` | Start or reconnect to the saved library on port 18787. |
| `npm test` | Check this workstation's running library. |
| `npm run server:stop` | Stop the service and its database container. Keep the data. |
| `npm run server:restart` | Build and apply code changes. This interrupts active sessions briefly. |

## Accounts and private data

The test passwords and John’s profile PIN are recorded locally in `~/.local/share/nuvora-shield-test/accounts.json` with owner-only access. Use `admin` for the Dashboard and `John` on the TV. Only a new installation with that file already present creates the two accounts automatically. The launcher never resets existing passwords or PINs. After changing them in Nuvora, update the private file for future checks.

Keep the entire `~/.local/share/nuvora-shield-test/` directory private. It contains the server identity, keys, backups and optional TV pairing information. PostgreSQL 18 stores the library in a separate named Docker volume. The database container can be replaced without losing the volume. Stay on the same Docker Engine and user account. Never prune this volume, including while the server is stopped. For disaster recovery, keep a private database backup and its matching keys outside the machine.

If the saved volume or keys are missing, the launcher stops. Check Docker and its selected context, then restore the matching data if necessary. Do not remove the identity files to force a new installation.

## Real-library checks

`npm run test:live` always selects the persistent server. On this workstation, `npm test` does the same outside CI. The checks verify both logins, John’s PIN and assignments, then browse movies and episodes. They sample search and exact picker requests when suitable titles are present. An empty category skips those requests. The checks create and sign out their own sessions. They never add or refresh a connection, start playback, edit user media or clear data. Output contains aggregate counts, timings and check status only.

Keep provider names, addresses, account details, identifiers, titles, raw API responses and logs out of reports and Git. Never point fixture, load, rollback or restore tests at this library. The disposable PostgreSQL runner deletes its database on exit and rejects direct server launches. `npm run test:isolated`, `npm run check` and `npm run test:rust` retain the separate regression suite for CI. On machines without a local library, `npm test` still runs that isolated suite.

## Other Linux workstations

Install the [development prerequisites](../README.md#local-development), Docker Engine with user access, systemd user services, `ss`, `flock`, `curl` and `openssl`. ADB is optional for TV access. The first start builds the Dashboard and release server. The user service is called `nuvora-library.service`. It starts on demand.

Without a private accounts file, complete setup in the Dashboard. For live checks, use a private directory with mode `0700` and an `accounts.json` file with mode `0600`. Its `admin` and `member` objects each contain `username` and `password`. The member also has `profile` and `pin` strings. Use test-only credentials. The optional private `shield` file contains the authorized ADB target and expected device serial on one line, separated by a space.
