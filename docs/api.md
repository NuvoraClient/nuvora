# Nuvora Server API

Run the built server from the repository root. Read the generated request schemas at `GET /api/openapi.json`. All routes below use the `/api` prefix. Include `X-Nuvora: 1` on writes and use the same origin. Send JSON unless importing a playlist or TV guide. Use native JSON types for numbers, booleans and null. Never log request bodies or cookies.

Responses include a server-generated `X-Request-Id`. Use it to correlate a failure or a slow request with [server logs](deployment.md#debugging-requests-in-docker). Internal errors still return a generic response body.

## Client compatibility

`GET /status` (public) and `GET /me` (authenticated) include the same built-in compatibility fields. The schema 59 server returns the following values.

```json
{
  "serverVersion": "0.2.0-beta.5",
  "apiVersion": 4,
  "clients": { "android": { "minimumBuild": 4, "supportedProtocols": [4] } }
}
```

Send `X-Nuvora-Client: android/5/4` for build 5 requiring protocol 4, including on the sync socket. The server checks the minimum build and protocol membership. Unsupported API calls receive HTTP 409, `X-Nuvora-Error: CLIENT_UNSUPPORTED`, the matching JSON code and the rules. Status, refresh, version reporting and logout remain available. Incompatible sync upgrades are refused. Beta 3 remains compatible by user agent. Unversioned browser and integration requests retain their existing access checks.

- `POST /devices/version` reports the caller’s active session only. Web sends `{"platform":"web","version":"0.2.0-beta.5"}`. Android sends `{"platform":"android","version":"0.2.0-beta.4","build":5,"protocol":4,"latest":{"version":"0.2.0-beta.5","build":6},"checkedAt":1798329600000,"result":"checked"}`. The build and protocol must match the header. Use null for unknown latest release or check time (Unix milliseconds). Results are `unknown`, `checked`, `check-failed`, `download-failed`, `install-failed`, `cancelled` or `installed`. The response contains `reminder`, a UUID or null. Send the UUID in optional `acknowledge` after showing the offer. Matching acknowledgements and reports of reaching the target clear the reminder.
- `GET /devices`, `GET /users/{id}/devices` and `GET /sync/devices` include nullable `client`, `reported` (server timestamp) and `reminder`. The latter two routes require administrator access.
- `POST /devices/remind-update` requires an administrator and accepts `{"devices":[1,2]}` with 1–200 session IDs. It returns `{"queued":2}` for two distinct eligible devices. Missing, expired, unsupported, already queued or non-upgradable sessions reject the entire request with 409. Each queued reminder adds an audit entry.

## Profile scope

- `GET /profiles` lists granted profiles. `POST /profiles/{id}/unlock` takes an optional string PIN and selects a profile. `POST /profiles/lock` ends its playback reservations. Inspect profileId, profileName, profileCount, canEdit and canImport on `GET /me`. Include `X-Nuvora-Profile` on scoped requests to reject stale operations.
- Administrators can use `DELETE /users/{id}` for a regular account. This revokes sessions and grants but keeps the profiles. `DELETE /admin/profiles/{id}?revision={revision}` removes profile-owned data and releases active sessions. A stale revision returns 409. Both operations return `{"removed":true}` on success.
- Dashboard uses `GET` and `POST /admin/profiles`, `PUT /admin/profiles/{id}` and `PUT /admin/profiles/{id}/access`. Grant writes include revision, account, watch, settings and sources. `GET /admin/profiles/{id}/settings` returns allowlisted settings, defaults and locks. `PUT /admin/settings` accepts name, value, mode (value, default or lock) and optional profile or group. Null clears an override.
- Use `/admin/connections` for administrator operations and `/connections` for scoped assignments. Create by POST, replace by PUT with revision, remove by DELETE with a revision query. POST to the ID followed by /test, /refresh or /reveal. Refresh and password-confirmed reveal require administrator access. PUT to /connections/{id}/enabled changes profile visibility. Set `allProfiles: true` on a shared connection to include current and future profiles. Use `allProfiles: false` with a list of profile IDs for explicit assignments. Profile-only connections cannot enable this option.
- Routing uses `direct` (Direct), `api` (Server-managed) or `full` (Full proxy). Server-managed keeps catalog requests on Nuvora Server and sends the provider playback URL to the device.
- For a managed Stalker connection use kind `stalker`, mode `full` and endpoint fields `url`, `mac` and optional `guide`. The server sets capacity to one. The connection test verifies the registration. Refresh indexes live channels and imports the configured guide.
- For `jellyfin` or `emby`, send an endpoint with `url`, `username` and `password`. The server signs in before saving. For manual tokens use the media user ID as `username` and the token as `key`. Omit the endpoint when updating only assignments or policy.
- Under either connection base, POST to `/plex/link` to obtain a code and private ticket. Approve on Plex and POST `{ticket}` to `/plex/servers`. Check `pending`, then send the chosen server's `selection` as `plexSelection` instead of an endpoint when saving kind `plex`. Reuse the same authenticated session, profile and connection base. A link code is valid for up to five minutes and a server selection for ten. Manual Plex setup takes an endpoint with `url` and `key`.
- Kinds `alldebrid`, `premiumize`, `torbox`, `tvdb`, `omdb` and `fanart` take the [fixed API origin](../core/connections.ts) in `endpoint.url` and an API key in `endpoint.key`. Only TVDB accepts an optional `endpoint.pin`. Kind `imdb` takes the licensed gateway origin and bearer key. TMDB remains `metadata`. All metadata providers require mode `full`.
- The [provider coverage table](family.md) describes the playback paths. Legacy movie and episode selection uses POST /connections/{id}/streams then POST /connections/playback. An empty result can include `unavailable: "ip_blocked"` when the provider supplies an IP refusal instead of media. Approved direct client access uses POST /connections/{id}/direct and /direct-playback. Use `GET /metadata/{imdb}?type=movie` or `type=series` for enabled metadata services. Add `&provider=42` to query only that enabled metadata connection for the authenticated profile. A missing, disabled or unassigned connection yields `available: false`. Each response has `available` and optional details keyed by type. Legacy untyped requests skip Fanart.tv. Treat returned selections, tokens and /relay/ URLs as private.

### Refresh schedules

- With migration 50, for indexed connections, optional `schedule` and `guideSchedule` override the corresponding positive `hours` and `guideHours` intervals. Zero disables the job. A clock schedule contains `cron` and an IANA `zone`. In the original format the five fields are a minute (0–59), an hour (0–23 or `*`), two literal stars and a weekday list (0–6, Sunday first, or `*`). For example, `{"cron":"15 4 * * 1,2,3,4,5","zone":"Europe/Berlin"}` runs at 04:15 on weekdays. Missing local hours are skipped and repeated hours can occur twice. The server stores next runs independently and checks once a minute. Backup schedules accept the same optional `schedule` alongside `days`. Android sync accepts both rules on `refresh:<id>`. A clock-based lease can include `scheduled` in Unix seconds so late devices skip an occurrence another device completed. Update the server before clients.
- With sync version 7, send `X-Nuvora-Schedules: 2` on connection and sync calls. Library, playlist and guide rules additionally accept `{"intervalMinutes":45}` (integer 15–43200) or `{"zone":"Europe/Oslo","slots":[{"minute":420,"days":[1,2,3,4,5]},{"minute":540,"days":[0,6]}]}`. Each of 1–64 rows specifies a local minute of day from 0 through 1439 and one or more distinct weekdays. The minimum gap is 15 minutes across the entire repeating week. Positive legacy hour fields enable the corresponding rules.
- With `syncVersion` 8 send `X-Nuvora-Schedules: 3` on connection, sync and automatic backup calls. This supports earlier options and five-field cron for both refreshes and backups. Older clients see an unsupported backup timer as disabled. The server rejects attempts to replace or disable that timer with HTTP 409.
- With `syncVersion` 9 or later send `X-Nuvora-Schedules: 4`. The [visual builder](../README.md#schedule-playlist-and-guide-updates) saves one expression with `cron` or 2–64 distinct expressions in `rules`. For example, `{"zone":"Europe/Oslo","rules":["15 7 * * 1-5","30 9 * * 0,6"]}` runs at 07:15 on weekdays and 09:30 on weekends. All rules share one time zone, job and lease. The earliest upcoming occurrence wins. Overlaps run once. Clients advertising version 3 retain single cron expressions and cannot replace a combined schedule.
- For a weekly or cron lease, pass the due occurrence as `scheduled`. For an extended interval pass `intervalMinutes` instead. Unfinished claims exclude competing devices. After completion, the server compares clock occurrences or elapsed minutes. A delayed job covers all elapsed occurrences. If a rule requires a newer capability than the client advertises, the server masks that rule as manual, blocks replacement and declines stale claims. Upgraded Android clients fetch a fresh snapshot once.
- With the header, scoped connection rows add nullable Unix seconds `finishedAt`, `libraryDue` and `guideDue` (zero means due now). A profile with import permission can PUT `{"scheduleOnly":true,"revision":1,"hours":1,"schedule":{"intervalMinutes":45},"guideHours":0}` to `/connections/{id}` for its full-proxy connection. Include both timers. The server checks the revision and available guide, retains credentials and catalog, and increments the revision. Shared schedules require administrator access.
- The portable `clockFormat` setting accepts `Automatic`, `AM/PM` or `24-hour` from sync version 7. Dashboard time preferences stay in browser storage.

#### Five-field cron

Use up to 512 ASCII characters for the expression. Supply the time zone separately. For example, `{"cron":"*/10 7-21 * * MON-FRI","zone":"Europe/Oslo"}` matches every ten minutes on weekdays from 07:00 through 21:50.

| Field in order | Values |
| --- | --- |
| Minute | 0–59 |
| Hour | 0–23 |
| Day of month | 1–31 |
| Month | 1–12 or JAN–DEC |
| Weekday | 0–7 or SUN–SAT, with 0 and 7 both Sunday |

Names are case insensitive. Use `*`, comma lists, inclusive ascending ranges and steps such as `*/5`, `8-20/2` or `10/15` (from 10 through the end of the field). A step must be positive and no greater than the size of the field. If neither day field starts with `*`, matching either is sufficient. Otherwise both must match. Month, hour and minute must always match.

The editor also accepts `@hourly`, `@daily`, `@midnight`, `@weekly` (Sunday), `@monthly`, `@yearly` and `@annually`. Cron has one-minute resolution. The next-run search allows two 28-year cycles for sparse leap-day rules and rejects times that never occur within that window. Seconds, shell commands, environment settings and `@reboot` are unsupported. Android background checks can be delayed and combine missed runs.

## Sessions and administration

- `GET /status` indicates whether to create the administrator. `POST /setup` accepts username, password and optional setup code once. Usernames are case insensitive. Passwords require 12–256 characters.
- `POST /login` issues an access cookie and a rotating refresh cookie. `GET /me` reads current permissions. `POST /logout` revokes this session.
- Administrators list and create regular users at `GET /users` and `POST /users`. Creation takes credentials, optional `newProfile` (name, pin and rights), and optional `grants` (profile, revision and rights). Rights are settings and sources. Existing grants start with Watch only. A new profile defaults to settings and sources. Omit both to give no access. `PUT /users/{id}` requires a `disabled` boolean. Omit the optional legacy `canImport` field to leave primary profile permissions unchanged. Disabling an account revokes its sessions. The administrator-only `GET /audit` returns up to 50 administrative changes, newest first. Use `?before={id}` with the last event ID for an older page. Each entry includes `id`, `created`, `actor` (null for local recovery or scheduled backups), subject `username`, display `target`, `description` and validated `action`. Unrecognized payloads return `unknown`.
- Administrator-only `GET /overview` returns `sampledAt` (UTC), `uptimeSeconds`, `cpuPercent` (one core equals 100%), `memoryBytes` (resident memory), `databaseBytes` and `storage` (`totalBytes` and `availableBytes` for the server home filesystem, or null). The `accounts` object includes `total`, `disabled`, `signedIn` (distinct accounts) and `devices` (unexpired sessions on enabled accounts). The `library` object counts `live`, `vod`, `episode` and `radio` entries across all accounts.
- Administrator-only `GET /users/page` returns `{ items, page, total }` with ten accounts per page. Use `q` for a literal, case-insensitive username substring (up to 48 characters), `status` for `all` (default), `enabled`, `disabled`, `restricted` (playlist imports blocked) or `locked` (theme locked). Sort with `sort=newest` (default), `oldest`, `name` (A–Z) or `reverse` (Z–A). Page numbers start at 1. An out-of-range page returns the first page.
- `PUT /users/{id}/password` requires an administrator session and JSON fields `adminPassword` and `newPassword`, each 12–256 characters. The two values must differ. Success returns 204, invalidates the member’s sessions and pending codes, and records `password_reset`. A wrong administrator password returns 403. The owner and nonexistent targets return 404 after reauthentication.
- `POST /playlist` accepts a raw UTF-8 extended M3U body as text/plain up to 512 MiB. It returns processed and skipped counts. Each batch of 250 distinct addresses commits separately. Retry interrupted imports safely. Reimport merges by exact normalized URL within the signed-in library. Playlist permission grants no configuration import or export rights.
- `GET /home` returns `continueWatching`, `liveHistory`, `favorites` and `recent` for the current member. Each array contains up to ten objects with `id`, `title`, `kind`, `group`, `seconds`, `revision`, `duration` and `favorite`. Movies can include `movieId`, an IMDb ID for grouping resume cards across sources. Continue watching includes movies and episodes with positive progress, newest accepted save first. Favorites and recent titles use descending import ID. A title can appear in multiple rows.
- `GET /library` accepts `kind`, optional positive `playlist` ID, full-word search `q` and an exclusive `after` cursor. Use the returned `next` until null. A playlist filter uses that source’s metadata with shared progress and favorites. Disabled lists and other members’ lists return empty pages. Responses omit stream URLs. Both library and Home return the saved progress revision. For movies and episodes, `duration` is the playlist runtime in whole seconds (1–31,536,000). It is null for other kinds and when unknown.
- `GET /media/{id}` returns only seconds and revision. Upgrade connected clients to use the playback endpoint for URLs. Save `{ "seconds": 42, "revision": 0 }` to `PUT /media/{id}/progress`. Keep the returned revision for the next update. On 409 reopen the item before writing. `PUT /media/{id}/favorite` accepts a boolean `favorite`.

Errors carry an `error` string. Expect 401 on expiry, 403 on policy denial, 422 on invalid playlists and 429 on repeated login attempts.

### Background library refresh

With schema 61, administrators can use `POST /admin/connections/{id}/refresh-job` without a body. HTTP 202 returns `connection` and `joined`. Direct and unassigned connections return 409. The existing synchronous refresh endpoints remain available. Closing the client does not cancel publication.

`GET /admin/refresh-jobs` returns the latest jobs with connection ID, label, state, phase, processed entries, downloaded bytes, optional expected bytes, elapsed milliseconds and a safe error description. States are `scheduled`, `queued`, `running`, `indexing`, `done`, `retry` and `failed`. A transfer size only describes downloads. It cannot predict the duration of publication or indexing.

Schema 62 adds `finishedAt` and `nextRunAt` as nullable ISO timestamps with offsets. `finishedAt` includes unsuccessful attempts. `nextRunKind` identifies the earliest eligible job as `library`, `guide`, `both`, `assignment` or `retry`. A retry supersedes regular timers. A null kind on a completed job means no automatic refresh is scheduled. `dueNow` includes initial intervals and new assignments that have no fixed time. Queued and running jobs omit timing estimates until the attempt ends. The scheduler checks due work every minute.

## Video versions

A broad library search that cannot prove a full page while its index is pending returns HTTP 503 with `X-Nuvora-Error: SEARCH_INDEXING`, JSON code `SEARCH_INDEXING` and `Retry-After: 2`. Keep the current query and cursor, indicate **Search indexing**, and retry after two seconds while the screen is active. Cancel when the query changes. Exact matches, ordinary browsing and playback remain available. Other 503 responses follow their normal error handling.

With `catalogVersion: 4` or later in `GET /me`, use authenticated `POST /library/matches` for the picker. Send the selected profile and the normal request headers. The response contains `items` and never includes a stream URL. A movie request can be as small as

```json
{ "kind": "vod", "title": "It", "year": 2017, "providers": ["tt1396484", "tmdb:346364"] }
```

- Supply a nonempty `title` up to 512 UTF-16 units and up to 12 normalized provider IDs. Include the year for title matching. A stored provider ID or title tag takes priority over a name match. The client verifies candidates, including manual corrections and series ambiguity.
- For `kind: "series"` include a positive `playlist` ID and the series provider IDs. Each candidate has `ref`, `title`, `code`, `category` and a nullable `provider`. Optional fields `series` (opaque grouping key) and `expanded` (boolean) help clients schedule checks. An omitted flag means unknown. A true flag means the playlist already has episodes for that series. Always query the requested season and episode through the authorized match endpoint. Pass the final `ref` as `afterRef` for the next page. For a matching managed Xtream show, call `POST /playlists/:id/shows/:ref/episodes` with `{}`. Cached episodes avoid a provider request.
- For `kind: "episode"` include integer `season` and `episode`, for example `1` and `3`. Use episode IDs or series IDs with coordinates such as `tmdb:459:1:3`. A bare series name without a year is a candidate only within a specified playlist. Confirm the show and coordinates before offering it.
- Movies and episodes return the version fields below. Supply `playlist` for one membership or `exclude` for up to 256 playlists already checked separately. Supply up to 200 positive media IDs in `corrected` to recheck manual links against current visibility and permissions. Page by increasing media ID with `after`. All three modes return up to 200 rows. Continue after a full page and stop on a short page.
- A busy pool can return 503. An expired statement or episode check returns 504. Keep available choices and allow a retry. Ordinary playback authorization still applies.
- The `libraryImports` object reports the last successful managed refresh through publication (`lastUsableMs`), pending generations (`pendingIndexes`), cumulative background build time and failures (`backgroundIndexMs`, `indexFailures`), shared provider reads (`sharedReads`) and raw source bytes omitted from personal replacements (`deltaSavedBytes`). Pending work survives restart. Process counters reset.
- Administrator `GET /overview` includes process counters under `sourceChecks` and `libraryImports`. Picker counters include time spent in matching SQL in `matchSqlUs`, total interactive database time in `databaseMs`, pool acquisition in `poolWaitMs`, provider work in `providerMs`, expansion lock waits in `expansionWaitMs` and episode publication in `publicationMs`. Publication includes `reconciliationMs`. These cumulative times overlap. The `libraryUpgrade` object reports total, completed, running, pending, retrying and failed jobs for this release, the next retry time and the number of old memberships awaiting deletion in `cleanupEntries`. The legacy `checkpointEntries` field returns zero. Import counters include `downloadBytes`, `decodedBytes`, `savedBytes`, `indexMs`, `rebuildMs`, `cleanupMs` and `cleanedEntries`. See [the performance guide](catalog-performance.md#monitoring) for interpretation.

Use the existing paged endpoint for a full index refresh or an older server.

Android requests `GET /api/media/:id/tracks` for a matching managed Jellyfin, Emby, Plex or Xtream movie or episode. The server verifies visibility and the active profile assignment on every request. It can reuse sanitized metadata for up to two minutes or request details using the stored provider reference. Reading tracks creates no shared catalog pin. It accepts no address or credentials from the client. A response can contain `video` with optional codec, width, height, range and fps, and `audio` with up to 16 entries containing optional codec, channels, language and profile. Empty fields are normal. The response excludes paths, credentials, playback links and provider display strings. Unavailable media returns 404 and provider errors return 502. Clients can still show the source when metadata fails.

This lookup never reads video data or reserves playback. Direct connections and Offline mode use provider metadata on Android.

Authenticated Android clients call `GET /api/library/versions?after=0` to refresh playlist matches. Pass the last returned media ID as `after` until a page contains fewer than 200 rows. The cursor is a required nonnegative integer. With `catalogVersion` 2 or later in `GET /me`, the optional positive `playlist` filter checks that enabled membership. Responses include the matching playlist ID in `playlist`. Version 3 supports an optional `kind=vod` or `kind=episode` filter. Clients can request `GET /playlists?picker=1` or `GET /profile-playlists?picker=1` for the same ordered playlist metadata without `entries` and `radioOnly`. The `items` array is ordered by ascending ID and includes `id`, `title`, `kind`, `provider`, playlist `name`, `series`, `season` and `episode`. The last three fields can be null. The selected membership also supplies `category` and nullable `duration` in seconds. Managed rows include `connection`, `connectionKind` and the routing `mode`. The opaque series digest groups tagged episodes across playlists for the same account, provider origin and series identifier. It carries no playback authority.

Only visible movies (`vod`) and episodes owned by the session account with an enabled playlist membership qualify. A shared media row appears once, using the quick import or earliest enabled playlist. The endpoint returns no playback address or reservation. Selecting a version still uses the normal playback authorization flow. Migration 44 stores optional Xtream series provider IDs. Refresh older playlists to populate them.

## Episodes and watched status

Migration 26 adds a boolean `watched` to Home, Library, playback starts and successful progress writes. For movies and episodes, send `{ "seconds": 0, "watched": true, "revision": 3 }` to `PUT /media/{id}/progress` to mark watched. Send false and zero to reset. Saving a resume point clears watched status. Omitted flags default to false. An outdated revision or missing enabled movie or episode returns 409. This is a personal viewing action and requires no import permission.

Use `GET /media/{id}/episodes?playlist=17&after=0` to list up to 200 distinct season and episode pairs from the same series. The anchor and results must belong to enabled groups and playlists of the authenticated member. Season zero is excluded. Each entry in `items` contains `id`, `playlist`, `title`, `season` and `episode`. Continue with `after=season*100000+episode` from the last row. Playback rechecks availability.

Use `POST /media/{id}/episode-playback` with the displayed `title` and optional source `playlist` ID. The ordinary reservation rules apply. The response adds `navigation` with the selected playlist and nullable `previous` and `next` records. These contain only media ID (`id`), playlist ID, title, season and episode number. Without a playlist, the preferred enabled membership wins.

To switch, release the existing reservation and send the neighbor's title and playlist to its episode playback endpoint. Include `"from": {"id": 42, "playlist": 7, "direction": "next"}` with the old media ID, its selected playlist and either `next` or `previous`. The server verifies the order again. Reload after 412 (changed selection) or 404 (missing title). Use the newly returned position even when another device has advanced it.

## Recording authorization

Migration 42 removes recording permissions. Any viewer can capture [supported channels](providers.md#android-recording-formats). Direct playlists use the existing Direct playback reservation for recording and timeshift. The device keeps the catalog, schedules and files. The portable profile setting `recordingQuality` accepts `Best` (default), `1080p`, `720p` or `480p` for adaptive capture and timeshift.

- `GET /media/{id}/capture` returns `{"allowed":true}` or false for review. It grants no slot or URL.
- `POST /media/{id}/capture` reserves a live input for timeshift or recording. It returns the playback fields with `recordable` set to true. A normal playback response can advertise the same capability. Use the capture endpoint to start saving video.
- `POST /media/{id}/recording-playback` authorizes playback of an existing device recording. It returns only `playbackId` and takes an account slot without contacting the provider.

Both starts check access to the visible live channel. They use the normal renewal and release routes. A denied start returns 403, missing media returns 404 and capacity conflicts return 409. Stop reading on a failed renewal. No recording bytes or schedules are sent to Nuvora Server.

## Connected playback

On sync version 6, Android can request `POST /media/{id}/playback?playlist={id}` for a live channel. The server verifies enabled membership in that profile and returns 404 for a mismatched playlist. The optional opaque `capacityKey` lets Android compare reservations even through the same relay. Connections retain their shared limits across profiles. The client never supplies the key.

Migration 27 adds an optional positive `connections` field to successful playback starts. Each player needs its own reservation. The server checks both the member limit and the [provider limit](providers.md#provider-connections) before granting a slot. Either limit can cause HTTP 409. Stop the affected start and leave existing players alone. A denied renewal must stop playback.

- `POST /folders/playback` accepts `{}` from an authenticated Android session for local, USB or SMB media. It returns 201 with `playbackId` under the normal account limit. Renew and release like other players. WebDAV uses the HTTPS origin route below.
- `POST /media-server/playback` accepts a canonical HTTPS origin such as `{ "origin": "https://movies.example:8920" }` and returns 201 with only `playbackId`. Android also uses this route for debrid playback, sending only the resolved media origin. This reserves capacity under the same account and active origin limits. Renew and release normally. Nuvora Server never fetches the address. Provider authentication, access and progress stay between Android and the selected server.
- `POST /media/{id}/playback` with no body reserves one slot and returns 201 with `playbackId`, private `url`, `seconds` and `revision`. Managed Stalker channels return a relay URL. For a device-imported portal channel the response replaces `url` with an opaque `portal` reference and current playlist `handle`. Resolve the channel on its registered Android device and release the slot if resolution fails. Only the importing account can start playback. A full account returns 409. Each player needs a separate start, including tabs sharing the same session.
- After live playback first starts, send `POST /playback/{playbackId}/started` without a body. The server derives the channel from the active reservation. A successful report or repeat returns 204. A missing, foreign, expired or non-live reservation returns 404. Reserving or renewing a slot never records a visit.
- Read `GET /library?kind=liveHistory` for up to 50 distinct visible channels, newest first. Pass the returned `next` as `after` for older visits. Search and playlist filters apply. The Home `liveHistory` row uses the same order with a ten-channel limit.
- `DELETE /live-history` returns 204 and clears the signed-in member’s live visits across playlists and devices, including hidden channels. It preserves favorites, reservations and progress. Neither recording nor clearing requires import permission.
- Send `PUT /playback/{playbackId}` every ten seconds while opening, buffering or playing. A 204 extends the reservation to 45 seconds. Only the original session can renew it. A missing, foreign or expired reservation returns 404. Stop on failure and open the title again for a new reservation.
- With `bufferedPause: true` in `GET /me`, a connected player can send `POST /playback/{playbackId}/pause` after upstream reads stop. Migration 45 adds a paused state. The slot leaves active counts and relay access stops. Keep renewing while the player stays open. Send `POST /playback/{playbackId}/resume` before restarting reads. Both calls return 204 on success, including retries. Resume checks account and provider limits. A 409 leaves the player paused for retry. A stopped, expired, foreign or capture reservation returns 404.
- Send `DELETE /playback/{playbackId}` on completion, failure or close, and on pause with older servers. It returns 204 even for an absent or foreign reservation. It only releases the caller’s own reservation. Sign-out and revocation also release slots.
- Administrators set a member’s limit using `PUT /users/{id}/playback-limit` with `{ "playbackLimit": 2 }`. Use a positive integer or null for unlimited. The operation returns the updated account and records an audit event. Lowering a limit preserves current reservations. `GET /overview` reports `activePlaybacks` across enabled accounts.

## Watch parties

`GET /me` advertises `watchPartyVersion: 1`. Require an active session and an unlocked profile on the same server for every operation, including the WebSocket. Send `X-Nuvora-Profile` and the usual client header. Android hides party actions on older servers. See [Watch together](watch-party.md).

Use the following paths under `/api/watch-parties`. Positions, durations and monotonic server times are in milliseconds. A work contains `imdb`, `title`, optional `year` and `tmdb`, and both `season` and `episode` for an episode. Never send provider identifiers, links or headers in work metadata.

| Method and suffix | Request and effect |
| --- | --- |
| `POST` at the base path | Send `work`, `playbackId`, `duration` and `position`. Creates a paused room and returns 201. A retry with the same host, reservation and title returns the same room. |
| `POST /join` | Send the eight-digit string `code`. With `preview: true` returns only `work` and the host’s profile `name`. Omit preview to take a seat and select a source. The code expires after ten minutes. Preview and join share limits of ten attempts per session and 60 per peer per minute. |
| `GET /current` | Read the caller’s current snapshot. |
| `PUT /current/status` | Send `room`, `generation`, `state` and optional `position`. Both `ready` and `buffering` require the viewer’s own `playbackId` and `duration`. Other states are `choosing`, `reconnecting`, `error` and `ended`. The host establishes the reference runtime for each episode. |
| `POST /current/control` | Host sends `room`, `revision` and `action`. Use `play`, `pause` with optional `position`, `seek` with `position` or `next` with a later episode’s `work` after the host finishes. Advancing resets readiness and duration. |
| `POST /current/manage` | Host sends `room` to replace the code. An optional `remove` member ID also ejects a guest. |
| `DELETE /current` | Send `room` to leave. A host closes the room. Returns 204. |
| WebSocket `/events` | Accepts no query string. Receives the literal `party` on connection and when the room changes. Fetch the authenticated snapshot. Reconcile periodically even if a hint is lost. |

Snapshots return `room`, `me`, `host`, `work`, `members` (room-specific ID, name, state and host flag), and `code` (null except for the host with an active code). The timeline includes `now`, `generation`, `revision`, `duration`, `position`, `at`, `playing`, `buffering` and `ended`. While playing, advance from `position` by the positive part of `now - at`, capped at the runtime. Play and playing seeks schedule a start 1,500 ms ahead. Guest buffering affects presence only.

Each profile and session may occupy one seat. A missing room or invalid invitation returns 404. A full room, occupied profile, stale revision or generation, or pending reference runtime returns 409. Expired or ineligible playback returns 410. A duration outside the five-second tolerance returns 422. Clients keep making normal playback renewal and profile progress requests separately. Party heartbeats confer no media access.

## Session renewal

Login and pairing redemption set two HttpOnly, SameSite=Strict cookies. `nuvora` grants up to 15 minutes of access. `nuvora_refresh` is scoped to `/api` and expires at the original device deadline. The default is 12 hours. A non-admin Android login or pairing redemption with a valid installation ID, a `Nuvora Android/` user agent and `X-Nuvora-Stay-Signed-In: 1` can request 30 days. Requests with Origin or Sec-Fetch-Mode stay at 12 hours. Refresh cannot extend the original deadline. Devices report `expires` in UTC. HTTPS deployments set Secure. Clients must handle both Set-Cookie fields separately.

Send `POST /refresh` with the current refresh cookie and `X-Nuvora: 1`. A 204 response replaces both cookies. The old access cookie stops working immediately. Reusing any spent refresh token revokes this device, including its pending pairing code. Serialize exchanges across tabs and requests. A 401 from refresh requires a new sign-in. Sign-out clears both cookies even after access expiry.

Protected requests rejected before processing with a refresh cookie present return 401 and `X-Nuvora-Renew: 1`. Retry once after a successful exchange. Never automatically replay an ambiguous write. Native clients can keep the refresh cookie off regular requests, renew on access rejection and preflight a non-rewindable upload with `GET /me`. The browser sends `X-Nuvora-Account` with its expected account ID so a stale tab cannot resubmit changes under a different login. The server still derives identity and permissions from the session.

## Nuvora Connect

Use authenticated `POST /pairing` to replace the current session’s pending code. Use the returned 12-character hex code on the receiving device within two minutes. Redemption consumes the code atomically. Treat codes as passwords. Signing out invalidates codes still pending for the session.

Only the issuing session can check or cancel a code. Send the original `{ "code": "…" }` body to `POST /pairing/status` for `remaining` seconds, or `POST /pairing/cancel` for a `cancelled` boolean. A foreign, superseded, redeemed or expired code returns zero or false. Cancellation cannot revoke an established session. Use the device list for that.

For manual or QR pairing, send `{ "code": "…" }` to `POST /pairing/preview`. It returns only the account username without consuming the code or issuing cookies. After confirmation submit both `code` and the displayed `username` to `POST /pairing/redeem`. The browser and Android always include the confirmed username. The API accepts code-only requests for compatibility. An invalid, expired or reused code or mismatched username returns 401. Presenting an existing active session at redemption returns 409. Both endpoints are rate limited.

Use `GET /devices` for current-account sessions, then `DELETE /devices/{id}` for another device. Sign out locally with `POST /logout`. Treat both the user-agent string and optional device name as untrusted display metadata.

When other active sessions exist, `GET /devices` includes an opaque `signOutReview` on the current row. Display all other rows from that response before confirmation. Send `POST /devices/sign-out-others` with `{ "review": "<signOutReview>" }`. A 204 signs out exactly those sessions, invalidating their pairing codes, refresh credentials and playback reservations. The current session stays active. A 409 means the review no longer matches. Fetch the list again and require fresh confirmation. Never fall back to a series of individual deletes. The member list in the administrator API omits this field.

Send `PUT /devices/{id}/name` with `{ "name": "Living room TV" }` to label an active session on your account. The response includes the saved `name`. Send `null` for the value to clear it. Names start with a letter or number and allow up to 48 characters including spaces, periods, underscores, apostrophes, parentheses and hyphens. An unavailable or foreign device returns 404. The name survives renewal and expires with the session.

Administrators can use `GET /users/{id}/devices` for a regular member. Each active session includes `id`, `device`, nullable `name`, `started` and `expires`. An empty list means no active sessions. `DELETE /users/{id}/devices/{device}` returns 204 and records a `device_revoked` audit event. Access, refresh and outstanding pairing codes for that session stop working. Regular callers receive 403. The owner as target, a missing member or a mismatched session returns 404.

Both device lists include `activePlaybacks` and `lastPlaybackId` (null when idle). To stop all players on a device, post the two observed values to `POST /devices/{id}/stop-playback` for your account or `POST /users/{id}/devices/{device}/stop-playback` for an administrator managing a member. Success returns 204 and preserves the login. A stale selection returns 409 and changes nothing. Reload before retrying. The administrator route records the device and count in the audit log.

Administrators can send `{ "deviceLimit": 3 }` to `PUT /users/{id}/device-limit` for a regular account. Use a positive integer or null for unlimited. The route returns the updated account and records the change. Accounts expose `deviceLimit` on login, pairing and `GET /me`. Login and redemption return 409 at capacity without issuing cookies or consuming the code. Each unexpired session counts once. Existing sessions can renew without a new slot.

## Appearance and policy

Login, pairing and `GET /me` return the effective `theme`, `defaultTheme` and nullable `preferredTheme`, `deviceTheme`, `groupId`, `groupTheme` and `lockedTheme`. Supported themes are `dark`, `light` and `oled`. The first available value wins in this order — lock, device, account, group, server, Dark.

Send an optional `X-Nuvora-Installation` header on login or pairing redemption with a random 32-character lowercase hex value unique to this installation and server. Missing or malformed values limit the device choice to this session. Later requests use the session binding.

- Send `{ "theme": "light" }` to `PUT /settings/appearance` for the selected profile. Send null to inherit. A lock blocks edits with 403.
- Administrators set the server default with `PUT /settings/defaults/appearance` and `{ "defaultTheme": "dark" }`.
- Administrators list and create groups with `GET /groups` and `POST /groups`. Create or replace with `{ "name": "Family", "theme": "light" }`. Names are 1–48 characters and case-insensitively unique. `PUT /groups/{id}` replaces the group. `DELETE /groups/{id}` removes it and clears memberships.
- Administrators use `PUT /users/{id}/group` with `groupId` or null to assign or remove membership. `PUT /users/{id}/appearance` accepts `lockedTheme` or null to set or release a lock. `DELETE /users/{id}/appearance` clears the lock and every account and device choice, retaining membership. Administrative changes are audited.

The browser refreshes account policy on focus and every ten seconds while visible. Enforcement on new API requests is immediate. The current implementation has no push notifications or offline managed cache.

### Legacy appearance templates

Groups and appearance templates are retained for server compatibility. The Dashboard uses profile preferences and settings templates.

All routes require administrator access. Use `GET /appearance-templates` to list saved templates. Create one with `POST /appearance-templates` and `{ "name": "Evening", "mode": "lock", "theme": "oled" }`. Names follow the group naming rules. A template starts at revision 1. Mode `preference` replaces the account preference and `lock` replaces the enforced theme. A null theme clears only the selected field.

- `PUT /appearance-templates/{id}` accepts the same fields plus the current `revision`. It returns the updated template with an incremented revision.
- `DELETE /appearance-templates/{id}?revision=2` removes the saved template.
- `POST /appearance-templates/{id}/apply` accepts `{ "revision": 2, "members": [3, 5] }` and returns updated member accounts. Supply 1–100 distinct regular account IDs. Any invalid target prevents the entire batch from committing.

Duplicate names or stale revisions return 409. Reload and review before retrying. Editing and deletion leave applied settings in place.

### Copy a member preference

Administrators send `POST /users/{id}/appearance/copy` with `{ "preferredTheme": "light", "members": [3, 5] }`. The URL identifies the source member. Supply their observed account preference, including null for inheritance. The server verifies the value while holding the account locks. A changed value returns 409. Reload and review before retrying. The same selection limits and transaction rules apply as for templates. The source cannot be a recipient. Only the account preference is copied.

## Android contract test

With the Android prerequisites in [platforms.md](platforms.md), [server build prerequisites](../README.md#local-development) and OpenSSL installed, run `npm run test:android` at the repository root. It generates an ephemeral certificate, starts Nuvora Server with a disposable PostgreSQL 18 database, runs the Kotlin client against the loopback HTTPS endpoint and removes the fixture. The client starts with an empty library and streams its test playlist after exercising an administrator policy change. The test process trusts only the generated certificate for this check. Plain Gradle runs skip this fixture-dependent test.

## Named playlists

Migration 13 groups previous media under **Imported files**. The existing `POST /playlist` continues to append there. Changing that group’s settings or replacing its contents converts it to a regular named list. The next quick import then creates a fresh group. Reordering alone preserves the quick import group.

Migration 30 adds playlist content selection and visibility. Read-only clients can use these account-scoped requests.

- `GET /guide/playlists` lists enabled playlists containing visible live channels.
- `GET /playlists/{id}/shows?kind=episode&q=&offset=0` lists up to 50 enabled shows with provider references and optional poster URLs. With catalog version 2, add `provider=tmdb:459` to include exact series ID matches alongside text matches. Playback links are created separately.
- `POST /media-artwork` takes up to 50 media IDs in `ids` and an optional `playlist`. The client downloads the returned image links directly. Keep URLs out of logs. Manual channel images take precedence.

These management routes require the current member's import permission. The server never fetches a supplied playlist URL.

- Supply the same `parts` mask on the staging query and publish body. Channels use 1, movies 2, series 4 and radio 8. The default 15 includes all four. List rows also report `quick`. A revision-checked replacement with `append: true` accepts episode rows only and preserves the existing source handle.
- `GET /playlists/{id}/groups?kind=live&q=&offset=0` lists up to 50 groups with selection state and revision. Other kinds are `vod`, `episode` and `radio`. Send `kind`, `revision`, `enabled` and an optional group `code` to `PUT /playlists/{id}/groups`. Omit the code to apply All. Use the returned revision on the next change. HTTP 409 requires reloading the selection.

- `GET /playlists` returns the member's lists with `id`, `name`, `enabled`, `revision`, `entries`, `radioOnly` and an opaque content `handle`. Refresh rotates the handle. `radioOnly` is true when every entry is a station. Treat an absent flag from an older server as false. Browse stations with `GET /library?kind=radio` and use the standard playback reservation. Skip live start reporting and progress updates.
- When `GET /me` advertises `playlistDeltaVersion: 1`, an authorized personal playlist editor can POST `{"revision":1}` to `/playlists/{id}/comparison`. Eligible private M3U replacements return ordered `blocks` of raw line counts, byte lengths, SHA-256 hex digests and parsed row counts. Compare complete lines including original line endings. POST the same revision and `changes`, an array of zero-based `frame` numbers paired with standard base64 `data` for each changed block. Use an empty array for identical input. Android caps the patch at eight blocks and 1 MiB of raw input. The JSON request limit is 2 MiB. Success returns a fresh `handle`, `processed` and `skipped`. A response of `{"full":true}` requires normal upload and revision-checked replacement. Reload on a stale revision conflict.
- Stream an M3U as `text/plain` to `POST /playlist-uploads` for `processed`, `skipped` and a private, single-use `upload` token. Publish only after successfully reading the entire source. Uploads expire after 30 minutes. The next upload removes expired staging data.
- Android stages portal channels separately at `POST /portal-uploads` with the same permission, size cap and publication flow. Each entry requires a title, group, guide ID and `nuvora-portal:<32 lowercase hex characters>:<numeric channel ID>`. Direct URLs are rejected here. Normal playlist imports cannot introduce portal references.
- Send `{ "name": "News", "upload": "…" }` to `POST /playlists` to create a list. Use a display name of up to 48 characters.
- Send `{ "revision": 1, "upload": "…" }` to `PUT /playlists/{id}` to replace its contents. To change settings, send `{ "revision": 1, "name": "News", "enabled": false }`. The response contains the ID and handle.
- Send `{ "revision": 1 }` to `DELETE /playlists/{id}` to remove a list and titles exclusive to it. On HTTP 409 reload the lists and review the change again.

Matched URLs retain favorites and progress. Only enabled memberships contribute to Home, browsing and new playback. Existing streams may continue. Removing the last membership deletes the media record and its progress.

### Display order

With migration 17, `GET /playlists` returns the saved order with new imports first. Send `PUT /playlists/order` with the exact ID sequence you reviewed and a new ordering of those same IDs. Include disabled playlists and **Imported files**.

```json
{ "expected": [23, 18, 12], "order": [12, 23, 18] }
```

Success returns HTTP 200 with `{"order":[12,23,18]}`. The request accepts 1–10,000 distinct positive IDs per array and up to 256 KiB. Invalid sequences return 400. A changed order or membership returns 409. Fetch the latest list and review it before saving again. Import permission is required. Reordering leaves content revisions and refresh handles intact.

## TV guides

Server migration 14 adds a schedule per playlist. With import permission, send `PUT /playlists/{id}/guide?revision=1` using the playlist’s current revision. Android parses XMLTV on the device. Send normalized UTF-8 JSON records as `text/plain` with a newline after every record, including the final count. For example, a single programme would use this body.

```jsonl
{"channel":"news.example","start":1797379200,"stop":1797381000,"title":"Headlines","description":""}
{"end":1}
```

All fields are required. Times are Unix seconds with an exclusive stop, at most seven days after start. Channel and title allow 256 characters each, description 512. The stream limit is 512 MiB. The first entry per channel and start time wins. By default only exact live provider IDs and manually assigned IDs in the target playlist are saved. Add `&keepUnmatched=true` to explicitly retain all valid IDs, including feeds with no automatic matches. The response counts saved entries as `processed` and unmatched or duplicate entries as `skipped`. A successful import advances the playlist revision and retains its content handle. HTTP 422 indicates invalid input or zero saved entries. HTTP 409 requires reviewing the current playlist.

Migration 24 adds the optional `artwork` field. When `GET /me` advertises `guideArtwork: true`, clients can include one direct HTTPS image URL of up to 2,048 characters per programme. Keep the serialized record within 8,192 characters. Omit the field for older servers. The server encrypts the link before staging. Guide responses indicate availability with `hasArtwork: true` and omit the URL.

Use `GET /guide/artwork?media=42&start=1800000000&playlist=7` with the listing’s adjusted start time. Omit `playlist` for the combined guide. The response includes `title`, adjusted `stop` and `url`. Check the listing still matches before downloading. If the programme has no usable image, add `&library=1` to look for one unambiguous poster from visible profile sources. A listing with no such match returns a null URL. Missing, hidden, disabled or foreign entries return HTTP 404. Import permission is unnecessary for reading. Never log the response or forward Nuvora credentials to the image host.

Migration 25 adds optional `archiveDays` to listings from an archive-enabled playlist item. For an ended broadcast whose adjusted start is within that many days, send `POST /media/{id}/replay`. Copy the exact title and adjusted Unix times from the guide. Omit `playlist` in the combined guide.

```json
{"playlist":7,"start":1800000000,"stop":1800001800,"title":"Headlines"}
```

HTTP 201 returns `playbackId`, `zone` and the sensitive `liveUrl` used to construct the [archive request](providers.md#xtream-catch-up) on the device. Never play this URL as a fallback. Renew and release the reservation normally. Skip live start reporting and progress updates. Missing, changed, hidden, unauthorized or expired listings return 404. The account playback limit returns 409.

When `GET /me` advertises `guideCountsVersion: 1`, show the grid immediately. Once navigation settles, use authenticated `GET /guide/counts?anchor=42&position=37`. Send the first row’s `id` as `anchor`, its `channelPosition` as `position` and the same `playlist`, `favorites`, `group` and `customGroup` filters as the grid. The response contains only `total` and `preceding`. Both counts refer to the current visible channels in one snapshot. HTTP 409 means the row moved or is no longer visible. Discard results for a previous page, filter or profile. Keep the grid usable when the count is unavailable.

For clients using inline counts, pass `totals=true` to include `total` for the current channel filters and `preceding` for the count before this page. Add the one-based row to `preceding` to show the current channel position.

Use authenticated `GET /guide?ordered=true&start=1800000000&after=0&favorites=false` for the grid. Supply a nonnegative Unix timestamp in seconds. The optional `playlist` ID scopes both labels and listings to one enabled source. Set `favorites=true` to return only favorite live channels. The result uses the library page format, with at most 12 visible live channels in saved order. Pass `next` as `after` until it is null. Keep the same filters when paging.

By default, each channel has a `guide` array containing up to 48 programmes in start order that overlap the three hours beginning at `start`. The time range excludes its end. Listings ending exactly at the start are excluded too. Channels with no match have an empty array. For dense schedules request a new window at the end of the last returned programme.

For numeric tuning, use authenticated `GET /guide/number?number=42&playlist=7&favorites=true`. Supply an exact personal channel number from 1 to 999999. The optional `playlist`, `group`, `customGroup` and `favorites` filters have the same meaning as in the guide. The response is a single page with `next: null` and at most one live row in `items`. Missing, hidden and out-of-scope numbers return an empty array. Invalid input returns HTTP 400. Lookup requires no import permission and reserves no player slot.

For the live information overlay, use `GET /guide/channel?media=42&start=1800000000`. Supply a positive media ID and a Unix timestamp in seconds. The optional `playlist`, `favorites`, `group` and `customGroup` filters match the guide. The response contains `items` with at most one matching live channel and `next: null`. A hidden, missing, filtered or foreign channel returns an empty list. Live rows include `playlistName` for the enabled playlist used to look up listings. This respects the selected playlist when a stream belongs to several. A visible channel without listings still has a playlist name and an empty `guide`. Older servers may omit `playlistName`. The lookup never starts playback or updates history.

For the mini guide, use `GET /guide?ordered=true&nowNext=true&start=1800000000&anchor=42`. Each `guide` array contains at most one listing airing at `start` and the first listing starting later, even beyond three hours. A gap can return just a future listing. Use the same visibility filters and paging cursors as the grid. Check the first row’s ID before switching to an anchored channel. Reading this endpoint does not reserve a playback slot.

Migration 15 adds search and group indexes. Guide reads share the same account, optional playlist and favorites scope. None require import permission. Encode query values as UTF-8 URL components.

- `GET /guide/groups` returns `groups` and `more`. Pass the last group as `afterGroup` for the next page. The empty string is a valid group.
- `GET /guide/channels?q=station` returns up to 50 matching channel IDs and display names in `items`, plus `more`. Pass the last ID as `after`. The current guide filters apply, including favorites, playlist, group, hidden channels and personal groups. No programme listing is required.
- `GET /guide/search?q=eve%20new` searches programme titles across all imported dates. Use 1–120 characters with at least one word. All word prefixes must match. The response has `items` and `more`. Each item carries media `id`, channel name `channel`, programme `title`, `start` and `stop`. Pass the last start and media ID together as `afterStart` and `afterChannel`. Both lists return up to 50 entries.
- Supply `group` on search or grid requests for exact channel group matching. Omit it for all groups, or use `group=` for ungrouped channels. To jump to a hit, request the grid with `ordered=true`, `anchor` set to the media ID and a time window covering the listing. Omit `after` for that request. For backward navigation pass the returned `previous` as `after`. Zero is valid. Missing or null means there is no earlier page.

Migration 16 adds playlist-specific guide corrections. Both operations below require playlist import permission, ownership and an enabled live item. The media ID comes from the playlist’s guide page.

- `GET /playlists/{id}/guide/{media}` returns the playlist `revision`, automatic `provider`, nullable manual `channel`, signed `minutes`, up to 50 distinct imported XMLTV `ids` and `more`. Supply `q` for a literal substring search and `after` with the last ID for the next page.
- `PUT /playlists/{id}/guide/{media}` accepts `{"revision":2,"channel":"regional","minutes":-60}`. A channel is an exact XMLTV ID of up to 256 characters or null for automatic matching. IDs can be assigned before import. Minutes must be an integer from −1440 to 1440. Positive offsets move start and stop later. Null and zero remove the override. Success returns the new revision. Reload settings on HTTP 409.

The grid, current and next listings and programme search all report adjusted Unix seconds. Use adjusted starts in search cursors. The original XMLTV records stay unchanged.

Live titles in `GET /library` and `GET /home` may include a `guide` array with the current programme and the next scheduled one. Each contains `start`, `stop`, `title` and `description`. A future listing may appear without a current one.

### Personal channel groups

Migration 18 adds private channel groups for each signed-in account. Playlist import permission is unnecessary. Names are trimmed, case-sensitive and unique per account. Use 1–48 characters following the playlist name rules. The limit is 100 groups.

- `GET /channel-groups?media=42` returns `{"groups":[{"id":7,"name":"Weekend","revision":1,"member":true}]}` in ID order. Omit `media` to list groups with every membership flag false.
- `POST /channel-groups` accepts `{"name":"Weekend","media":42}`. Omit `media` for an empty group. Creation and initial membership commit together. Success returns HTTP 200 with `{"id":7}`.
- `PUT /channel-groups/7/members/42` accepts `{"revision":1,"member":true}`. Set `member` to false to remove the channel. Adding requires a live channel in an enabled source.
- `PUT /channel-groups/7` accepts `{"revision":2,"name":"Saturday"}`. Use `DELETE /channel-groups/7` with `{"revision":3}` to remove the group and its memberships. Channels remain in the library.

Successful updates and deletions return HTTP 204. Each update advances the group revision. Reload groups after editing. Malformed input returns 400. On 409, review current names, group count, membership and channel availability before retrying.

Supply `customGroup=7` on `GET /guide` and `GET /guide/search`. This intersects with playlist, favorites and provider category filters. Unknown or inaccessible group IDs yield empty results. Omit the parameter to clear it. The provider group picker at `GET /guide/groups` stays independent.

### Channel names and numbers

Server migration 19 supports personal labels for live streams. Both operations require a signed-in owner of the media. An optional playlist ID selects an enabled live source for validation and the provider title. The override applies across all live sources of that stream.

- `GET /media/42/channel?playlist=7` returns `{"original":"Regional TV","name":null,"number":null,"revision":0}`. Omit the query parameter when editing from the global guide.
- `PUT /media/42/channel` accepts `{"playlist":7,"revision":0,"name":"Evening news","number":718}`. Omit `playlist` for the global guide. Both label fields are required. Use null to clear either field. A name must be nonblank, on one line and at most 80 characters. Numbers are integers from 1 to 999999.

Success returns 204 and advances the label revision. Reload after editing. Malformed input returns 400. A missing, inaccessible or non-live channel returns 404. On 409, fetch the current label. A changed revision requires review. If unchanged, the number belongs to another stream in the account.

Home, library and guide responses use the effective title, such as `718 · Evening news`. Programme search uses the same label for `channel`. Library queries also match the provider title. The label revision is separate from the progress revision.

### Channel logos

Migration 22 adds signed-in logo operations. Import permission is unnecessary. Supply `playlist` only for a specific enabled playlist.

- `GET /media/42/logo?playlist=7` returns `revision` (initially zero), nullable `pixels` and a nullable private `provider` HTTPS link. Only request this for editing. Avoid logging the response.
- `PUT /media/42/logo` accepts `{"revision":1,"pixels":null,"playlist":7}` to clear a logo. To save one, send a standard Base64 string of exactly 32,768 characters. Encode 96 × 64 pixels in row order from top left, four bytes per pixel in alpha, red, green, blue order with unpremultiplied color. The JSON body limit is 65 KiB to accommodate escaped slashes.
- Home, Library and guide items include `logoVersion` when a live channel has a saved logo. Send `POST /channel-logos` with `{"ids":[42,51],"playlist":7}` for 1–50 uncached IDs. Match returned `items` by `id` and `revision` before using `pixels`. Inaccessible, missing or cleared logos are omitted.

Save returns 204 and advances the revision. Invalid input returns 400, an unavailable channel 404, a stale revision 409 and a full library 422. Reload and review conflicts. At 1,024 saved images, replacing and removing existing logos still work.

### Live channel order

Migration 21 adds `channelPosition` to rows from `GET /guide?ordered=true&start=…` and `GET /library?kind=live`. Treat paging cursors as positions. Older guide clients can omit `ordered` to keep ID order. An `anchor` requires `ordered=true` and cannot be combined with a nonzero `after`. Check that the requested channel is present after a jump.

Send `PUT /guide/order` with the reviewed IDs and their `channelPosition` values. Include `playlist` only when choosing from a single playlist.

```json
{ "playlist": 7, "source": { "id": 42, "position": 18 }, "target": { "id": 13, "position": 2 } }
```

The source moves before an earlier target or after a later one. All playlists share the account’s order. Import permission is unnecessary. Success returns 204. Reload the guide after saving. Invalid data, identical IDs or identical positions return 400. If either channel has moved or is unavailable in the requested scope, the server returns 409. Review current positions before retrying.

### Hidden live channels and provider groups

Migration 20 adds account-scoped display preferences. All three routes require authentication. Playlist import permission is independent. Use these operations with IDs from the guide.

- `POST /guide/hidden` with `{"media":42,"playlist":7}` hides that stream in all live sources. Omit `playlist` when selecting from the global guide. To hide a provider category instead, include `"group":"News"`. An empty string selects ungrouped channels. The group must match the selected live entry in the reviewed source.
- `GET /guide/hidden` returns `{"items":[{"id":13,"media":null,"name":"News"},{"id":12,"media":42,"name":"718 · Evening News"}],"more":false}`. A null media ID identifies a group. Channel names reflect the label at hide time. Pages contain up to 50 entries, newest first. Pass `?before=12` using the last entry ID to read older rows.
- `DELETE /guide/hidden/13` restores that entry. Use its hidden entry ID, distinct from the channel ID. Restoring one entry leaves other filters in effect.

Writes return 204. Invalid input returns 400. An unavailable source or missing entry returns 404. Duplicate hides and a changed category return 409. Reload before retrying. Hiding affects browsing queries only. It grants no permissions and provides no playback restrictions.

## Nuvora Addons

Migration 46 adds empty-by-default `addonDisabled` and `addonHidden` lists for connection and profile settings. Keys are `movie`, `series`, `meta`, `subtitles`, `live`, `guide`, `playlist`, `home`, `search` and `catalog:<type>:<id>`. Existing installations retain their assignments. Home controls automatic display. A catalog can remain available in the catalog picker.

- Administrators can call `POST /admin/connections/inspect-addon` with `lan` and a stored connection `id` or `endpoint`. Save `addonDisabled` with the connection. The optional M3U URL is `endpoint.playlist`.
- Editable profiles use `PUT /connections/{id}/addon-hidden` with `revision` and `hidden`. This replaces only the profile list. Android applies the union for Direct. Server-mediated requests enforce the union before returning resources.
- `POST /connections/{id}/addon` accepts `revision`, `resource` and, for declared lookups, `type`, `id` and an optional string map `extra`. Resources include `manifest`, `catalog`, `meta`, `stream`, `subtitles`, `caption` and `playlist`. A dated TV catalog returns `metasDetailed`. Pass a subtitle `ticket` to `caption` for base64 bytes. Pass a playable `selection` to `POST /connections/playback`. Both expire after 30 minutes. Unsupported results carry an `unsupported` label. Direct devices continue to fetch resources themselves.

Caption rows can include `format`, `sdh` and `forced`. To download a subtitle on sync version 6, send `Accept: application/octet-stream` on the addon POST with only `revision`, `resource: "caption"` and the caption `ticket`. The response streams up to 48 MiB. The earlier JSON response retains the 1 MiB limit. Both paths check the ticket, permissions and current assignment.

Authenticated `POST /addons/playback` accepts `{"origin":"https://video.example.org","addons":["https://addons.example.org"]}`. Supply canonical HTTPS origins for media and the addons used for the catalog, stream and optional subtitle. A successful 201 contains only `playbackId`. Account and provider limits return 409. Use the usual renewal and release routes.

Migration 37 retires the host rules. Older clients can still read an empty list from `GET /addons`. The server ignores the legacy playback revision. Use profile assignments for server-managed addons. See [Android addon security](../SECURITY.md#nuvora-addons).

## Synchronization

Check for syncVersion 1 or higher on GET /me. GET /sync/snapshot returns epoch, cursor, locks, records and more. Page GET /sync/changes?epoch=UUID&after=CURSOR until more is false. Use POST /sync/push with epoch and up to 50 edits containing id (UUID), name, base revision, value and optional seed. Handle ok, stale and locked results separately. HTTP 409 requires a fresh snapshot. Authenticated WebSocket /sync/events sends a sync hint. Forward Upgrade and Connection through the proxy. POST /sync/lease claims or finishes a playlist or guide refresh. Dashboard uses GET /sync/devices and GET or PUT /users/{id}/sync. All paths use the /api prefix.

Administrator routes include GET and POST /backups, GET and DELETE /backups/{name}, PUT /backups/schedule and POST /backups/preview and /backups/restore. GET /backups reports `archiveLimit` in encoded bytes and `progress` counts for queued work, failures and unmatched records. Server v3 exports support `settings`, `lists`, `activity` and `providers`. Old `library` selections map to connection configuration. Preview returns `legacy`, `users`, `logins` and profile matches in `accounts`. For missing regular users in full Settings restores, supply `users` entries with username and a fresh password. Each profile’s `family` entry may supply create, pin and a map of saved grants to existing login IDs. GET /backups/{name}?download=1 streams an authenticated octet-stream attachment. Without the query, downloads return a JSON file field up to 128 MiB. POST /backups/uploads with text/plain streams the encoded archive and returns a session-bound uploadId. DELETE /backups/uploads/{id} discards it. Supply one of name, uploadId or file (legacy inline JSON, up to 128 MiB) and the passphrase for preview. Confirm with the same file, session-bound review digest, selected sections and replace flag. See [backup operations](backups.md).

## Settings templates and customization

Version 6 adds `sourceIncludeRemux` (default false) and the ordered arrays `sourceReleaseOrder` and `subtitleTypeOrder`. Each array contains each of its [allowed values](../core/sync.ts) exactly once. Preserve the position of Remux when disabled. The client ignores it during automatic selection and keeps manual choices available. Older servers keep using their existing setting names.

With `syncVersion` 2 or later, both snapshot and change pages include `defaults` in addition to `locks`. Apply group defaults over server values and use the member’s choices where present. Locks always win. A null lock uses the inherited value or built-in default. A null preference clears that choice. See [the portable schemas](../core/customization.ts) for supported settings and limits. Rows and navigation are separate ordered arrays. Clients without that data can use the earlier `rows` and `tabs` order.

Version 3 adds `metadataProvider`, `sourceOrder`, `skipRecap`, `skipIntro`, `skipCredits` and `skipPreview`. Segment choices accept `BUTTON`, `AUTO` or `OFF`. Provider choices accept `auto`, `cinemeta` or a managed or addon reference. Source order is a list of up to 500 unique picker references. Use the [portable validation rules](../core/sync.ts) and omit these keys when writing to older servers.

Administrator routes use the following operations.

- `GET /api/admin/setting-sources` lists shared provider labels and selector keys. Pass `?profile={id}` for enabled profile assignments and personal playlists. For addons, `GET /api/admin/setting-sources/{id}` returns three support flags for metadata, movie streams and series streams. Apply import restrictions before offering choices.
- `GET /api/settings-templates` lists saved templates and revisions. `GET /api/settings-templates/member/{id}` reads the eligible saved settings for a regular member.
- `POST /api/settings-templates` with `action` set to `save` takes `name`, a nonempty `settings` object and optionally `version` containing the existing `id` and `revision`.
- Other POST actions take top-level `id` and `revision`. Use `delete` to remove a template. Send `members` with 1–100 distinct regular account IDs for `preference`, `reset`, `lock` or `release`. For locks and releases, `whole: true` covers every key in the included categories.
- For `default` or `inherit`, send the appearance group ID as `group` or null for server defaults. Only keys in the reviewed template are added or removed. Reload and review on a 409 conflict. Applying a template is transactional and creates audit entries.
