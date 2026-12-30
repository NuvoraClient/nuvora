# Nuvora architecture

## Nuvora Server

[Nuvora Server](docs/rust-migration.md) uses Rust 2024, Tokio, Axum and SQLx with PostgreSQL 18. The database crate embeds the versioned SQL scripts and keeps the same transaction lock and migration table as beta 4. Tests compare all 56 PostgreSQL scripts, exercise populated upgrades and check password, session, archive and media key compatibility. Keep managed accounts, encrypted data and relay authority inside the server boundary.

The final Alpine image contains the native server, static Dashboard, web assets and notices. The server performs signed SMB reads with smb-rs, using private addresses and a read-only account. Node builds the browser bundle and drives tests and the one-time PGlite transfer. A comparison script extracts the pinned beta 4 sources into the ignored build directory for isolated compatibility tests. Production runs one backend at a time.

The permanent requirements live in [PROJECT_SPEC.md](PROJECT_SPEC.md). The first acceptance path is section 31. These decisions separate the working foundation from planned adapters.

## Android TV preview channels

Each TV keeps its own opt-in choices per profile. Android's preview provider can display titles, episode info, progress and cover art outside the app. Publishing starts only after a disclosure in Settings. Rows are limited to 16 distinct works. Combined favors a partial checkpoint over an upcoming episode for the same series. Continue watching uses the same suppression rules as Home.

Continue watching, Next up and Combined use a 640×360 JPEG and a 16:9 aspect ratio. Only the episode badge is part of the image. Publish the title, duration and resume position in provider columns. Supply the same wide URI and aspect ratio in the TV provider’s poster and thumbnail fields. Home and TV rows resolve the exact season and episode even when a checkpoint contains only series art. Prefer the landscape still, reject portrait episode covers and retry missing stills after showing a landscape fallback. Center-crop portrait-only movie artwork for wide cards. Version and scope the cache keys by rendition so Watchlist can keep a poster for the same work without changing the launch token.

Only app-owned preview rows are reconciled. Serialize content-provider writes, cancel obsolete work and rotate link tokens on an owner change. Remove rows and revoke artwork grants on profile changes, sign-out or observed revocation. The TV sees an explicit activity intent with an opaque token and a local poster URI. Keep source URLs, access tokens, account IDs and profile selection out of the intent. Verify the active token, lock the viewer, use the existing PIN and profile grant checks, then resolve the token against current results. A link can only open details.

## Android addon resources · schema 46

Personal settings stay in the encrypted installation record. Assignment restrictions and profile visibility live in separate JSON arrays and survive backup and restore. The Android directory combines enabled installations and profile assignments. Direct clients use the publisher transport. Server-managed and Full proxy connections resolve through the authenticated resource endpoint. A short manifest cache shares publisher reads while each request checks assignment, revision and permissions. Media choices and captions have separate sealed grants.

Android preserves canonical progress keys separately from addon video IDs. Live TV uses a profile and addon specific guide index, with playback URLs resolved at tune time. The track menu renders validated subtitle cues against the current playback clock.

## Family profiles and provider routing · schemas 34–42

These decisions supersede account and device preferences and the direct-only provider paths described in earlier milestones. See [Family setup](docs/family.md) for the coverage matrix.

The account authenticates a person and owns sessions, login policy and device limits. A session can have one active profile. A profile grant is checked on selection and on scoped requests. The profile owns library, playlist, guide, preference and journal records. Many accounts can share it. Schema 38 gives profiles stable UUIDs and makes login provisioning explicit. The setup owner and explicitly created private profiles have a created_for link for earlier Dashboard compatibility. The link is cleared on account deletion and does not authorize access. Further profiles use the same sequence to avoid collisions. Membership comes exclusively from profile_access. Never infer access from equal identifiers.

Migration 42 removes account, profile and playlist recording flags. Watch access covers capture and timeshift on supported live channels. Capture checks the active profile and account at review, reservation and renewal. The Dashboard changes login status without resending profile permissions. Administrative events can reference a profile or connection by ID. Display names for profiles are resolved at read time. Connection audit entries exclude private URLs and credentials.

Migration 37 separates deletion of an account from deletion of a profile. Removing a login cascades to sessions and grants. Audit references retain a numeric identifier so a reused username cannot inherit old events. Profile deletion verifies the reviewed revision, releases playback and sessions, removes indexed playlists before their restricted provider references, then cascades to profile-owned data. Shared connections survive even if they have no assignments.

A shared connection can target all profiles. The server serializes profile creation, connection assignment and provider restore on the server settings row. It materializes one assignment per profile and retains its enabled flag during edits. The updater fills missing indexes without refreshing current profiles again. A scoped backup cannot create an all-profile assignment.

Server-managed connections have independent identities, encrypted endpoint data, revisioned policy and profile assignments. A profile-only connection has an owner. The provider index is published independently for each assignment. A full relay URL is a process-local capability for one upstream resource tied to a live playback reservation. The server validates destination addresses, pins DNS resolution, rewrites manifest references and checks reservation validity during transfers. Regular requests cannot supply a relay destination. Restarting the process invalidates relay capabilities. No reverse client network tunnel or video transcoder is included.

Managed media-server login takes place outside database transactions. The server rechecks access after password exchange and stores the provider session encrypted with the media key. Plex uses a short-lived encrypted link ticket and a separate server selection bound to the session, administrative scope and profile. A public provider origin or LAN permission is checked again by the transport at use time.

AllDebrid, Premiumize and TorBox store encrypted file references in the managed index. A playback reservation precedes file revalidation and resolution. Failures release the slot. Media relays for these downloads use the resulting URL without provider API headers. Metadata providers run independently for the active profile and return a bounded set of display fields and approved image addresses.

Migration 39 keeps detached activity by profile and content reference. New indexes restore a match only when the identity is unambiguous. Recovery reviews match stable profile identities first, then names. Users must already exist for reviewed grant mapping. The server transaction verifies the review and sets new PINs for newly restored protected profiles.

Migration 40 adds selected import sections, preferred group order and optional progress reporting. Each connection downloads a shared catalog once, stages its entries for each profile and publishes in a transaction. The Xtream adapter expands a series on demand. A signed SMB reader runs on Nuvora Server with a private destination and a bounded lifetime. No SMB credentials pass to the client.

Migration 41 separates Direct browsing from Server-managed. Direct catalog databases on Android are scoped by server, profile, connection identity and revision. The device encrypts playback addresses. Profile activity and group preferences use opaque references. Position writes require the expected revision. A transient failure queues Direct catalog activity in that database. No new profile unlock or stream reservation can be issued from local data. The connected player tracks a 45-second deadline on the elapsed realtime clock. A missed renewal keeps the old deadline. Revocation or expiry ends playback.

## Runtime and boundaries

Use strict TypeScript in the browser, desktop, tooling and shared client libraries. Rust server business rules live in `core/rust`, reusable integrations in `packages/*/rust` and HTTP and process adapters in `server/src`. The server handles metadata, control traffic and authorized media relays. Decoding stays on clients. Use bounded workers and streaming I/O for large or CPU-intensive operations.

