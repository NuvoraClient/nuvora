# Persistent local library

Run this from the repository root as your normal Linux user, including after a reboot.

```sh
npm run server
```

On the SHIELD, use the **TV on the same LAN** address printed in your terminal. It uses the PC’s private LAN IPv4 address and port 18787. On the PC you can also open [http://127.0.0.1:18787](http://127.0.0.1:18787). On a TV, that loopback address points back to the TV.

The server listens directly on the selected LAN interface and loopback. It uses the LAN address for playback and artwork. PostgreSQL stays on loopback. The TV can be off at startup. No ADB connection or tunnel is needed. The operator manages the firewall. Use HTTP only on a trusted private network.

The server runs in the background. You can close the terminal. Repeating the command leaves the service running when its addresses match. If the PC’s LAN address changes, repeat the command to rebind the server and use the updated address on the TV. The administrator manages libraries and profile access in **Dashboard → Connections**. No sample providers, playlists or media are installed.

| Command | Result |
| --- | --- |
| `npm run server` | Start or reconnect to the saved library on port 18787. |
| `npm test` | Check this workstation's running library. |
| `npm run server:stop` | Stop the service and its database container. Keep the data. |
| `npm run server:restart` | Build and apply code changes. This interrupts active sessions briefly. |

## Accounts and private data

Always use the existing accounts on this Rust server for signed-in checks on the SHIELD and Android Studio devices. Use the administrator for Dashboard checks and the existing viewer login and profile for playback. The passwords and profile PIN are stored in the owner-only file `~/.local/share/nuvora-shield-test/accounts.json`. Only a new installation with that file already present creates the two accounts automatically. The launcher never resets existing passwords or PINs. After changing them in Nuvora, update the private file for future checks.

For a [watch party](watch-party.md#verification-before-release), verify that two different existing profiles can each play the title and that both have a stream slot. Two successful logins alone do not establish this. If a profile, assignment or server feature is missing, record the gap. Leave the accounts, permissions and running service unchanged.

Keep the entire `~/.local/share/nuvora-shield-test/` directory private. It contains the server identity, keys, backups and the selected LAN interface. PostgreSQL 18 stores the library in a separate named Docker volume. The database container can be replaced without losing the volume. Stay on the same Docker Engine and user account. Never prune this volume, including while the server is stopped. For disaster recovery, keep a private database backup and its matching keys outside the machine.

If the saved volume or keys are missing, the launcher stops. Check Docker and its selected context, then restore the matching data if necessary. Do not remove the identity files to force a new installation.

## Real-library checks

`npm run test:live` always selects the persistent server. On this workstation, `npm test` does the same outside CI. The checks verify the configured listeners, the LAN status response when enabled, both existing logins, the viewer’s PIN and assignments, then browse movies and episodes. They sample search and exact picker requests when suitable titles are present. An empty category skips those requests. The checks create and sign out their own sessions. They never add or refresh a connection, start playback, edit user media or clear data. Output contains aggregate counts, timings and check status only.

Report this result as **catalog access**. To verify **provider playback**, open an authorized source in the Android app with an existing profile and confirm video advances, seeking works and playback resumes. Keep the playback check separate from `npm run test:android:party`, which creates temporary identities and streams generated clips on its own server. Never give the isolated runner the saved accounts.

Keep provider names, addresses, account details, identifiers, titles, raw API responses and logs out of reports and Git. Never point fixture, load, rollback or restore tests at this library. The disposable PostgreSQL runner deletes its database on exit and rejects direct server launches. `npm run test:isolated`, `npm run check` and `npm run test:rust` retain the separate regression suite for CI. On machines without a local library, `npm test` still runs that isolated suite.

## Source picker checks

Run `npm run test:picker` against the existing service. The command verifies the configured listeners, uses temporary sign-ins and reports 30 warm Home reads after one warm-up, first picker requests, 30 warm exact checks per available media type, duplicate counts, server counter differences and PostgreSQL resource snapshots. It requires Docker, cgroup v2 and the private test accounts. It never prints individual matches. The default run reads the catalog only.

- Add `-- --tracks` to request the same managed details twice concurrently. Compare physical media and pin counts before and after.
- Add `-- --expand` to publish up to three uncached versions from an assigned duplicate series through the normal provider API. These are real library additions. The first episode may be absent.
- Add `-- --refresh` to request one normal refresh of the first enabled managed Xtream assignment as administrator. It changes the shared catalog for its assigned profiles. The command samples movie lookups during the refresh for up to 300 requests. It waits for the refresh response.

Use separate runs to distinguish track inspection from normal publication. CPU usage and pressure totals are cumulative microseconds. Anonymous and file memory, temporary writes and database size use bytes. Other activity on this server affects all readings. For TV timings open **Sources** on a movie or long-press an episode and select **Choose source**. The debug build reports elapsed milliseconds to the first result. Keep only aggregate readings. See the [live report](catalog-performance.md#live-picker-measurements).

## Other Linux workstations

Install the [development prerequisites](../README.md#local-development), Docker Engine with user access, systemd user services, `ip`, `ss`, `flock`, `curl` and `openssl`. The first start builds the Dashboard and release server. The user service is called `nuvora-library.service`. It starts on demand.

Without a private accounts file, complete setup in the Dashboard. For live checks, use a private directory with mode `0700` and an `accounts.json` file with mode `0600`. Its `admin` and `member` objects each contain `username` and `password`. The member also has `profile` and `pin` strings. Use test-only credentials.

Other installations default to loopback. After local setup, put the name of the trusted Ethernet or Wi-Fi interface in `~/.local/share/nuvora-shield-test/lan-interface` and run `npm run server` to enable the second listener. The interface must have one primary private IPv4 address. The launcher stops with an error if it cannot resolve that address. Remove only the interface selection file and repeat the command to return to loopback. This workstation is already configured.