The browser client and Nuvora Dashboard share [React 19](https://react.dev/versions) and a [Vite](https://vite.dev/guide/) build. Serve both from the API origin. Verify every privileged request independently. The router publishes OpenAPI only for registered handlers. Compare it with the complete beta 4 contract and check shared validation fixtures against TypeScript schemas. REST is authoritative. Authenticated WebSocket invalidations tell clients when to fetch changes.

## Persistence and trust

Use [PostgreSQL 18](https://www.postgresql.org/support/versioning/) in every server environment. Local development uses a persistent container volume. Tests run on disposable databases. PGlite is limited to transfer utilities and compatibility fixtures. Isolate standalone SQLite files from managed accounts, including during network outages. Never downgrade a managed session to standalone. Store individual provider records separately from future canonical metadata.

Stream M3U input into bounded batches. Deduplicate within an owner, retain existing entries on partial failure, and page results by stable key. Never fetch playlist URLs on the server. Reveal the selected stream only to its owner at playback. Encrypt source addresses at rest and keep secrets out of logs. Reject stale progress writes by revision. Settings precedence from lowest to highest is application, server, group, user, device, enforced policy.

Reset a member password, revoke sessions and write the audit event in one transaction. Cascading deletes invalidate pairing codes. Login and pairing recheck the account hash under an [exclusive row lock](https://www.postgresql.org/docs/18/explicit-locking.html#LOCKING-ROWS) during session creation. This prevents a login verified before the reset from creating a usable session afterward.

## Server overview

Authenticate each administrator request before sharing an in-flight measurement. A single database statement counts unexpired sessions and distinct signed-in accounts and sums the transactional library totals by kind. Source check counters aggregate pool wait, shared reads, timeouts and interruptions without storing search text. The Dashboard requests a reading on open or manual refresh. No background polling runs.

Sample process CPU over the query interval with a minimum window of 250 ms. Report resident process memory, database size and local filesystem capacity separately. Missing filesystem data leaves the remaining readings available. Device counts include idle sessions and give no measure of current playback.

## Administrative history

Audit records share the transaction that changes account, device or appearance policy. The read route joins the actor and subject separately. Local owner recovery has no account actor. Return at most 50 events in descending ID order with an exclusive cursor. Validate historical action strings and structured fields against known formats before returning them. Unknown content stays in storage and appears as an unrecognized change.

## QR pairing

The issuing browser renders a local QR code for its own origin using `qrcode.react`. A [URI fragment](https://developer.mozilla.org/en-US/docs/Web/URI/Reference/Fragment) carries the same one-time code used for manual pairing. The receiving browser [replaces the history entry](https://developer.mozilla.org/en-US/docs/Web/API/History/replaceState) to remove the fragment. Android retains masked fields in the current window while a request is pending or rejected. The web clears the masked code on submission. Both flows preview the issuing username through a rate-limited POST and show the account and server before sign-in. The server checks the confirmed username during atomic redemption. It refuses to replace an active session. Android accepts manual entry and renders the same HTTPS link locally with [ZXing Core 3.5.4](https://github.com/zxing/zxing/releases/tag/zxing-3.5.4). The browser test decodes canvas pixels with an independent library.

The issuer checks and cancels codes by sending a POST body. The query requires both the authenticated session and the digest of the displayed code. A stale cancellation leaves a replacement untouched. The browser checks every five seconds while the code is open and also has a local display deadline. Closing the dialog lets a user enter the code on a second device until it expires.

Android uses a monotonic display deadline and its existing foreground session check. It requests [FLAG_SECURE](https://developer.android.com/security/fraud-prevention/activities#flag_secure) on the pairing screen. Pausing discards the code and cancels pending display requests. Only an explicit cancellation or replacement invalidates an unused code early while the issuing session is active.

## Device sessions

Keep the device ID stable across rotation. Migration 4 separates access expiry from the absolute session deadline and links used refresh digests to the device. Use a conditional update and a second statement at READ COMMITTED to detect concurrent reuse. Commit revocation before returning a rejection. This follows the replay handling in [RFC 9700 section 4.14](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14).

Each listed device is one unexpired session. Owners can inspect regular members’ sessions and revoke a single session. The delete checks the member, session and non-administrator role together. It commits with an audit event. Pairing and token history cascade on deletion. Persistent device preferences survive revocation.

For reviewed sign-out, the caller’s device row carries a digest of account ID, current session ID and the ordered list of other session IDs, names, active player counts and latest active player IDs. A replacement player changes the latest ID even when the count stays constant. Token rotation leaves the session ID unchanged. The digest checks freshness. The authenticated request supplies identity and authority.

The server takes the same account lock as login, pairing redemption and playback start. It locks session rows and the other devices’ reservations before rebuilding the list in a fresh statement, checking access expiry again. A mismatch aborts the transaction. Only the reviewed IDs on this account can be deleted. A sign-in waiting on that lock survives the operation. Current-session pairing, playback and renewal remain available. No configuration transfer permission changes.

Migration 10 stores an optional name on each session. The account can rename any of its unexpired sessions. The Dashboard shows names read-only for member accounts. Session renewal preserves the name. A new sign-in starts unnamed, even on a known installation. Names and user agents are display metadata. Authorization, revocation and audit events use the server-issued ID.

Migration 7 adds a nullable positive session limit for regular members. Login and pairing lock the account with `FOR UPDATE`, count active sessions in a subsequent statement at READ COMMITTED and insert the new session before releasing the lock. A pairing code is consumed in that transaction, so reaching the limit leaves the code usable until it expires. Existing sessions can renew at capacity. Session identity comes from the server. An installation ID has no bearing on the limit.

Ajv validates JSON without type coercion. In particular, zero cannot be coerced to the unlimited value. Numeric path and query parameters still require conversion from strings.

The browser shares a pending renewal within a tab, then uses [Web Locks](https://developer.mozilla.org/en-US/docs/Web/API/Web_Locks_API) and rechecks access across tabs. Environments without Web Locks coordinate only within one tab. Concurrent refresh from separate tabs there may require signing in again. Android synchronizes exchanges and persists both replacements together before retrying.

## Playback reservations

Migration 9 adds a nullable member limit and a table of short-lived player reservations. Each reservation refers to the stable session ID. It stores no title or provider address. The start transaction locks the account before checking the live session, media ownership and available slots. Reading the count in a subsequent statement serializes competing starts with each other and with policy edits. Only a successful start returns a decrypted URL.

The browser serializes starts and releases within a tab. Android uses its existing serial network dispatcher and foreground check. Clients renew every ten seconds, stop on failed renewal and release on close. Migration 45 adds an idle paused state. Android holds Media3 and its samples, blocks new upstream opens and drains range-capable readers after 750 ms. A later read resumes at the first unread byte. Continuous readers keep their slot until idle. An idle relay loses read access but keeps its identity. Resume serializes account, profile and provider checks against competing starts. Legacy clients still release on pause. Expired reservations stop counting after 45 seconds and are pruned on new starts. Session deletion cascades immediately. The overview counts reservations separately from signed-in sessions.

Android monitors both playback intent and actual playback using [Media3 player events](https://developer.android.com/media/media3/exoplayer/listening-to-player-events). End and terminal errors close the reservation. A legacy pause also closes it and requires a new start. During a buffered pause, the same engine waits for authorization before new reads. Temporary buffering keeps the reservation.

Android distinguishes a pending playback request from other loading screens. Back or an activity stop cancels the pending start and restores the previous browsing context. The opening mutex covers release of a late reservation before another start can proceed. Stopping an active player saves eligible progress and detaches Media3. Returning to a connected title requests fresh authorization before creating a player.

The Android track menu reads Media3 track groups from the active video player. Each native choice targets one supported group and index. Selecting audio or text replaces only that type’s override. Subtitles Off clears and disables text until another text track is selected. The dialog observes track changes while visible and closes on player release. The playing screen carries selection parameters in memory through reauthorization of the same title. A new play action starts with the saved device defaults. No stream track metadata is stored on disk or sent to Nuvora Server.

The encrypted catalog checkpoint in unified database version 4 links a movie or series to episode art and the last played installment per library. Schema 7 migrates these records when the profile opens. The catalog can retain a checkpoint even if a playlist drops out of the ten most recent entries. Playback always resolves the chosen source again.

For movies and episodes, the speed button changes the current Media3 player in place. Its listener observes playback parameters, including changes from the built-in player controls. The playing screen holds the speed in memory alongside track selections and the optional subtitle file. Reopening that screen after an app switch or legacy pause restores the speed on the new engine before preparation. A fresh play starts at 1×. Checkpoints always use the current media position. A nonstandard rate on an encoded HDMI route requests decoded audio and prepares the same player again at its current position. Speed changes leave reservation and progress rules unchanged.

Android saves the language, subtitle mode, size, style and seek intervals in private preferences under the existing library scope. The local library and signed-out direct playback share one scope. Connect caches the hash of the server origin and authenticated username from the first successful account read. Missing connected identity uses the defaults. Access checks and session renewal remain independent of preferences.

For movies and episodes, the ExoPlayer builder receives the saved rewind and fast-forward increments. Missing or unsupported intervals fall back independently to 5 seconds back and 15 seconds forward. Media3 handles the buttons, media keys, available commands and seek bounds. On older servers, after a connected pause releases the reservation, an explicit seek queues a revision-checked progress write on the same serial dispatcher as the next authorized start. The old player stays paused. A completed title clears its resume point.

For movies and episodes on touch layouts, only unhandled background taps reach the PlayerView gesture handler. It defers a single click for Android’s double-tap timeout and calls the same available seek commands as the media buttons. Touch exploration, mouse input and TV retain native handling.

Before preparing a video, Android applies [Media3 track selection parameters](https://developer.android.com/media/media3/exoplayer/track-selection) to a fresh engine unless the open title already has manual choices. Automatic retains platform behavior. A requested text language or Forced only clears system caption preferences for this player and ignores the stream’s default subtitle flag. With no preferred text language, Media3 can still select forced subtitles matching the active audio. Off disables the text type. Radio keeps its existing audio-only setup.

The preview and player apply the same appearance to Media3’s [SubtitleView](https://developer.android.com/reference/androidx/media3/ui/SubtitleView). Each new player reads both options independently of track selection, including after reauthorization. Missing or unknown values follow Android’s caption defaults. Explicit sizes scale the standard fraction of the subtitle viewport height. Custom styles turn off embedded text formatting so a cue cannot override the chosen contrast. A size change alone leaves embedded colors intact. The preview crops the top of a 300 dp subtitle area over the built-in landscape to show a readable sample without starting playback.

Android opens a movie or episode with one external subtitle track through the [system document picker](https://developer.android.com/training/data-storage/shared/documents-files). The pending choice belongs to the source, browsing screen and title that launched it. The app accepts a temporary content URI, checks strict UTF-8 and validates timed text with the [Media3 subtitle parser](https://developer.android.com/reference/androidx/media3/extractor/text/SubtitleParser) off the main thread before requesting the stream. Limits are 1 MiB per file, 5,000 timing lines, 8,192 characters per block and eight simultaneous cues per parser output.

The playing screen holds the bytes in memory. Media3 merges a byte-array source with the authorized video. A preferred file label selects the new track before preparation while retaining audio preferences. Later manual choices take precedence, including after reauthorization. Closing the title drops the file. The app never persists the document grant or sends the file or its URI to the server.

The device list exposes a count and the latest active reservation ID. A remote stop locks the selected session and compares both values with the deleted rows. The account lock serializes new starts, so a replacement always has a larger ID. A mismatch rolls back the deletion. Administrator stops commit with an audit event. The session and its pairing code remain valid.

## Android picture, timing and diagnostics

The playback options dialog writes picture and timing fields to the existing device preferences only while its playing screen is current. The player reads them on creation, including after connected reauthorization. The video view retains the source aspect ratio for reset and scales only the video surface for crop and zoom. It recalculates the scale after layout changes.

Media3 normally uses the audio sink as its clock. A [forwarding renderer](https://developer.android.com/reference/androidx/media3/exoplayer/ForwardingRenderer) adjusts the position supplied to video rendering and its next progress calculation. A positive audio delay advances the picture relative to the audio clock. Text receives the same adjustment minus the subtitle delay. Without selected audio, only the subtitle delay applies. Values are in media time. New offsets affect upcoming frames and cues. A large change can hold or skip frames during adjustment. The engine's clock, seek targets, playback reservations and progress revisions are unchanged.

The chapter list reads [Media3 chapter entries](https://developer.android.com/reference/androidx/media3/extractor/metadata/Chapter) from track metadata. It adds the current period's position in the window, filters hidden and out-of-range markers, merges duplicate times and recycles visible rows. Selection rechecks both metadata and seek availability before calling the player.

Playback statistics identify DASH and HLS from the active manifest or media item before considering the track container. A direct live source has a per-tune transfer listener. The loader counts bytes atomically and the player thread divides the change by at least four seconds of new media, measured at the buffered end. Replacing the source detaches the old counter, including when switching to HLS. These readings stay in memory.

Each engine has its own bandwidth meter. [Bandwidth samples](https://developer.android.com/reference/androidx/media3/exoplayer/analytics/AnalyticsListener) supply transfer bytes, elapsed time and the player's estimate. The statistics screen reads active formats, video counters and buffered duration every second while visible. No stream addresses, diagnostic logs or account data are collected or transmitted by this feature.

## Android display and decoder selection

Each engine reads the output settings from the existing device and library scope. The default uses Media3’s seamless [frame rate hints](https://developer.android.com/media/optimize/performance/frame-rate). Only an explicit preference enables a window mode request. The primary video waits 800 ms for playback to settle, then matches its frame rate times playback speed against the display’s supported modes. A fixed frame rate estimator reads presentation timestamps when the source omits the rate. The second player sends no frame rate hint.

Match integer multiples within 0.01 Hz. Prefer the selected resolution, then the original mode when compatible. If no source-sized mode matches, try the original size. Without a usable rate, keep the original refresh rate. Android can decline the request. Clear the override on exit, playback end, failure, multi-window entry or loss of the video track. No system display settings change.

A mode change can cause the HDMI receiver to disappear temporarily. When audio is selected, require PCM output or a supported alternate AAC, raw or MPEG audio track before requesting a disruptive switch. An explicit audio selection rules out an automatic alternative. Allow Media3 to reselect a track during HDMI negotiation. If the player had sound selected before the switch and loses all selected audio for four seconds, withdraw the mode request and suppress further switches on that engine. Playback authorization, progress and saved preferences remain unchanged.

For [HDR playback](https://developer.android.com/media/grow/hdr-playback), keep the video surface and rely on Media3 track support. Android 14 and later expose HDR types per display mode. Skip incompatible modes for known HDR sources. Older versions provide display-wide capabilities. The statistics dialog reads decoder profiles separately on a worker and reports the active Android display mode and audio track encoding.

The video selector reorders the platform’s secure and tunneling candidates without discarding alternatives. Media3 [decoder fallback](https://developer.android.com/reference/androidx/media3/exoplayer/DefaultRenderersFactory#setEnableDecoderFallback(boolean)) applies during initialization. A missing video decoder stops an otherwise audio-only movie before progress reporting. Automatic audio uses the route-aware Media3 sink. Turning passthrough off restricts direct input to PCM so the player selects a decodable track. No media address or capability report leaves the device through these controls.

## Playback adapters

Android is the first connected playback client. The web build serves the Dashboard and profile tools. Browser video and HLS checks run in an isolated test page outside the shipped build. Choose mpv for desktop direct play and evaluate packaging and licenses before distribution. Target SwiftUI with [AVPlayer](https://developer.apple.com/documentation/avfoundation/avplayer) on Apple devices and Kotlin with [Media3](https://developer.android.com/media/media3/exoplayer/supported-formats) on Android and Fire TV. Native clients consume the HTTP contract. Share test vectors for offline implementations. Native focus, remote input and device decoding need hardware checks. Browser success cannot certify TV playback.

## Android Home catalog rows

Built-in and custom paginated poster rows use horizontal RecyclerView adapters. Each adapter retains loaded items and their page offsets for reverse navigation. Detaching a tile cancels its artwork request and drops its drawable. A shared semaphore permits up to three concurrent saved-title lookups across rows. The order follows the original list.

First entry to Home, Movies or Series keeps the real layout under a loading circle until the visible card bindings and header settle, with a two-second artwork deadline. Starting on other destinations and returning to a page skip this gate. Directional input can reveal the page and a Select press that began during loading is consumed through key-up. Sidebar labels, full-row focus outlines and their gradient fade independently of the fixed icons and content bounds. Search and the compact catalog filter menu route directional input directly to the results grid. Up from the first row returns to the corresponding control.

A single scroll observer groups artwork by row. Wait 120 ms after movement before warming nearby cards in the direction of travel. Pagination still requires visibility. Release distant drawables and cancel speculative work after the viewport has moved on. Fixed image slots avoid size changes during binding. Each page admits two newly decoded card images per display frame. Memory hits and the focused header bypass that queue.

Home previews and series headers have no playback buttons. A single selection owns the landscape, optional logo and title metadata. A complete memory hit can display immediately. Uncached requests wait 65 ms on a new step or 145 ms during rapid movement, and wait for horizontal scrolling to settle. During vertical movement, prepare images in parallel and let the focus animation finish within the same deadline. Hold the outgoing preview until the new one is ready or the 500 ms browsing deadline expires. Drive the backdrop, logo and text layers from one animation fraction. Paint one result per selection and keep late improvements in cache until a revisit. Never substitute portrait art for the backdrop.

The default layout seeds the header with the first visible Continue watching title without waiting for a public catalog. A custom layout can nominate a different row. Home can remain attached behind one detail page within the current screen when the artwork budget exceeds 8 MiB and there are no pending viewer actions. View-local images may finish in the background. Late catalog, saved, custom, Next up and addon rows wait for Home to return before attaching. Changing the list or playback status, a replacement screen, or navigation away discards it. Details opened from Continue watching and Next up carry episode coordinates. Only explicit playback actions and in-player advancement request a source. Selecting an episode plays that episode. Its hold menu binds to the exact episode ID for playback, watched state and matching checkpoint visibility. List and collection changes apply to the series. Changing watched status for a whole season requires confirmation. Watched updates patch the current cards and count in place.

Android stores the last known title logo URL, artwork URLs, synopsis and display facts with the encrypted local resume point. Older records can omit all of them. Sync and both Offline activity exports build their JSON from the same explicit set of portable progress fields.

Android distinguishes all resume points from the visible Continue watching row. Sync version 5 adds a profile-owned `dismissed:<digest>` journal value that identifies one position on one playable. A fresh local progress write clears it. Another position also stops matching on older clients’ writes. The hidden point still owns its playlist matches and can be resumed from details. Before the first compatible sync these records stay local. Revision-zero entries seed after the full snapshot, so existing server records and tombstones win. Offline scope never publishes these changes.

Saved lists keep the discovery page, cursor, scroll offset and focused ID while a catalog title is open. Returning re-queries membership through the previously loaded page. A saved catalog ID can resolve details independently of the device’s scanned editions. For private titles the banner uses cached local metadata and never searches by filename. An indexed playlist action must resolve the same ID, media kind and title before exposing that item’s checkpoint controls.

## Connected Home

Migration 11 records the time of each accepted progress write. A partial index covers movies and episodes with positive progress. Existing resume points sort after timestamped entries, with descending ID breaking ties. A reset to zero removes the title from Continue watching. Reimport keeps the original ID and progress.

One authenticated query returns four bounded rows from the same snapshot. Favorites and recent titles use the existing owner indexes. Home omits provider identifiers and playback addresses. Starting playback still requires the reservation endpoint.

Movies, Series and Search share a paged poster grid. An independent cursor per catalog lets Search append results as each source responds. Back reuses the last complete page per destination and restores the selection. The Media list requests artwork only for rows visible after a short pause. A page-local bitmap cache is bounded at 3 MiB. A late result can only fill the matching visible row.

Android starts connected accounts on Home. Screen state distinguishes Home and paged Library so closing Devices or the player returns to the originating surface. The view model retains the selected Home control and scroll offset in memory for the session. Narrow layouts use bottom tabs. TV and landscape layouts use a sidebar. The built-in landscape is drawn from cached paths and the cards use media-type icons until trusted artwork is available.

## Interface

The primary work area pairs a searchable channel list with a persistent player. On narrow screens the player sits above the list. Keep administrative controls in a separate view. Use the specified violet, indigo, lavender and midnight palette with system type, strong focus rings and reduced-motion support. Keep the N mark legible without color.

## Implemented settings precedence

Appearance is the first shared setting. `core/settings.ts` defines theme keys, the API validates writes, and PostgreSQL constrains both the preference and the optional lock. The server resolves the administrator lock first, then device, account, group, server and finally Dark. A nullable preference distinguishes inheritance from explicitly choosing the current default. Migration 5 retains every preexisting choice because the previous schema did not distinguish untouched Dark from a personal choice.

Migration 6 adds a single optional appearance group per member. Deletion [clears memberships](https://www.postgresql.org/docs/18/ddl-constraints.html) without changing personal choices. Group membership confers no permissions. The browser uses [origin-local storage](https://developer.mozilla.org/en-US/docs/Web/API/Window/localStorage) and Android uses a [random installation identifier](https://developer.android.com/identity/user-data-ids) per server. Login and pairing bind the session to a digest of account ID and installation ID. Existing sessions and clients without an ID use a temporary preference deleted with the session. Device writes lock the account and session rows to serialize with policy changes and resets.

Unlocking restores saved choices. An explicit administrator reset clears the lock, account preference and all device preferences, retaining group membership. The database checks lock state when writing a user preference.

### Account directory

The Dashboard searches and sorts accounts on the server. A window count supplies the matching total before pagination. Only the requested page needs theme resolution. The template picker requests the complete account list when opened so selections can span pages and filters.

### Appearance templates

Migration 8 stores named, versioned theme changes. A template writes one account column once. The existing resolver applies device choices and locks without adding a new precedence level. The server checks the revision under a [shared row lock](https://www.postgresql.org/docs/18/explicit-locking.html#LOCKING-ROWS), locks up to 100 regular accounts in ascending ID order, then updates the selection and writes one audit record per target in a single transaction. History retains the template ID, revision and change even after deletion.

Copying a preference locks the source and recipients in the same order, verifies the source still has the reviewed value and updates only `preferred_theme`. A null preference preserves inheritance using each recipient’s group. Each audit entry identifies the source by ID. Both bulk operations use the same validation, write and audit transaction.

## Android transport

The connected Android device list uses the account’s own session endpoints. The server checks every device action. A stale selection reloads the device list and asks for a fresh review. The screen preserves the account theme, uses recycled rows and returns focus by session ID after actions. It keeps device details in memory.

Android sends an explicit JSON object for every API write except streamed playlist uploads. An object with no fields is serialized as `{}`. On Android 11, bodyless POST and DELETE requests acquired a form content type that Nuvora Server rejected with HTTP 415. This affected both starting a player and releasing its reservation.

The [hardware test](docs/platforms.md#android-tv-hardware-test) builds a separate application ID in a temporary directory. Only that copy includes the instrumentation and a [custom trust anchor](https://developer.android.com/privacy-and-security/security-config) scoped to the loopback address. The regular APK uses platform trust.

Connect accepts HTTP and HTTPS origins. Android warns before HTTP sign-in, pairing or provider setup. Compose publishes loopback and optionally a second address via NUVORA_HOST. It derives the HTTP origin for relay and artwork URLs from the host and port unless explicitly overridden. Dashboard writes and sync upgrades use the same origin check for localhost, 127.0.0.1 and the configured HTTP host. The Android API client disables redirects and sends session cookies only to application endpoints. HTTP relay and artwork grants must match the selected Connect origin. Server-managed direct HTTP playback uses an explicit response flag. Server provider requests allow HTTP on configured origins only. DNS and private destination checks apply to both protocols. Persist the origin and both cookies together using AES-GCM with an [Android Keystore](https://developer.android.com/privacy-and-security/keystore) key in private, backup-excluded storage. Keep passwords, pairing codes and provider URLs out of persisted UI state.

## Title details and restart

Migration 12 adds a nullable runtime for movies and episodes. M3U imports take whole seconds from positive `#EXTINF` values up to one year. Reimport refreshes the runtime independently of progress. Never infer completion from playlist duration.

Android compares the progress revision shown in title details with the one returned by the playback reservation. A mismatch releases the slot and requests a refresh. **Play from beginning** starts at zero locally. The first playing event submits zero using the reserved revision. A failed prepare preserves the resume point, and concurrent writes remain subject to the server revision check.

## Live playback and connection limits

Server migration 27 and Android SQLite schema 16 store [provider capacity](docs/providers.md#provider-connections) per playlist entry. Under the account lock, the server checks both the account limit and the smallest declared limit among enabled copies of the requested stream and active reservations on the same origin. Each reservation records the capacity and a digest of account and origin so a refresh cannot erase a running stream's limit. Portal references use one shared slot per account.

When tuning a channel, resolve the visible channel’s enabled playlist handle. An encrypted Xtream link must match the exact generated origin, encoded account path and numeric channel ID. Cache the provider’s declared output formats by handle for 15 minutes or one minute on probe failure. Only store the chosen format name in device preferences scoped to the library account and media ID. Replacing the media source keeps the authorized player and its reservation. An alternative that fails, ends or stalls falls back once to the original address. Recording and catch-up use the original source.

M3U entries with explicit alternatives or a DASH hint are fingerprinted and sealed as a single descriptor. Alternative URLs must share the origin of the primary link to preserve provider capacity checks. Plain entries retain the original address encoding. The server exposes alternatives only in authorized playback responses. Android checks the origin again and uses the Media3 DASH module for MPD manifests. The HLS window adjustment applies only to HLS.

Direct live HLS and DASH use Media3’s OkHttp data source with a separate client for all live buffer presets. Confine HTTP reads to the selected HTTP origin, disallow protocol changes on redirects and keep successful bodies streaming. On a non-success status, close the body and pass an empty body with the original status and headers to Media3. Reading a chunked error to EOF can block its retry policy indefinitely even while the playlist continues to advance. Addon, cloud and media server transports keep their own origin and authorization rules.

For direct live HLS channels in the main player and Multiview, a Media3 timeline wrapper adjusts the default start before the first segment loads. Automatic targets 20 seconds of playable reserve and Steady targets 30. Both limit the added delay to preserve the oldest third of a rolling window and align with an available segment. A longer existing reserve stays intact. The wrapper shifts the target live offset by the same amount so playback speed correction respects the reserve. It never seeks during playback. Quick start, explicit start offsets, low-latency parts, replay and fixed media retain their starting points. On live channels Automatic keeps the normal Media3 startup threshold and asks for five seconds of buffered video after a stall. Media3 caps that threshold at half the target live offset when known.

Android owns at most two live players. The second requires a separate authorization and shares the first player's lifetime. For a common origin both entries must explicitly allow two connections. Cancellation after a grant releases it before another start. Each engine retries transient failures within its own reservation. Only the primary can switch to a saved backup. The model releases the pair and rechecks the backup ID against the selected playlist and group before starting it. Explicit backup filters stay on the device alongside the channel mapping. Earlier mappings and choices made without changing filters use the active guide. Only a successful switch moves the guide to the backup selection. A backup cannot trigger another switch.

The same player and reservation survive [picture-in-picture](https://developer.android.com/develop/ui/views/picture-in-picture) on supported touch devices. [Android TV](https://developer.android.com/training/tv/get-started/multitasking) excludes entertainment playback from system PiP. An explicit background listening request starts a [media playback foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types#media). While stopped, the activity detaches the view, disables video and text, and keeps checking authorization. System controls can end the session. No stream URL or account data goes into the notification.

## Episode selection and completion

Server migration 26 and Android SQLite schema 15 store indexed episode coordinates per playlist membership. An origin and series identifier determine the series key. The server also includes the owner in the digest. SQLite packs the bounded coordinates into `season * 100000 + episode`. Each start reads at most one neighboring record in each direction across enabled memberships. Ties use media ID, quick imports and playlist ID. A separate episode start request checks the selected title, source and, during a switch, adjacency under the account lock or SQLite transaction. Starting a neighbor uses its latest progress. The previous reservation is released first.

Completion and position change atomically under one media revision. SQLite stores completed IDs separately from the existing visit order. The server uses a boolean on the shared media row. Marking watched or unwatched clears the resume point. The first successful playback after a restart or rewatch clears the old state. A [Media3 end event](https://developer.android.com/media/media3/exoplayer/listening-to-player-events) following actual playback records completion even before the first timed checkpoint.

Android keeps the countdown in the current player's window, with a monotonic deadline and the device's accessibility timeout. Dismissal, replay and activity pause cancel it. A stopped activity returns to browsing after completion. Chapter skips use the same timeline as chapter navigation and recheck the active range and seek command on selection. A bounded [TheIntroDB lookup](docs/providers.md#playback-markers) supplements explicit chapters. Final credits or the last 5% of the video, capped at two minutes for an episode and five minutes for a movie, allow completion after playback advances. Play next can appear early. Only actual playback end starts the countdown.

## Standalone Android library

Choose the local source explicitly on the welcome screen. The shared library interface exposes browsing, theme, import and playback. Only Connect handles server sessions, devices and player reservations. Picker results belong to the originating source. Exiting resets navigation and closes SQLite after queued IO. No account data is copied between modes.

The local UTF-8 parser reads 64 KiB chunks, limits lines to 16 KiB and rejects HLS manifests. It skips links outside HTTP and HTTPS, embedded user info and malformed records. Imports commit batches of 250 entries in app-private SQLite. Cancellation retains committed batches. Reimport matches a SHA-256 fingerprint of the ASCII playback URL. AES-GCM binds each encrypted URL to its fingerprint. A dedicated Keystore key wraps the database's random media key.

FTS4 indexes titles and groups. Results use 50-item pages and Home rows hold ten titles each. A monotonically increasing viewing order records the latest successful start of each title, including live channels. Movies and episodes also save versioned resume points. Clearing history resets both values and invalidates outstanding progress revisions. Direct links remain transient.

## Playlist membership

Server migration 13 separates per-playlist metadata from a member's canonical stream URL, favorite and progress. Quick imports append in batches to **Imported files**. Named uploads stage encrypted media addresses in unlogged tables. A second request consumes a short-lived, owner-scoped token. It serializes on the account row, checks import permission and revision, and replaces membership in one transaction. Expired staging data is pruned on the next upload. A temporary ID table bounds reconciliation to changed memberships. Enabled quick imports supply display metadata first, then the oldest enabled membership. Stored library statistics include disabled entries.

Android SQLite schema 2 upgrades existing titles in place. Quick imports retain committed batches. Named imports and replacements use a single outer transaction with bounded inner batches. A failed parse or cancelled read rolls the transaction back. The parser skips unsupported records in an otherwise valid document. A successful replacement treats the accepted URLs as the complete membership. Removing the last membership deletes the media row and its search index entry. Playback and browsing check visibility.

Playlist and XMLTV schedules persist last success separately from last attempt and next due time. Foreground checks use the current library and share the background worker’s per-plan exclusion and revision checks. Android fetches remote documents directly with redirects disabled. The connected adapter streams the response into a private server upload, then publishes it after EOF. Android stores refresh links under a dedicated Keystore key, separate from media and account keys. Updating contents rotates the handle. Rename and visibility changes keep it. File refresh uses a new document selection.

### Offline feed refresh

Android schema 20 stores one SHA-256 fingerprint, prefix hash, import mode and result counts per playlist and feed type. The input is the normalized M3U for provider catalogs or the original document for files and XMLTV. Check the revision under the write lock and publish the fingerprint in the same transaction as the rows. A complete match keeps the data and still advances the revision and rotates a playlist handle. Automatic playlist refresh still rejects previously skipped records. Replacing membership, adding quick imports or saving manual guide settings invalidates guide matching. Cached episode expansion leaves the parent catalog unchanged.

A different first 64 KiB goes directly to the parser. For a matching prefix on larger inputs, Android can replay a non-seekable download from an unlinked private file in authenticated, encrypted 64 KiB blocks. The key exists only for this comparison. With less than 1 GiB available, large inputs use normal streaming import. A failed comparison or replay rolls back the transaction.

Bind playlist metadata once per 250-row batch and populate the related tables with SQL. XMLTV stages at most 1,000 listings per block, remembers only existing row IDs across blocks and caches 4,096 timestamp conversions per parser. Duplicate listings keep the first accepted entry. Changed text or artwork replaces the row. Remove absent old listings after parsing and populate full-text search from the new ID range. The write transaction restores insert triggers even after cancellation or failure.

## Playlist display order

Server migration 17 and standalone SQLite schema 6 add a nullable positive `display_position`. Unranked rows sort first by descending ID. This retains the previous order on upgrade and puts new imports above the saved order. Ranked rows sort by position with descending ID as a tie breaker. Deleting a playlist can leave gaps until the next save.

Android keeps the original list and a draft in its activity model. On Save it submits both ordered ID sequences, including disabled playlists and the quick import group. Under the account row lock or SQLite write transaction, the adapter verifies that the current order still matches the reviewed list before assigning positions. Reordering reads playlist IDs without scanning media. It leaves revisions, handles, visibility, metadata precedence and quick import behavior unchanged. Concurrent content refreshes can therefore succeed independently.

## Android scheduled imports

A single persisted, network-constrained JobScheduler job checks for due sources hourly. Private device preferences hold independent playlist and guide intervals, next attempts and results, scoped by library and playlist. The guide URL uses authenticated encryption with the playlist key, bound to the library, playlist ID and unmatched-ID setting. Only the device fetches provider links. Job parameters and screen state omit URLs.

The worker uses a separate SQLite helper with write-ahead logging for standalone reads. In connected mode the activity and worker share a session client so token rotation remains serialized. Each update checks membership, import permission, playlist handle, visibility and revision before contacting the provider. Existing server publication checks still apply. The worker checks cancellation while reading and before publication. A completed publication cannot be undone by cancelling the job.

Playlist and guide commits are independent. The worker rejects partially parsed M3U content before publication and carries a successful handle and revision change into the next guide check. Local renames, visibility changes, manual refreshes and guide corrections advance the known revision. An unexpected revision or handle stops the old schedule. Transient network failures retry on a subsequent hourly check. Invalid data waits for the configured interval.

## Catalog lookups and publication · schemas 52–56

The server advertises catalog version 4 independently of Connect protocol 4. Authenticated picker requests use [indexed identities](docs/api.md#video-versions) on usable playlist memberships and series. An ID takes precedence over a normalized title with its release year. Android still verifies the exact episode, ambiguous names and personal corrections. A corrected media ID must pass the same profile, visibility and playlist checks as any candidate. The match index stores only the derived key. It leaves ordering and authorization to the small set of matching memberships. Only identical reads in flight for the same profile share a result. Playback authorization runs separately.

The interactive path caps pool acquisition at two seconds and statements at three seconds or a shorter existing database setting. Abandoning an active transaction closes its connection. An uncached show has a 35-second overall server budget. It waits for the provider outside PostgreSQL, then stages, publishes and reconciles only the affected media in one transaction. The episode path never prunes a playlist. Full replacements and imports use their own time budgets.

Fresh quick imports and new managed playlists with unique, connection-scoped identities supply the canonical title and category. They reuse the library text and live channel indexes. Personal named playlists, older managed memberships and restored rows retain independent text. The playlist flag selects the search branch and the membership flag controls index membership. New rows and episode expansions inherit the playlist flag. A merge resets both for affected managed playlists. When a quick playlist becomes a named one, the same transaction moves its memberships into the independent indexes. Playlist search limits each branch after visibility and cursor filters and merges the results in display order. Global library search passes the cursor and optional media kind through a lateral page so a rare term can use the text index even when most titles share a word. Quick imports refresh media and membership estimates. Named publications and restores also refresh statistics on independent playlist text and shows. The scoped library text query disables JIT and parallel scans only within its own transaction. Short pages avoid repeated compilation and worker startup. Imports and global library queries retain the database defaults.

Statement-level transition tables keep membership and library counts transactionally consistent through edits, deletions, cascades and restores. Plain guide totals use these counts. With `guideCountsVersion` 1, Android loads exact counts separately after the guide becomes visible. The counts query verifies the first visible channel and its position in the same database snapshot. Detached grids cancel their reads. Concurrent counts share an in-flight query only for identical profile, filters, anchor and position. Results expire as soon as the query completes. Programme search checks corrected time windows with conservative bounds for each playlist, then falls back to the complete indexed search when a window cannot fill a page. Existing sync reads protect the session and grant and use the sync state lock. Backup exports read one repeatable snapshot. Both can run alongside a catalog publication.

PostgreSQL upgrades apply the first 51 scripts shared with the embedded transfer source, then build the catalog indexes and totals. The [offline rollback](docs/rust-migration.md#rollout-and-rollback) removes these derived objects before restarting a schema 51 binary.

## Managed library imports

Schema 54 separates the provider data revision from the revision that protects configuration edits. A change to the endpoint, credentials, mode, LAN access or selected content invalidates comparison state. Renames, schedules and profile additions leave existing profiles eligible for comparison. Check the current grant and edit revision again inside each publication. A managed M3U can use a strong, encrypted ETag when all assigned catalogs agree. Never send a validator on a redirect.

A bounded parser sends up to 512 normalized entries at a time to an encrypted snapshot. Hash the metadata once, derive each owner's identity hash separately and store a four-byte frame number beside each scratch digest pair. One complete snapshot serves all assigned profiles. Only changed frames need replay. Each profile publishes independently. Interleaved non-Xtream providers use one comparison section across all content kinds. A legacy feed containing show placeholders uses whole-feed comparison. Treat malformed pages and failed reads as errors before publication.

The bulk writer queues outside the pool and profile lock. Direct imports of unique entries alternate encoding and typed SQL in batches of 1,000. The writer yields between batches and slows when picker requests wait for a database connection. Quick imports keep their 250-entry commits. A named upload stays staged until the owner presents its single-use token. Byte-identical replacements with the same parser options can consume the upload without rebuilding memberships. Appending invalidates the digest. A staged publication seeks to the next occupied sequence and bounds the range before sorting up to 4,096 entries.

### Shared video storage

Schema 56 makes [shared catalogs](docs/catalog-performance.md#automatic-library-upgrades) automatic. An installation records the assigned connection inventory once per server version. The scheduler runs conversions in the background, including connections without timers. A durable per-library job coordinates manual requests and retries. Preparation saves identity hashes in revision-checked batches before the publication transaction. On restart the single server resumes unfinished jobs. Personal M3U conversion uses local data only. The storage boundary is a managed connection. No credentials or catalogs are shared between connections merely because they use the same endpoint. Each profile retains its playlist, grant, group choices, numeric media ids, playback leases, favorites and progress.

The parser produces one authenticated encrypted snapshot and a comparison manifest per connection. New compact manifest entries store a 32-byte identity and 16 bytes of metadata fingerprint, with a full SHA-256 checksum per bucket. Strong Xtream validators require an active account and matching categories and output formats. An encrypted validator stores ordered raw block hashes and membership hashes. A small metadata edit with stable membership updates the corresponding comparison buckets. Structural changes with omitted blocks trigger a complete validation pass. An invalid response aborts before publication. An undated show loses its expanded episodes at refresh and revalidates on open. Repeated video identities use one playable slot plus alternate category records. Cross-section duplicates, repeated show references and highly concentrated keys use the original staging rules.

Video ids are stable slots translated through per-playlist runs of sequence values. Concurrent sequence allocations can split a run. Small generations use a common partition. For at least 100,000 received rows, the writer uses binary COPY into an unpublished table, builds matching indexes, analyzes the table and attaches the partition. A transaction checks assignment and playlist revisions, publishes counters, memberships and any changed live lineup together, then switches the generation. Small changes update keys in the existing generation. Unreferenced generations are reclaimed in bounded groups with a short lock timeout.

Catalog reads check the profile assignment and group selection. A first interaction materializes a physical media row and membership for the same id. The overlay is excluded from the unmaterialized results and from duplicate counts. Live channels and expanded Xtream episodes remain physical. Backups stream the logical rows through the existing archive allowlists. Offline rollback reconstructs the profile-specific fingerprints with the installation key and refuses to drop assigned storage. Named M3U uploads use expiring encrypted frames, compare before staging and preserve independent titles when a personal address belongs to multiple playlists. Managed guide publication hashes the validated programmes and stable artwork keys, then skips staging if both the guide and the lineup are unchanged. Manual guide edits invalidate that comparison.

## Managed Xtream checks

Nuvora Server checks `player_api.php` with the same account validation used for catalog refresh. Validate the authentication flag, account status and expiry before requesting any catalog. Category and title arrays are decoded incrementally with backpressure from the existing staged importer. A streamed title section allows one million entries and 1 GiB. The category limit stays at 500,000 entries and 512 MiB. Each JSON row is limited to 4 MiB. A truncated array fails before publication. For bulk playlist replacements, update planner statistics on playlist items, lineup and group order within the transaction before applying group visibility. Legacy checks read up to 512 bytes of the decoded playlist prefix if the account API is unavailable. An explicit login refusal stops the check. Only predefined error descriptions and HTTP status codes may appear in Dashboard results and saved refresh errors.

For an Xtream refresh, hash the ordered live and radio, movie and series responses separately, including the provider data revision. Compare each profile with its last successful publication. Spool encrypted frames of about 512 KiB and fixed-width digest pairs to automatically removed files in the server home. A new playlist with unique stream and show identities can publish typed batches directly from the validated snapshot. Duplicates use the ordinary staged precedence rules.

Schema 53 partitions the owner-scoped identities into 4,096 buckets per section. Each bucket records the ordered fingerprints and normalized row hashes. Compare changed buckets by identity while preserving the order of duplicate entries. Apply changes to the affected memberships, group order, activity, guide assignments and counts in the same transaction as the manifest. Rebuild a section on high churn, missing comparison data or excessive concentration of duplicate entries. A changed provider data revision requires a full comparison baseline. Portable backups omit these derived tables. A merged library invalidates the affected playlists.

Recheck the grant, playlist, revision and prior digest under the publication lock before reusing data. The interleaved legacy M3U fallback uses a whole-feed digest. A completely empty catalog fails before publication.

Expanded episodes survive a series refresh only when a positive provider modification time, the show identity and metadata and the provider data revision still match. Without a reliable modification time an expansion records the playlist and show reference in the same transaction. The next successful refresh expires those cached episodes even if every section digest is unchanged. A changed show is expanded again on demand. Stable artwork digests prevent randomized encryption from forcing a rewrite.

## Xtream Codes on Android

The adapter uses the [Xtream-compatible player endpoints](https://xtreamcode.codes/guides/xtream-api-endpoints/) at the supplied HTTP or HTTPS origin. It checks account status and expiration before browsing or refreshing. Android reads provider JSON incrementally, keeps up to 50 choices per page and sorts season numbers numerically. Paging reads the provider response again. No full catalog is cached. The season reader checks cancellation and record shape for each episode. It skips fields outside the selected season and stores only nonempty season numbers during browsing.

For named imports, SQLite looks up the media ID by URL fingerprint and writes each playlist’s own metadata directly. SQLite and PostgreSQL apply the winning source’s metadata only when it or visibility changes. Quick imports still publish one batch at a time. When a named upload affects at least 5,000 media IDs, Nuvora Server refreshes PostgreSQL planner statistics before the next search. Android allows 120 seconds for the final authenticated playlist publication response. Provider reads and ordinary API calls retain their 12-second read timeout. Android closes a chunked upload normally only after a successful copy. A cancelled copy disconnects without sending the final chunk. The server discards interrupted stages and checks the connection after ingest. An upload token alone never publishes content.

One live or movie category or series season becomes a named playlist. The adapter validates identifiers and extensions and streams generated M3U entries directly into the local transaction or connected upload. It ignores alternate hosts and direct links from the response. The first media route identifies the content type even when credentials contain words like `series`. Live entries use the EPG channel ID when available. The encrypted refresh record includes the account and selection, with a separate authenticated prefix for Xtream data.

## Xtream radio

Opening Radio scans the live stream response incrementally on the import worker. Android keeps up to 10,000 distinct station category IDs for paging during that provider connection. It skips unrelated fields and checks cancellation per record. Selection and manual refresh read the chosen category, check the station flags again and pass only matching entries to the existing playlist transaction. A full live category import keeps both types. The encrypted selection stores the catalog kind.

SQLite and Nuvora Server derive `radioOnly` from playlist memberships so guide actions follow replacements and mixed lists. No migration is required. The station player uses Media3 audio focus, disables video selection and shares the normal reservation lifecycle. A station has no TV controls, channel visit or resume checkpoint.

## Xtream catch-up

SQLite schema 14 and server migration 25 store archive retention and the provider time zone on each playlist item. The grid receives only the day count alongside the listing. Android checks the corrected start and stop against the clock. Opening replay rechecks active filters and resolves the preferred enabled source, current XMLTV assignment and exact broadcast again. A missing or expired programme returns to the guide.

Connected replay uses a distinct endpoint so an older server cannot mistake a replay request for a live start. The same account lock, device validation and playback limits apply. Replay reservations omit the live media reference. Android builds the [timeshift address](docs/providers.md#xtream-catch-up) in memory, enables ordinary playback controls and retains position only for that player. Reopening a released reservation repeats validation. Replay writes neither a channel visit nor a movie checkpoint.

## Stalker / MAG live channels

Dashboard connections store a separate operator-approved server registration. Refresh indexes the connection UUID and channel ID as a portal reference, preserving order and identity across refreshes. The server reserves a single slot across assigned profiles before resolving the selected channel outside the database transaction. It rechecks the registration and available channels, exchanges only a current channel command and issues a Full proxy relay after checking the reservation again. Resolution failure releases the slot. The portal session is scoped to the operation. Only the login endpoint receives the cookie and bearer.

For device imports, Android uses the shared catalog and playlist screens with a separate [portal adapter](docs/providers.md#stalker--mag-live-tv). A new category import generates a random scope. The scope and numeric channel ID form a stable reference, encrypted in the existing address column. Refresh preserves the scope and rotates the content handle. A separate upload route limits these references to the portal flow. The portal adapter uses the existing playlist and media tables.

Playback uses the normal visibility and reservation checks. Android verifies the playlist handle and reference against its encrypted registration, then obtains a fresh provider link. The server never contacts the device-imported portal. Channel commands come only from the registered endpoint during playback. The connected client renews the reservation before opening the resolved link so that a remote stop during lookup takes effect. Missing registrations and resolution failures release the reservation. Local playback uses the same resolver without a server session.

## XMLTV schedules

Managed XMLTV imports accept the same inert `tv SYSTEM "xmltv.dtd"` declaration as Android. No DTD is fetched and internal subsets remain disabled. Guide publication is independent of playlist publication. On guide failure, keep the catalog completion timestamp and retry only due work.

Android streams UTF-8 [XMLTV programme data](https://raw.githubusercontent.com/XMLTV/xmltv/master/xmltv.dtd) through a pull parser. It detects gzip by signature, bounds decompressed input at 512 MiB and disables DTD processing. The reader accepts full dates with hours and minutes, optional seconds, and a numeric offset or UTC. Omitted offsets mean UTC. This implementation requires explicit start and stop times and a title. It uses the first nonempty title and description. Programmes are stored as half-open intervals in Unix seconds.

Discovered feeds are queued in encrypted refresh storage before downloading. The first request runs off the foreground import path. SQLite uses an independent helper and a nonexclusive write transaction. Automatic XMLTV parsing skips individual incomplete programmes while preserving structural validation and rejecting empty or wholly unmatched replacements. Offline automatic matching uses exact IDs, then bounded case and display-name aliases for up to 100,000 live rows. Manually supplied guides keep strict parsing.

SQLite schema 3 replaces a playlist’s listings in one transaction. Server migration 14 stages normalized rows in batches of 500, requires a final record count and checks permission and playlist revision again before publishing. Failed uploads discard staging rows. The next upload prunes abandoned rows after 30 minutes. Programme titles and descriptions are stored in plain text. No media address or guide link is needed for schedule lookup.

The lookup key is playlist, effective XMLTV ID and start time. A manual assignment takes precedence over the live provider ID. A playlist refresh keeps listings for matching IDs. Deleting a playlist removes its guide. For duplicate streams the full library follows playlist metadata precedence. Each library page retrieves the current and next listings. Android updates visible rows at programme boundaries.

The Android guide reads 12 live channels and a three-hour interval from SQLite or the authenticated server. Both use channel position cursors and the indexed playlist, channel and programme start key. Since imports reject durations over seven days, the query can bound the lookback while including programmes already in progress. A channel returns at most 48 listings per window. The server batches schedule reads across the page.

A native canvas draws visible rows and time intervals below a fixed ruler and beside a fixed channel column. The model retains the selected media ID, instant, viewport and page cursors during playback. Page changes keep the current grid visible until the next read completes. The day picker uses local calendar dates across daylight saving changes. Guide playback uses the normal live stream and its existing device and session checks.

While the activity is started, Android checks the visible guide window every ten seconds. This reads published data only. It never schedules a provider download. The model snapshots the position before reading off the main thread. A change of source, screen, foreground action or selection invalidates the response. Touch gestures, dialogs and toolbar navigation defer updates. Unchanged rows, cursors and thumbnail pixels leave the grid in place.

If the channel moved outside its page, one anchored read looks for the same media ID under the original filters. A missing selection triggers a notice. An empty last page falls back to the preceding window. Starting playback from details checks the exact channel in that scope before requesting a slot. Temporary read failures keep the last page until retry. Session expiry follows the existing sign-out path.

## Programme artwork

The XMLTV parser passes the programme icon URL separately from the display model. SQLite schema 13 stores encrypted links in a sparse table keyed by playlist, channel and original start. A delete trigger removes them with the listing. Server migration 24 adds encrypted fields to staging and published programmes. Both libraries bind ciphertext to the source and listing. The same import transaction publishes text and artwork.

Guide reads include only an availability flag. Opening details resolves a single link by visible channel and adjusted start, using the guide’s source priority and manual mapping. Android checks the title and end time before requesting the image through its separate provider connection. Only the device contacts the image host. A two-worker limit, timeouts, a 2 MiB cap and sampled decoding to at most 768 pixels per side bound image work. Detaching the view cancels delivery and clears its bitmap.

## Channel guide corrections

SQLite schema 5 and server migration 16 store the manual ID and signed offset by playlist and media ID. Replacing a playlist rebuilds memberships, then prunes corrections for removed or non-live streams. A stable stream URL or portal reference preserves its settings. Disabling a playlist hides its guide without losing settings. Edits advance the playlist revision and require import permission in connected mode.

Normal XMLTV imports retain provider matches and explicitly assigned IDs. An optional full import keeps unmatched IDs for manual selection, even if none match. It has the same validation, size and transaction limits. The editor lists distinct IDs in pages of 50. It also accepts an ID before its first import.

Offsets apply at read time. Current, next and grid lookups subtract the offset from query bounds so the stored start index stays usable. Displayed times and search results add the offset to both endpoints. Search ordering and pagination use the adjusted start.

## Android programme reminders

Private preferences hold up to 100 reminders per installation. Each stores a random ID, a standalone or hashed server and account scope, optional playlist ID, channel ID and name, programme title, adjusted timestamps and delivery state. Sign-out and session expiry clear connected entries. No credentials, source addresses or descriptions are required.

One inexact wakeup targets the earliest alert or expiry. Boot and app replacement rearm the queue. While visible, the app checks for due reminders every ten seconds. An alert carries an opaque ID and displays the saved time. The receiver makes no account requests. Opening a reminder checks membership and reads a fresh guide window on the existing library connection. A changed channel, title or time invalidates the reminder. The guide never starts playback from a notification.

## Channel logos

Nuvora Server migration 22 and SQLite schema 11 retain encrypted HTTPS artwork links on playlist items. The editor follows the same source precedence as guide listings. Explicit preview keeps imports and guide browsing independent of external hosts. Android opens a [selected document](https://developer.android.com/training/data-storage/shared/documents-files) or uses the standalone provider transport. It [checks image bounds and samples before decoding](https://developer.android.com/topic/performance/graphics/load-bitmap) on a worker thread. Fitting the image into a transparent 96 × 64 canvas preserves its proportions.

Each media ID has a separate logo revision. The account lock or SQLite write transaction checks visibility, live membership, version and the 1,024-image limit. Reset keeps the revision and clears the pixels. Removing the last playlist membership deletes the row. The original image file and custom URL never enter the database.

SQLite stores 24 KiB of ARGB pixels per thumbnail. Connected mode uses fixed-length Base64 to avoid parsing arbitrary image formats on the server. Guide, Library and Home return revisions alongside live rows. Android requests missing thumbnails in batches of at most 50 and caches 64 bitmaps per Connect instance, keyed by ID and revision. A stale batch cannot replace a different revision. Browsing can continue without artwork when an image request fails.

## Live channel switching

Android resolves channel keys and player buttons through the existing filtered guide endpoint or SQLite query. The player keeps at most two successfully started media IDs in memory. It checks the first row of each anchored read before tuning. A missing or hidden anchor leaves playback alone. A backward step can require a second page, filtered by position because a short preceding page can overlap the anchor.

A 170 ms delay combines rapid directional presses into one lookup of up to 11 steps. The existing stream stays open during lookup. Once a target is selected, the serialized I/O queue releases the old reservation before requesting a fresh one. An opening mutex covers cancellation between acquiring a slot and delivering the result to Android. A failed start offers explicit recovery. Only Media3 playback advances Last and the return position in the guide.

## Recent live channels

The first Media3 playing callback queues a write before the next release. Server migration 23 associates a reservation with its media ID. The server checks its session, expiry and enabled live membership. Under the account lock it advances the indexed visit order once per reservation. A repeat report after a clear cannot recreate a visit. Android continues playing if history reporting is unavailable. It has no offline retry queue.

SQLite schema 12 seeds `live_history` from existing watched titles currently classified as live. The table shares the local viewing counter. Reading in visit order avoids sorting the catalog. Clearing live history also removes matching entries from mixed History, preserving later non-live plays of a shared URL. Clearing all local history resets both lists.

Both stores keep one visit per media ID. Browsing reapplies current visibility, category, label, logo and schedule rules. Home takes ten visible rows. Library pages use an exclusive descending visit cursor. Removing the last source deletes its history.

## Numeric channel selection

The Android live player accepts remote digits and a docked keypad. It keeps entry local until confirmation, cancels pending lookups on edit or close and discards results from a previous player. Confirming the current station closes the keypad without restarting Media3. A different match uses the same slot handoff and playback history as channel up and down.

SQLite uses the unique `channel_labels.label_number` index and Nuvora Server uses the account’s unique `media.channel_number` assignment. Both lookups apply the guide’s live visibility, playlist, group and Favorites filters before returning a station. A dedicated server route prevents older servers from interpreting an unknown filter as an unfiltered guide request. Only the existing channel assignment persists.

## Live channel information

The Info overlay sits above the existing Media3 view. It owns a cancellable read tied to the playing screen. Dismissing it restores the prior focus and stops updates. Its progress bar uses wall time and never saves playback progress or reports a new visit.

Both Android modes resolve exactly one media ID using the live guide’s playlist, group, Favorites and visibility filters. SQLite queries by primary key. Nuvora Server reuses the filtered library and current and next schedule queries. On older servers Android falls back to the anchored guide and rejects a different first ID. A missing channel or failed read offers a retry. A visible channel with no current programme can still show a future listing.

Progress updates locally each second. A new read runs when the current programme ends, the next starts or a minute elapses, whichever comes first. The overlay is transient and requires no schema migration.

## Android mini guide

The mini guide shares the live player’s filter scope and ordered cursors. The first page starts at the playing media ID. Android requests up to 12 channels at the current instant, independently of the full guide’s browsing time. SQLite and the server reuse their current and next programme queries, including manual assignments and offsets.

The panel resizes the existing Media3 view. Its coroutine refreshes listings at programme boundaries or after a minute, updates rows by ID to preserve focus and stops when the panel closes. Browsing leaves the stream and reservation intact. Selecting a different channel rechecks its ID against the filtered guide before using the normal playback handoff. Closing the panel cancels pending selection. The panel and its cursor are temporary.

## Live channel order

Server migration 21 and Android SQLite schema 10 index `coalesce(channel_position,id)`. Existing libraries keep ascending media ID order and new streams append. Each account or standalone library has one order across playlists. Only the ordered guide and live library use these positions. Programme search, reminders and playback retain stable media IDs.

Android submits the two IDs and positions it reviewed. Under an account lock or SQLite write transaction, both channels must still be visible, live and at those positions in the requested scope. The source takes the target position and each intervening row shifts one slot toward the vacated position. This includes hidden, disabled and non-live rows so their positions remain distinct across visibility and source changes. Gaps after deletion are valid. Write cost grows with the distance moved.

The guide pages by position in either direction. Search jumps, reminders and focus restoration resolve a media ID to its current position before reading the page. Older guide clients omit `ordered=true` and retain ID order.

## Hidden live channels and provider groups

Server migration 20 and Android SQLite schema 9 store one row per hidden stream or provider category. A media ID means an individual channel. Its saved name records the label shown when it was hidden, even if a refresh changes the provider title. A null media ID denotes an exact category name, including the empty string. Individual entries disappear on final media deletion. Group entries survive temporary or permanent gaps in the catalog.

The account lock or SQLite write transaction protects live source validation and category comparison against playlist changes. Unique indexes reject duplicate entries. Restore deletes the reviewed ID only. New entries receive fresh IDs, so a stale restore cannot undo a later hide. The review list pages by descending ID.

Browsing queries apply both exclusions before ordering, cursor checks and limits. They use the displayed source’s category and kind. This keeps movies visible even if a second playlist treats the same URL as a hidden live stream. The source availability flag, playback checks and reminder queue remain independent of display preferences.

## Personal channel names and numbers

A label belongs to a media ID within one library. Server migration 19 adds three fields on media. SQLite schema 8 stores an optional row keyed by media ID and removes it on final deletion. Provider titles remain in media and playlist items. Only live projections apply the personal name and number, including when a shared URL is a movie in another source. The channel number is unique within an account or standalone library. Channel numbers do not affect manual order. Programme search breaks ties by media ID.

The label revision starts at zero and advances even on reset. It is independent of playlist, guide and playback revisions. An account lock or SQLite transaction serializes edits with refreshes. Both stores check that the reviewed source is still available. SQLite updates its existing FTS4 index on save and on provider title, kind or category changes. PostgreSQL retains the provider text index and adds a partial index for customized channels. Reminders match the stable media ID and programme details. Previously scheduled alerts keep the station name captured at scheduling time.

## Personal channel groups

Server migration 18 and Android SQLite schema 7 store groups separately from provider categories and appearance settings. A group belongs to one account or the standalone library. Membership references the shared media ID. Rebuilding playlist items preserves those links. Final deletion of a media row or group cascades through PostgreSQL foreign keys or SQLite triggers. SQLite records the last issued media ID once per import batch in the same transaction, so an open editor cannot target a recycled ID after a refresh.

Writes run under the account lock or SQLite write transaction. Membership changes and renames advance the group revision. A stale write reloads the list for review. Users can organize their own live channels without import permission. Adding a channel requires an enabled live source. Both stores apply indexed membership filters before paging the grid or searching programmes. The Android picker keeps personal IDs distinct from provider labels, including blank labels.

## Guide search and channel groups

SQLite schema 4 indexes existing programme titles with FTS4 and maintains the index with insert and delete triggers in the guide transaction. Server migration 15 adds a GIN index on titles and both stores index channel groups. Search treats input as word prefixes, combines them with AND and binds the resulting query as data. PostgreSQL uses the simple text search configuration and SQLite uses unicode61. Punctuation, accents and word boundaries can differ between these tokenizers.

Both stores resolve the same enabled source used by the grid before returning a hit. They order matches by start time and media ID, including ties across channels. The group picker uses the exact category string as its cursor. Each page holds up to 50 results. Android opens a hit by seeking directly to its media ID and programme start, then checks the refreshed grid for changes. A bounded reverse query supplies the preceding grid cursor even when the viewer skipped earlier pages.

## Android recording and timeshift

After server migration 42, capture checks active live membership, profile access and capacity. Indexed recordings use the media reservation route. Direct jobs store a connection ID, revision and an opaque channel fingerprint. They reopen the profile's local catalog and verify the binding before reserving Direct playback. Direct playback of a saved file uses that same reservation. Offline playback and recording share an in-process count by origin. Old SQLite flags and backup grants are ignored.

The Android reader inspects the media response for raw MPEG-TS, clear HLS or single-period DASH. It segments continuous transport packets using programme time and writes complete HLS or DASH fragments without transcoding. Media3 resolves adaptive manifest indexes. Same-origin validation applies before each referenced download. The recorder generates local HLS playlists for the selected video and supported alternate tracks under a common storage limit. Provider addresses stay out of filenames, manifests and schedules. Timeshift replaces direct playback with a local [Media3 HLS](https://developer.android.com/media/media3/exoplayer/hls) source under one capture reservation. It retains the reservation through pause, rotates segments by byte and count limits and atomically replaces the local index. A new play starts a fresh window.

One recording job can run at a time. Private preferences store the media ID, title, half-open wall-clock interval, optional playlist and original programme time, status and byte count. The library scope includes the connected server and profile. A lock serializes changes across the activity and job service. The [persisted Android job](https://developer.android.com/reference/android/app/job/JobInfo.Builder#setPersisted(boolean)) contains only the generated job ID and timing constraints. Reopening checks for missing jobs. A process interrupted during capture can recover complete segments as a partial recording.

The worker checks the source, exact guide selection where applicable and current account before opening. It renews during reads and seals the local recording on stop. For a longer broadcast the worker hands off after six minutes, releasing the slot before the next job reauthorizes. Private journals record segment durations and next provider sequences per track. Sequence gaps interrupt segmented capture. Raw transport streams have no replayable segment index. A new raw connection inserts a discontinuity and may miss video during the handoff. Android scheduling, a short provider window or another player acquiring the slot can interrupt a handoff. No wakeup or completion time is guaranteed.

## Personal media servers on Android

Android connects directly to Jellyfin, Plex and Emby. A Keystore-backed registry binds encrypted accounts to the standalone library or the Nuvora origin, username and account ID. Provider access tokens authenticate all library, item and playback requests. A dedicated Media3 data source validates the scheme and authority on every read, including HLS children. It disables redirects. Provider credentials and progress never enter the Nuvora media table.

Long presses on direct provider titles keep the browser, profile and media ID together. The edition chooser reads the current video after an explicit request. Saving a personal title uses the same edition identifiers as library indexing. A managed service can contribute a public movie ID to saved lists but cannot become a personal connection. Title lookups stop on dismissal or view detachment. An Xtream show expands only by request and opens its original playlist.

A shared Kotlin adapter exposes libraries, pages, fresh item checks, playback resolution and session reports. Jellyfin and Emby use PlaybackInfo and positions in 100 ns ticks. Plex uses part keys or a universal transcoder decision followed by an HLS start, and reports milliseconds. A serialized worker keeps the last report and stop ahead of a subsequent read. The activity rechecks provider access every ten seconds while visible. Remote failures return to the server list or title page independently of Nuvora Connect authentication.

Connected playback reserves a slot through the same account lock and capacity checks as playlist playback. The client supplies only the canonical server origin. The reservation stores an account-specific origin digest and no media ID. Nuvora Server never makes a provider request. The existing Dashboard counts and stop controls use this reservation. When the player goes idle, the server parks its reservation until capacity is rechecked.

## Nuvora Addons

Android implements the [Stremio resource protocol](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md) directly. It shares the resource matching rules of the TypeScript offline inspector. Short names inherit manifest filters. A long declaration supplies its own types and optional prefixes. The catalog array can register a handler independently, as verified with the [official SDK](docs/platforms.md#android-addon-checks). Android never executes addon code.

The device stores an encrypted registry per standalone library or Connect server, username and account ID. The scope is authenticated with the ciphertext. Additions and configuration changes require review. Updating must retain the addon ID. The manager lists personal installations. Server assignments use the connection browser. A failed fetch leaves the other installations usable.

Android pages each catalog separately. Selecting a title sends its type and ID to compatible enabled metadata handlers. Selecting a video requests stream and subtitle resources independently. Four workers validate and parse bounded responses off the main thread. The browser combines successful results in priority order, retains the catalog preview and names failed sources. Resource results and subtitle bytes remain transient. Device resume points use a digest of the library, catalog origin, addon ID, type and video ID. Playlist history and media IDs remain separate.

For movie and episode playback, Android uses the publisher video ID when available. Up to four workers discover enabled subtitle resources and publish results independently, preserving the directory order in the menu. The player groups these with inline subtitles and supported Media3 text tracks by language. It waits for the track list before trying up to three matching files when a preferred full text track is missing. Manual selection cancels pending automatic work. An accepted file renders in a separate SubtitleView using the player clock and subtitle timing offset. The open title retains the file through reauthorization. Releasing the player cancels discovery and cue rendering.

Migration 37 removes addon host rules and their storage. Connected playback still validates HTTP or HTTPS origins and reserves capacity against the current session. Older clients receive an empty rule list from the read-only compatibility endpoint. Media3 uses the origin-bound data source even when an external subtitle is merged. An idle pause releases capacity while keeping the open player. Resume rechecks authorization. Managed addons use profile assignments, visibility and the selected connection route.

## Android debrid accounts

The Android adapter exposes account checks, directory pages and file resolution for four [provider APIs](docs/providers.md#android-debrid-services). API hosts are fixed in the client. The TV fixture replaces the endpoint supplier only in its temporary build. Account checks read the provider identity before saving a link and again before browsing or resolution. Real-Debrid uses device authorization and rotates its encrypted grant before access expiry. Other providers use the account holder’s own key. Account profiles use a service-scoped digest to recognize a renewed account and keep existing file positions. Startup rewrites older credentials without provider IDs or usernames. Unified database version 4 removes the identifying suffix from cached cloud labels.

Android binds the encrypted registry to the existing recording scope. A combined read uses at most three workers and keeps the configured order across successes and failures. Navigation retains bounded pages of file identifiers. The playback worker rechecks the chosen file and requests a fresh HTTPS URL. The player confines subsequent requests to that origin. The shared JSON reader rejects ambiguous keys and preserves integral identifiers.

Connected play uses the existing personal server reservation and the Dashboard’s account limit. Closing or reaching an idle pause frees capacity. Reopening resolves a fresh link before reserving again. Resume positions stay on the device, keyed by library, service, provider account and file identity. They use a separate preferences file from addon positions. No Nuvora playlist row, provider token or remote progress update is required.

## Android media folders

The folder browser uses one read-only directory and random-access interface for Android document trees, signed SMB and WebDAV. Android keeps folder metadata out of the playlist database. A separate SQLite helper indexes each source by the library scope, adapter, canonical address and username. The local scope and connected recording scopes remain distinct. A digest shared across scopes lets Android release a tree grant only after its last reference is removed.

A single IO worker performs each recursive scan in one SQLite transaction. Directory rows double as a work queue. A unique source and document ID or relative path prevents duplicate entries. A scan generates a fresh AES key for item names, sizes and paths. The Android Keystore key wraps it with the source record. A failed or cancelled walk rolls back the replacement. Browsing decrypts pages of 30 rows. Device positions use a separate hashed key including source, file identity and size so a temporary absence does not erase a checkpoint.

Media3 receives a synthetic URI and a progressive data source tied to the selected file. Seeks reopen at a byte offset. Android checks the persisted grant on device opens and during foreground session checks. Network reads authenticate directly with the file server. WebDAV uses the origin reservation. A separate folder reservation counts local, USB and SMB playback under the account lock without a provider key. The existing renewal, stop and release paths apply. No server schema or Dashboard change is required.

## Android unified library

The Android app and isolated TV test package compile the Kotlin matcher in `core/kotlin` and provider requests in `packages/metadata/kotlin`. Android owns transport, artwork sampling, the encrypted payloads in `unified.db` and presentation. A work key combines the media kind and match. A separate version key identifies the original source, owner, stable reference and kind. Manual corrections override inferred keys in a separate table. Replacing a source set leaves its corrections and original progress records intact.

Refresh replaces the playlist set, each scanned folder and each media server account in separate SQLite transactions on a worker. Cancellation or a transient error rolls back the current set. Explicit media access denial clears the denied set. Opening the library reconciles removed folder roots, accounts and addon installations. Cloud files and addon videos enter individually on request. The index pages 24 works or versions at a time. An indexed first-row check selects one representative per work.

Selection resolves the original item through its adapter again. The existing library or provider owns playback, progress, capacity and permission checks. The index stores neither playback grants nor resolved URLs. Metadata lookup runs independently on a selected work. The server exposes only the account’s playlist versions. Connected clients exchange portable matching corrections and non-secret provider descriptors through the account journal.

## Android discovery

Discover uses the same authorized versions and metadata cache as Unified library. Android upgrades `unified.db` to schema 2. The first open of each scope builds search and series indexes from its encrypted rows in a transaction. The original source tables and progress records are unchanged. Connected refresh includes the existing account-scoped series digest from the enabled playlist membership. No server migration or Dashboard grant is needed.

Nuvora Core separates show grouping from movie and episode matching. Shows have their own browsing keys, seasons add a number, and playable works retain the existing match keys. Search intersects per-library HMAC word indexes for versions and cached details. It groups filtered versions into works before paging. The client decrypts only page results. Refresh, manual edits and cache eviction update the indexes in the same transactions.

A watchlist and up to 50 named collections per scope retain encrypted title references after source removal. Only a fresh source check can start a player. Recommendations use the latest 50 saves. Android takes up to 60 eligible versions per distinct series or year and kind, plus matches among at most 100 cached records. Episodes of a saved show rank first, then matches on cached words, then same-year alternatives. Already saved works are excluded.

The browser keeps the query, page, focused control, touch scroll offset and chart results during the visit. Back reads current memberships and sources from SQLite. Chart navigation reuses its in-memory results. Local browsing never starts a metadata download. Only a user action can hand a trailer to Android.

## Android catalog and live TV

The public title catalog and private playback sources have separate lifetimes. Cinemeta supplies metadata for Home, Movies, Series and Search. Its parser and URL rules live in `packages/metadata/kotlin`. Android enforces managed provider policy, bounded downloads and explicit redirects. The device index caches encrypted responses by account and request digest. Schema 5 adds encrypted progress per catalog episode, separate from the single Home resume card per show. The playlist episode query uses the current member’s media position, completion flag and playlist duration. The player supplies the live fraction for the open episode. At the default memory budget, bounded caches keep up to 24 parsed pages, 32 detail records and 64 lightweight previews for 15 minutes. Each read checks the active provider policy and library scope. The cache excludes stream choices. It also tracks expanded Xtream shows by playlist handle and reference, independently of image eviction. Replacement rotates the handle.

Catalog Play and Resume use a single selection per request. Android snapshots effective profile settings and ranks fresh playable candidates separately from cached matches. Sync v5 stores the provider strategy, resolution target and ceiling, dynamic range, audio language, video codec, GB ceiling and wait. Device overrides stay outside the journal and sit below locks. Provider first compares provider priority before media preferences. Best match puts provider priority last. A bounded set of at most 12 authorized track lookups, three at a time, may fill missing fields. The default rules need no extra track calls. Unknown values fail explicit automatic limits. The ranker retains the best completed result and at most 12 provisional scores. A pending height check cannot pass a maximum resolution until the reply arrives. A correction can lower a score, and ties retain the original order. The manual list preserves the source order and available alternatives. A monotonic deadline defaults to three seconds from the action. Without any result, the request continues until a fresh result arrives or the existing checks end. The main thread commits one choice or hands control to the manual picker. Dismissal cancels lookup work, and changing the active Home invalidates a late start. Reopening sources uses the current profile and repeats authorization. Play next tries the same provider and release before offering the picker. Source tabs use origin type and addon identity. Android reserves each assigned addon’s place in the saved order and creates the tab after checking stream permissions, media type and video ID prefixes. Inline links can supply a tab without a separate stream handler. The reorder menu lists only visible tabs. Identical playback URLs from different addons keep separate choices. The selected addon media data source validates up to four HTTPS redirects and keeps approved delivery origins within that playback. Authenticated transports reject redirects. A catalog lookup reads saved matches and checks current sources concurrently. The older version endpoint can filter candidates by a title word or provider IDs. Catalog version 4 uses indexed lookups. One monotonic 45-second picker deadline includes setup, queues, lookups and probes. Dismissal, retry and timeout cancel picker connections independently of playback, sync and session rotation. The full index rebuild remains available through Settings. A matching version resolves through its original adapter with current permissions and stream limits. Linked cloud browsers inspect folders on demand and addons receive supported video IDs. Missing or partial results leave the title visible. Corrections and provider history stay with their original sources. Android library schema 21 and server migration 44 retain optional Xtream series IDs. Catalog checks follow playlist and addon order, then Dashboard order. The picker preserves the sequence returned within each source.

Unified schema 7 stores encrypted checkpoints per profile, work and playable ID, with aliases for playlist media IDs. The latest unfinished episode represents its series on Home. Marking a season updates its playable records in one transaction. Per-episode sync records take precedence over a stale series summary. The underlying playback adapter still checks its own progress revision and permissions.

For managed HTTPS addon links, the Android player uses a separate OkHttp transport per selection. It strips credentials, bounds redirects and checks DNS and connected addresses for additional delivery hosts. The first response can switch the player to HLS or DASH once. A manifest up to 1 MiB can be reused for this retry. Recognized IP refusals are excluded from stream selections. Authenticated media server playback continues to use its own transport.

Server migration 30 and Android standalone schema 18 separate stored membership from visible membership. A playlist has a four-bit import mask. Group identity uses the provider category ID when available and the group name otherwise. No selection rows for a content type means All. An empty-code marker records a custom selection even when no groups are checked. Active membership is recomputed transactionally. A duplicate URL stays available through another enabled group or playlist. The winning visible entry supplies the displayed group. Raw membership retains history and ownership until actual removal.

The Xtream adapter streams a whole subscription into a single publication. Shows are catalog records without playback URLs. Episode expansion uses revision-checked additive publication. Group edits preserve the handle. Portal playback still exchanges a fresh provider command on the importing device. Guide refresh and channel corrections continue to use playlist-scoped identities.

Server migration 31 and Android schema 19 retain group order independently of channel order. Guide group queries filter before paging. New standalone imports with unique addresses skip reconciliation. Additive episode publication limits reconciliation to the affected rows.

Regular live playback bypasses the Media3 seek controller. A timed overlay provides channel controls and current programme information. Time shift, replay and on-demand video retain their respective transport controls. Statistics resolve the active manifest before the container, then use track and segment hints. The codec and source dynamic range are separate readings. Android exposes [HDR10+ metadata](https://developer.android.com/reference/android/media/MediaFormat#KEY_HDR10_PLUS_INFO) on some output formats. For clear HEVC, inspect at most the first 8 KiB of each of the first three keyframes per format for prefix SEI, preserving buffer state and player stream identity. This can identify dynamic metadata even when the decoder only outputs the HDR10 base picture. Decoder and display capability lists never determine the source format.

## Goal 12 · Connected changes

The profile and sync state locks serialize each batch and cursor. Keep one current record per key, including null deletion markers. Version 3 clients still retry operation UUIDs, so preserve those receipts throughout the active epoch. The client preserves the base revision of unsent edits while pulling updates. It clears an outgoing operation only when the acknowledged UUID still matches. Restore changes the account epoch. Android then discards old pending operations and reloads the account snapshot. The dedicated WebSocket carries invalidations only. Foreground Android also polls on timeout for deployments without WebSocket forwarding. Existing media, playlist and guide APIs remain authoritative.

Sync version 4 adds a writer UUID and sequence number to each push. Migration 47 stores the last sequence, request digest and results per profile, epoch and writer. The server commits them with the edits. It returns the saved results on an exact retry and rejects stale, changed or skipped batches. Profile restoration clears both forms of retry state.

Android enrolls after a version 4 pull and an empty legacy queue. It persists one encrypted batch before transmission and advances the sequence in the transaction acknowledging that batch. A concurrent replacement keeps its own UUID. Failed requests retain the batch through restart. If a previously enrolled server stops advertising batch support, synchronization waits for support to return. Upgrade Nuvora Server first.

Android stores the outgoing journal inside the account-scoped catalog database. Ordinary keys use server arrival order. Catalog checkpoints, vault updates and deletion conflicts compare revisions. The server rechecks media ownership and visibility before applying queued playback edits. Account policy overlays local playback defaults. Temporary server failure keeps a session-bound Home cache available with existing restrictions. A scheduled refresh lease tracks successful playlist and guide updates independently.

Android hosts title details and source dialogs inside Home. Sync continues to write the journal while a catalog or picker is open. The model defers replacing that Home view, retaining the latest shelves and any outstanding redraw for the same screen instance. Returning to Home consumes the update. A new member or changed permissions bypass the delay, and a dismissed picker cannot resume updates on behalf of a newer one.

The server reads the same v1 and v2 archives as beta 4. It snapshots the ciphertext into an anonymous file, verifies the complete tag before parsing and authenticates again while parsing. A private encrypted batch file replaces SQLite staging. An index of offsets, profile headers and ID mappings stay in process memory. The archive job limit is one per process. The server rechecks the administrator session and family review under PostgreSQL locks before applying the selected sections.


Portable archives share the [versioned envelope](docs/backups.md#archive-formats). The provider vault uses a separate authenticated header, NVault01. Android decrypts credentials only on explicit unlock and saves them through the respective local adapters. The Dashboard passes a saved filename or a session-bound upload ID to preview and restore. The review binds the encoded file digest, session and family state. The server restores the selected sections in one transaction. Offline restore uses separate SQLite transactions and Android preferences with a recovery file. Those stores cannot provide a single crash-atomic commit.

## Goal 13 · Customization

Migration 33 adds settings templates and server and group preference maps. The Dashboard and server share a strict, bounded [schema](core/customization.ts). Revisions protect template edits and bulk operations. Member changes use the existing journal and invalidation path. Server defaults, group defaults, account values and locks are applied in that order. A whole-category lock uses JSON null to enforce inherited values for omitted keys.

Sync version 3 uses the same validated settings for Dashboard controls, templates and Android playback. Android seeds existing source choices and non-default segment modes once per profile during upgrade. A server record, including a cleared preference, takes precedence over a seed. Picker references contain a connection or playlist ID, a personal addon digest or a device source category. They affect presentation within the profile’s existing grants. The Dashboard checks addon capabilities separately using the manifest cache.

Android keeps the previous layout order as the initial configuration. An optional private Home and navigation layout replaces those two categories for one account on one device, below administrator locks. Offline mode has its own scope. Private artwork and the most recent channel stay local. Remote bindings follow the profile. The catalog loads custom rows near the viewport using a limited dispatcher and per-source cursors. Layouts refer to provider selections by digest. Provider adapters continue to enforce availability, policy and playback authorization.

Remote dispatch checks the active screen and visible controls before assigning D-pad events. The five-second hardware Back recovery clears only the current scope’s mappings. Standard channel opening, first focus and player loading text are unchanged.

## Goal 14 beta boundaries

Nuvora Server, Dashboard and the browser bundle share one release version and Docker image. The browser compares its compiled version with the active deployment and lets the user reload after saving work. Android phones, tablets and TV share one independent APK and monotonic version code. Connect protocols, database migrations and synchronization versions have separate lifecycles. The self-hosted server advertises local compatibility rules. It never checks release feeds or prompts operators to upgrade.

The Android updater chooses a signed GitHub release by protocol, minimum build, device API and channel. The server supplies neither executable URLs nor signing keys. A protocol mismatch blocks connected operations while preserving recovery and separate Offline use. Migration 51 stores optional version reports and one pending reminder per session. Reminders are admin-only, audited and acknowledged after presentation. A report is informational and confers no privileges.

Release APKs use `io.github.nuvoraclient.nuvora` and the existing signing identity. Debug and instrumentation builds keep distinct identities. The manual Release workflow checks the exact push on main. It builds selected components, runs native image checks when shipping the server and signs Android in `beta-signing`. The approved `beta-publication` job creates component tags and checks anonymous downloads before promoting the image alias or publishing the separately signed catalog. See the [runbook](docs/release.md).

Member Android clients can opt into a 30-day absolute deadline during login or pairing. Check role and session capacity under the same account lock. All other sessions get 12 hours. Refresh preserves the deadline. The client signal grants no authority. Login and profile PIN budgets supplement peer limits and reserve attempts before password verification.

The selected performance setting follows the profile. Apply device ceilings when allocating caches. Catalog metadata uses bounded workers, scoped cache keys and a second cache check under a striped mutex. Artwork has a separate queue. Requests for one original serialize across sizes and recheck the cache. A focused header takes priority over visible cards, nearby cards and stale-image refresh. At most one speculative task runs at once.

Catalog bitmaps share an 8, 16 or 32 MiB budget before device limits, split equally between backdrops and smaller images. The private cache directory holds at most 4,096 encrypted originals under one 64, 192 or 384 MiB limit. Entries use hashed filenames, a library key and an authenticated timestamp. Evict in least-recently-used order, accept OS reclamation and reuse compatible older encrypted feed entries. Serve a usable stale image immediately while refreshing it in the background after 24 hours. Profile removal invalidates active handles and removes that scope’s files. Network access rules still apply to cache reads.

Diagnostics export uses an allowlist of process counters and version numbers. No provider data or raw exception messages are collected for that report.
