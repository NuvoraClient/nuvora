# Changelog

## Unreleased · Nuvora Server 0.2.0-beta.5 candidate

[Nuvora Server](docs/rust-migration.md) now runs in Rust and uses PostgreSQL 18 in all environments. The server keeps Connect protocol 4 and the existing beta 4 operations. It adds sync version 9. This checkout adds catalog version 4 for Android and advances PostgreSQL to schema 65. Reverting to beta 4 requires the [offline catalog rollback](docs/rust-migration.md#rollout-and-rollback).

- Register shutdown handlers before announcing server readiness so immediate restarts stop cleanly.
- Keep new sign-ins available while a managed guide publishes. PostgreSQL observes the remaining refresh timeout. Both test accounts signed in during a [scheduled refresh after the upgrade](PROGRESS.md#2027-01-02--development-server-and-shield-update).
- Load new guides without comparing every programme against an empty schedule.
- Replacing activity clears favorites, progress and recent channels created after the backup. Merging preserves entries absent from the archive. Only unresolved records remain in the recovery queue.
- Reduce disk use for new libraries and skip unused catalog checks in global search. Keep episode indexes smaller and avoid scanning entire shared libraries when saving a title. Allow maintenance time for three index rebuilds during the [database upgrade](docs/rust-migration.md#rollout-and-rollback).
- Closing the Dashboard credential panel now cancels pending requests and clears its reveal timer.
- Limit playback thread growth on Android 11 SHIELD devices during repeated channel and movie switches.
- Keep D-pad focus on the keypad button after canceling channel entry, even when the previous channel's controls would have timed out.
- Reuse the bundled heading weights and fallback landscape artwork to reduce native memory growth when reopening screens.
- Recover promptly when an established party connection closes during session renewal.
- Start a private [watch party](docs/watch-party.md) on Android. Up to eight profiles on the same server can watch a movie or episode together, pick different sources and follow the host’s controls. The participant list shows who is ready or buffering.
- The [paired emulator test](docs/platforms.md#android-studio-virtual-devices) measures synchronization and buffering recovery with generated media. See the [release audit](docs/release-audit.md) for eight-player results and the outstanding real-provider retest.
- Multiview starts with the new channel’s audio. **Listen to** switches the active audio track, including during HDMI passthrough. Both videos play without a speaker badge or second-channel caption.
- Build calendar schedules visually for library, playlist and guide refreshes and automatic backups on Android and the Dashboard. Choose individual values, ranges or steps, combine rules and preview the next three runs. Editing the generated cron expression is optional.
- Existing elapsed intervals keep their timing. Personal server schedules can be changed on Android without re-entering credentials.
- Choose Automatic, AM/PM or 24-hour clocks separately for Android profiles and the Dashboard browser. In the Dashboard, open **Customization → Appearance** to set the time format. Job times appear as plain text.
- Dashboard Overview and connection details show when a library refresh finished and when the next library, guide or retry job is due. Times use the browser’s time zone.
- Android skips Remux in automatic playback by default. Turn on **Include Remux** to rank it in **Release type priority**. Manual selection stays available.
- Subtitle preferences compare embedded and addon tracks by type. Tracks show SDH, Forced and known formats. Local documents and addons support ASS/SSA and PGS/SUP.
- Movie and episode controls show the current and estimated finish times. Rotation retains playback. Home restores missing artwork and opens at the top when personal rows are empty.
- Multiview counts subscriptions separately even on a shared host. Dashboard refreshes keep running after you leave. Check progress on the connection or in Overview.
- Dashboard Overview keeps updating while search indexes build. Clock schedules on Android, the Dashboard and Nuvora Server now handle half-hour daylight saving changes.
- [Backups and recovery](docs/backups.md) keep settings, connections and personal data on Nuvora Server and Android Offline. They omit playlists, libraries and downloadable details. Restore explains what it skips in old files, preserves existing libraries and queues one refresh per eligible connection.
- Full server backups can recreate regular users and permissions. Supply fresh passwords and new PINs for missing protected profiles. The Dashboard streams encrypted downloads. The configurable server archive limit defaults to 8 GiB.
- Android Refresh starts a new source check. An incomplete count shows confirmed choices and offers Retry.
- Managed imports prepare assignments while building indexes. A million synthetic Xtream titles took [7.07 seconds](docs/catalog-performance.md#schema-60-measurements) to publish on the test workstation.
- Xtream imports now read indexed season arrays as well as named seasons. Empty results skip redundant searches and completed searches keep visible track lookups alive.
- Playback links survive temporary cleanup errors. Android continues checking editions when an individual provider stalls.
- Home retrieves recent titles from authorized catalog ranges. Android skips unchanged idle shelf reads between reconciliations.
- Android shows cached episodes first and checks all remaining versions automatically. The picker shows how many checks remain and keeps earlier choices playable. Empty tabs explain whether a connection found no matches, timed out or was unavailable. Movie matches appear independently of visible track details.
- An empty Xtream episode collection returns zero results on Android and Nuvora Server. Both can try the edition again on a later search.
- Nuvora Server reuses episode track information, shares concurrent metadata requests and reads shared catalog tracks without creating persistent media. Added [live picker checks](docs/local-library.md#source-picker-checks) and separate publication and reconciliation timings.
- Large verified catalogs open for browsing, exact picker checks and playback while broad search indexes finish in the background. Android displays **Search indexing** and retries when a complete page needs the index. The Dashboard tracks pending builds and retries.
- Simultaneous managed Xtream, M3U, Jellyfin, Emby and Plex refreshes can share identical provider downloads. Each connection retains independent permissions and storage.
- Connected Android can send only the changed blocks of eligible personal M3U replacements. A full upload handles incompatible changes and older servers. See the [schema 59 measurements](docs/catalog-performance.md#schema-59-measurements).
- Shared catalog imports overlap row encoding with provider reads. The picker checks the active session and profile grant without loading appearance settings. Common searches try a short ordered page before consulting the full text index.
- Xtream validates complete byte ranges of unchanged titles. Personal M3U uploads store encrypted temporary frames in binary. The [performance report](docs/catalog-performance.md#schema-58-measurements) includes a five-profile upgrade and storage measurements.
- Older managed libraries now fetch and validate a fresh catalog before switching. Favorites, progress, settings and active streams are protected. Untouched titles may receive new IDs and need device-only matches again. Allow temporary space for both copies. The Dashboard tracks background cleanup, downloads and index time.
- Large initial imports can write while parsing and build two indexes at a time. Xtream and playlist downloads request gzip. Structural changes can reuse already downloaded sections within the refresh.
- [Shared video catalogs](docs/catalog-performance.md#automatic-library-upgrades) are now automatic. After a version update, the server refreshes assigned managed libraries once in the background, even with scheduled refresh disabled. Direct sources stay on the device. The Dashboard shows progress and retries.
- Xtream skips unchanged blocks after validation. Repeated video URLs can keep several categories in one catalog. Large named M3U uploads can use private catalogs and compare changed blocks. Unchanged managed XMLTV guides can skip database staging. Existing scheduled refresh settings remain in effect.
- Named M3U uploads can stage encrypted blocks and compare changes before writing titles. Xtream can reuse strongly validated lists, XMLTV skips unchanged programme writes and playlist search limits the first pass for common terms.
- Server-managed M3U, media servers, shares, portals and cloud libraries can reuse unchanged entries. Jellyfin, Emby and Plex use bounded pages and slow down on provider errors. A strong M3U validator can avoid an entire download. Identical personal replacements skip publication after staging.
- Import batches share a writer and respond to picker waits. Administrator overview counters distinguish provider work, comparison, publication and maintenance. Simultaneous exact guide counts can share a query within a profile.
- Server-managed Xtream refreshes compare individual streams and shows. Small changes preserve unaffected groups and episodes. The next successful refresh expires only expanded shows without a reliable provider timestamp and other shows whose metadata requires revalidation. New playlists with unique entries use a shorter import path.
- Android displays the connected guide while the server calculates exact filtered positions. Deeper programme searches use time bounds that respect per-channel clock corrections.
- Android asks for movie and episode candidates by provider ID, title, year and episode coordinates. One 45-second source check keeps playable results and cancels pending calls on timeout, refresh or dismissal. Older servers retain the previous lookup path.
- Server-managed Xtream title sections accept up to one million rows and 1 GiB. Unchanged sections skip database staging and stable series retain their expanded episodes. A first expansion updates only the relevant media.
- Playlist and guide searches use new indexes. The library overview and unfiltered totals use transactionally maintained counts. In-flight checks can share a read within one profile. The [performance guide](docs/catalog-performance.md) includes measured PostgreSQL CPU, memory and latency, monitoring and upgrade instructions.

- Start the [persistent local library](docs/local-library.md) with `npm run server` on port 18787. The SHIELD connects directly over the LAN without an ADB tunnel. Local checks reuse the same PostgreSQL volume and keys across restarts. The disposable test runner rejects direct server launches.
- The Alpine runtime contains the Rust server and Dashboard assets. Signed read-only SMB runs in Rust. Node.js, Java and SQLite are absent from the runtime image. The previous service can be built from its pinned release for compatibility checks.
- Existing accounts, profile access, provider connections, playlist and guide imports, playback limits, sync and encrypted v1/v2 backups are covered by compatibility tests. Server errors and slow database statements include redacted request IDs, error classifications and timings.
- The same native amd64 and arm64 image checks run before release and in branch verification. They exercise the published beta 4 image, PostgreSQL recovery, signed Samba, provider workflows and both dependency inventories.
- Android contract tests now issue pairing codes when the test client is ready, so a long build cannot expire the code.
- Global library searches now use the PostgreSQL text index for rare terms and can stop after one page for common terms. Bulk imports, encrypted library restores and PGlite transfer refresh the index when permitted. Page order, custom channel names and profile visibility are preserved.
- In eight hours of synthetic playback tests, 13,775 sessions started and released their slots with up to 16 concurrent viewers. No reservation remained after any of the 1,900 rounds.
- Across five measured Linux amd64 pairs, Rust used 85.3% less peak server memory during a 2.6-million-entry import in 26 batches. The import took 12.5% less time. Single-title search p95 fell from 1,605 ms to 1.80 ms. See the [workloads, individual measurements and limitations](docs/rust-migration.md#reproduce-the-measurements).

## [Server and Android 0.2.0-beta.4](docs/beta-4.md)

**Continue watching and Next up now open details.** Hold a card to resume immediately or choose a different source. [Compare the old and new Home screens](docs/beta-4.md#what-changed-since-beta-3).

For connected libraries, [upgrade Server first](docs/beta-4.md#upgrade-from-beta-3). Install the signed Android APK over beta 3 once to enable in-app updates.

### Android · Browsing and playback

- **Home and details.** Full-width backdrops, optional title logos and text fade together. Preview and series headers leave actions to the cards. [Hold a title](docs/images/android-title-actions.png) or [episode](docs/images/android-episode-actions.png) to play, resume, choose a source, change watched status, edit My list or Collections, or hide a saved position without losing it.
- **Navigation.** A compact [TV sidebar](docs/images/android-sidebar.png) highlights the whole row and keeps its icons fixed. Phones and tablets get [bottom tabs](docs/images/android-home-phone.png). In Settings, Left returns to your category and Right restores the last control.
- **Search and discovery.** Results appear as providers respond. Down moves into results and Up returns to the query. Movies and Series put catalog, genre, year and sort under [Filters](docs/images/android-grid-tv.png). Watchlist and Collections can open saved details while sources load. Media options groups account and library controls.
- **Choosing a stream.** [Automatic source selection](docs/images/android-source-settings.png) keeps Provider first as the default and adds Best match and Always ask. Set resolution, HDR, audio language, codec, file size, provider order and wait time. Track information can correct release labels. Use Choose source for a specific Jellyfin, Plex or Emby edition.
- **Android TV Home.** Enable [Continue watching, Next up, Combined or Watchlist](docs/images/android-tv-channels.png) independently. The first three use wide artwork with episode badges and episode stills when available. Watchlist keeps posters. Rows start off. Protected details require the PIN. TV gets a wide banner and Android gets adaptive, themed and legacy icons.

### Loading and responsiveness

- Home prepares the first visible cards behind a loading circle with a two-second artwork fallback. Saved titles can appear while the catalog loads. Nearby images load in the background and an encrypted cache reuses artwork across launches.
- In a [full-HD SHIELD test](docs/performance.md#vertical-browsing-and-artwork-reuse), all 108 vertical and 900 horizontal moves reached their targets. Both repeat passes used cached artwork with zero image requests in that run. The fixture used synthetic media.

### Family profiles and updates

- **Dashboard.** [Device reports and reminders](docs/releases/server.md) show available updates and installation outcomes. Send a reminder to one eligible device or the household. Set automatic source defaults by profile or template. Locks take precedence over device overrides.
- **Android build 5.** The app checks signed releases against device and server support, verifies the APK and asks for Android confirmation. Unsupported clients can retry, switch servers or use their separate Offline library.
- **Server, Dashboard and web.** Migration 51 stores version reports and reminders. Sync version 5 shares hidden Continue watching entries within a profile. Open browser tabs offer a reload after deployment. Server upgrades remain manual.
- **Distribution.** [Release](docs/release.md) can publish either component or both from one commit. Server and Android have their own tags and checksums.


## [0.2.0-beta.3](docs/beta.md)

**A cinematic redesign for Android and the Dashboard, fewer steps to start watching, and faster browsing in large libraries.** On SHIELD, Home kept focus through 900 remote moves while making 80% fewer artwork requests in our scrolling test.

For connected libraries, [upgrade Nuvora Server before Android](docs/beta.md#upgrade-from-beta-2).

### UI redesign for Android TV, phones, tablets and web

- **Android TV.** [Home](docs/images/android-continue.png) extends the selected title’s backdrop behind the navigation rail. Larger titles, quieter secondary buttons and a violet primary action put Play or Resume first. The active destination stays highlighted as you move into a row.
- **Focus and motion.** The focused poster zooms slightly inside its frame. Neighbouring cards stay put. Setting motion to zero disables the zoom. Focus, selection, hover and press now have distinct visual feedback.
- **Phones and tablets.** [Title controls](docs/images/android-phone-title.png) stack on narrow screens or with larger text. Buttons have a minimum 48 dp touch target. Movie and series grids adapt to screen width, text scale and poster size.
- **Dashboard and web accounts.** An illustrated horizon ties together sign-in, setup and profile pages. Android and web bundle Manrope locally for headings. Android respects custom font and accent choices. Existing destinations, defaults and custom layouts stay in place.
- **Forms and dialogs.** Long web dialogs keep their header controls visible while scrolling. Addon and import options highlight checked items, and their columns adapt to smaller screens.

### UX improvements from Home to playback

- **Resume in one press.** Select a **Continue watching** card to resume at the saved position. **Next up** starts the suggested episode. Nuvora checks your preferred providers automatically. Choose **Show sources** to take over.
- **Keep your place.** Moving between Resume and a matching Home card keeps the artwork and synopsis steady. Back returns you to the catalog grid or episode you were browsing. Changing genre preserves your sort order.
- **Recover without another search.** If playback fails, choose **Retry** or **Choose another source** for the same title and profile. The player also lets you switch sources during playback.
- **Reach settings faster.** Hold **Settings** on Home to open profile controls. [Settings](docs/images/android-tv-settings.png) keeps categories beside their controls on TVs and wide tablets. Phones use one list. Search groups matches by category.
- **Set up a library.** The [Dashboard](docs/images/first-source.png) guides new administrators through adding a connection, choosing profiles and pairing Android. The schedule editor previews the next run. **Weekdays** and **Every day** select common schedules in one click on the web.

### Performance improvements

Android cancels obsolete artwork requests, reuses cards and waits for fast scrolling to settle before loading uncached backdrops. The web account page loads Dashboard code on demand. Nuvora Server indexes common guide and source queries and processes imports and exports in batches.

| Development benchmark | Before | After |
| --- | ---: | ---: |
| SHIELD artwork requests across three passes through Home | 979 | 193 |
| SHIELD Home directional key handler, median | 170 µs | 23 µs |
| Android SQLite page of 50 channels without listings, host test | 13.1 ms | 1.0 ms |
| Initial web scripts and styles transferred to a Brotli-capable browser | 481 KB | 77 KB |
| Requests for those scripts and styles on a repeat visit | 2 | 0 |
| PostgreSQL 18 movie lookup with two provider tags | 100 ms | 2 ms |
| PostgreSQL 18 first guide page with totals for one playlist | 196 ms | 8 ms |
| Time to first file in a simulated 100,000-file cloud scan | 223 ms | 14 ms |
| Peak process memory converting 100,000 Stalker channels | 378 MiB | 160 MiB |
| Peak process memory encoding a backup with 100,000 activity rows | 334 MiB | 123 MiB |
| Database queries for one sync notification to 100 matching sockets | 101 | 2 |

These [development measurements](docs/performance-audit.md#measurements) compare individual changes on synthetic workloads. The key timing covers only Nuvora’s handler. [Server timings](docs/performance.md#postgresql-source-picker-and-live-tv) exclude network and device time. Cold launch and time to first video frame showed no consistent improvement on SHIELD.

### Series, seasons and episodes

- On [series details](docs/images/android-episode.png), **Play** replaces the **Episodes** button and starts the first regular episode when you have no saved position. **Resume** shows the episode and saved time when you have one.
- Move directly from the season tabs to the episode cards with Down. Up returns to the selected season. The watched count sits beside the tabs on wide screens and above them on narrow screens or with large text.
- Returning from playback restores the selected season and episode. Long seasons open around the selected episode and load earlier and later cards in groups of 16 as you scroll.
- **More actions** lets you play the selected episode, compare sources or change watched status for the episode or season. Movie details also have a visible watched-status action.

### Playback and source selection

- Series playback loads the other episodes so the in-player picker can still switch seasons. Switching profiles cancels a pending source selection. Leaving Offline mode releases the active stream slot.
- **Play** and **Resume** check fresh, playable matches in profile priority order. Each provider keeps its own result order. A cached match alone cannot start playback.
- A lower-ranked match waits up to three seconds from the button press. If all checks finish sooner, playback can start sooner. If nothing is ready at three seconds, the first playable result can still start as checks finish. Individual [provider checks](docs/providers.md) retain their 45-second timeout.
- Open **Sources** on a title, hold Select on an episode or choose [Show sources](docs/images/android-sources.png) during lookup to pick a version yourself. Late replies cannot start playback after you take over. Your choice leaves the profile order intact. Android waits until you open the picker to request track details for alternative sources.
- **Play next** and autoplay still look for a single matching release on the same provider. If the match is ambiguous, the picker opens.

### Live TV and Multiview

- Live TV and both Multiview panes now prefer **MPEG-TS** on Automatic whenever the provider offers it, across all buffer settings. Saved channel choices take priority. Direct connections keep format overrides separate for each catalog. If the alternative fails, the player can return to the original channel link. Recording and replay keep their existing format rules.
- **Quick start** and **Steady** now control buffering independently of stream format. Use **Playback options → Stream type** for a channel override.
- The expanded [guide preview](docs/images/android-tv-guide.png) shows how far the current programme has progressed. On wide screens, live controls show the channel logo when available and enabled. The player distinguishes played, buffered and remaining sections on the seek bar.

### Android browsing, imports and subtitles

- The current backdrop stays visible while the next title loads. Moving between episodes of the same series updates the play action without reloading the artwork.
- Home keeps focus when you back out of Resume immediately. Closing the picker stops further Xtream episode lookups. An import already accepted by the server can finish without redrawing Home each time new episodes arrive.
- Home keeps neighbouring posters ready as more results load. Android reuses catalog lists for additional search results. Dismissed pickers release their listeners, and replacing a Direct catalog closes the previous database connection.
- During a playlist import, Android shows an activity bar alongside the completed batch count. The [Offline option](docs/images/android-connect.png) and its explanation now sit together outside the server sign-in form.
- Watchlist and Next up fetch details in small parallel groups. Android reserves a separate lookup for the preferred source alongside up to three ordinary checks. It moves addon catalog processing off the UI thread and reuses source rows when late results arrive.
- Restoring an unlocked account avoids a duplicate account request. On TV, reserved Home navigation keys skip custom mapping lookups.
- The local guide skips repeated empty listing queries. Addon guide refreshes read the channel identifiers they need and generate XML incrementally.
- Android indexes timed subtitles and reuses the displayed cues between changes. Seeking still handles overlapping captions and subtitle delays.

### Refresh and backup schedules

- The [schedule editor](docs/images/refresh-editor.png) on Android and the Dashboard lets you pick a local time or a minute each hour, select weekdays and check the time zone and next run. Existing intervals remain in place. Refreshes also support **Manual only**.
- Set channel lists and programme guides independently. Indexed libraries and downloads have their own refresh controls. Direct connections refresh on each Android device when you next open the source after its scheduled time.
- The Android **Playlists** screen shows the saved schedule. Connected profiles sync playlist and guide refresh times across devices.
- Server jobs check once a minute. Devices sharing a scheduled refresh coordinate each occurrence. Clock schedules skip missing daylight-saving hours and can run twice during a repeated hour.
- Server and Offline backups support weekday and hourly schedules alongside 1–30 day intervals. The server catches up once after downtime. Android checks overdue work at launch, and power or storage restrictions can delay background runs.

### Dashboard and web accounts

- The [mobile setup guide](docs/images/first-source-mobile.png) fits the connection steps into a single column. Returning administrators land on **Users**.
- [Review addon features](docs/images/addon-features.png) separates Stremio capabilities from individual catalogs. Review movie and series streams, subtitles, metadata, Live TV, linked M3U channels and programme guides where supported. Choose which catalogs to share and whether to include Search and default Home rows.
- For M3U and Xtream, **Import content** lets you choose channels, movies, series and radio. **Refresh schedule** and **Stream limit** have separate controls. The stream limit explains how many streams can run at once across profiles.
- The [profile chooser and account tools](docs/images/web-profile.png) show avatars, locked profiles and the signed-in account. You can cancel a PIN prompt. Keyboard focus is easier to see, and forms adapt to smaller screens.
- Settings templates now show how many preferences are selected and whether the template has unsaved changes. Switching Dashboard sections moves keyboard focus to the new content.
- Server setup, device pairing and sign-in have distinct headings and a new illustrated background. If the Dashboard fails to load, **Retry** reloads the page.
- Removed playlist upload from browser profiles. Personal imports remain available on Android under **Settings → Live TV → Playlists**.
- The account page combines overlapping account reads and cancels stale requests on profile changes. Production builds serve Brotli or gzip assets and let browsers reuse versioned scripts and styles.

### Backups and sync

- The Dashboard uploads a local restore file once for both preview and restore. Saved backups stay on the server. Temporary uploads belong to the administrator session and expire after 15 minutes or when you close the editor.
- Nuvora Server encrypts exports as it reads rows, verifies archives before processing their contents and stages large restores in batches. Android writes library rows incrementally and checks size during export. [Archive limits and formats](docs/backups.md) are unchanged.
- Sync version 4 lets Android retry an encrypted batch after a lost response or restart. The server remembers the last acknowledged batch per writer so a retry cannot apply the same edits twice. Earlier clients can still sync.
- Android sends outstanding edits from older installations before switching to the new retry format. A newer change to the same setting stays queued while Android retries the earlier batch.
- Connected devices share one session check per sync notification. Restoring a profile discards obsolete sync receipts.

### Nuvora Server and deployment

- Migrations 47–50 add sync retry tracking, indexes for title and provider lookup, Live TV browsing indexes and independent refresh schedules. Allow [time and disk space for indexing](docs/deployment.md#upgrading-large-libraries) on first startup. Search still works without the optional PostgreSQL `pg_trgm` extension.
- Guide groups, filtered channel pages and programme searches do less work on large playlists. Broad programme searches can cross time slots without sorting every match.
- Cloud folders and managed Stalker channels enter staging as results arrive. A late portal error or channel-count mismatch still blocks import and playback. Artwork downloads stop when a client disconnects.
- Relay cleanup passes no longer overlap. A stream stops if the previous authorization check is still pending at the next check.
- Match the response header `X-Request-Id` to [Docker logs](docs/deployment.md#debugging-requests-in-docker) for sanitized failures and database timings. Separate events identify failed backups and refreshes. Set `NUVORA_SLOW_QUERY_MS` to change the 250 ms cumulative database warning threshold or use 0 to disable it.

### Verification

- The SHIELD completed 900 navigation moves across paged results. The new `priority` TV test covers delayed providers, Resume across sources, manual takeover and a quick Back. A separate 30-minute test completed 56 playback and release cycles.
- Release checks now compare the Android user agent and both lockfile versions with the package version, and verify the APK version code against Gradle. The beta 2 upgrade test checks that refresh intervals and addon choices survive migration and restart.

See the [performance audit](docs/performance-audit.md), [server benchmarks](docs/performance.md#postgresql-source-picker-and-live-tv) and [release checks](PROGRESS.md#2026-12-27--beta-3-release-preparation) for test conditions and outstanding hardware coverage.

## [0.2.0-beta.2](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.2) · 2026-12-24

### Playback and progress

- Matched sources share progress per movie or episode. Continue watching shows one card per movie or series with the original artwork. Next up finds the next unwatched episode, including across seasons.
- Hold Select on an episode, season tab or movie poster to change watched status. Completed videos lose their progress bar.
- Choose how to skip recaps, intros, credits and previews. Android reads named chapters and TheIntroDB markers. A single press of Select activates Skip or Play next while the controls are hidden. The player shows one prompt at a time and keeps scenes after the credits reachable.
- Play next and autoplay remember your selected release for the next catalog episode. Android checks the selected source before showing the picker. Changes to file size, bitrate and seeder counts no longer prevent a match. Select **Show sources** to choose manually.
- Connected playback keeps the buffer during a pause. Idle players release capacity on the updated server.
- Audio, subtitles and video scroll independently on wide screens. Android loads addon subtitles at playback start, groups tracks by language and can select a matching addon track automatically.

### Sources and addons

- Choose a metadata provider and reorder playback sources per profile. The picker preserves provider order and shows compatible stream addons. Subtitle-only addons remain available in Tracks.
- The picker limits lookups to the requested media kind, skips full playlist counts and displays results in batches. Longer details wrap, more results fit on screen and Down from a source tab starts at the first result as providers load.
- Source cards retain track details across tab changes and support additional Xtream response formats. Playlist labels show the group. Media server cards omit routing modes. Android checks the server for managed Xtream episodes after a playlist refresh.
- Choose which Stremio addon features and catalogs to import. Browse enabled catalogs on Home, in Movies and Series, or through the assigned addon browser. Android supports addon metadata, stream hints, in-player subtitles and paged channel lists and schedules.
- Search covers movies and series. Live TV includes addon channels, optional M3U playlists and compatible schedules. Search channels and programmes there, including channels without guide data.

### Android navigation

- **Who’s watching?** uses illustrated avatars, lock badges and a TV focus ring. Refresh and exit actions move to the header. Offline mode has an Add profile tile.
- Android TV scrolls smoothly, keeps row headings visible and restores grid positions. Movies, Series and Search display six posters per row. The sidebar overlays content. Season and source tabs switch on horizontal focus and retain selection when moving vertically.
- Background Home updates preserve the open source picker and episode focus. Settings and cards have more space, and icon actions show labels on focus or hover.
- Search, PIN prompts and dedicated text fields open the keyboard automatically. Next moves through forms. Playlist search keeps the cursor in place and the Live TV group filter no longer submits a programme search.

### Dashboard and Nuvora Server

- Dashboard manages all 84 portable Android preferences through profiles, server defaults, locks and reusable templates. Connected devices share metadata provider selection, source order and individual playback segment settings.
- Administrators can limit assigned addon features and catalogs. Each profile can hide additional imports.
- Update Nuvora Server before Android. Migrations 44–46 add series identifiers, paused playback state and addon preferences. Existing disabled addon assignments stay disabled. See the [beta 1 upgrade steps](https://github.com/NuvoraClient/nuvora/blob/v0.2.0-beta.2/docs/beta.md#upgrade-from-beta-1).
- Server images build the SQLite library required by Node.js without the FTS5 search extension affected by CVE-2026-154739 and CVE-2026-154740. The image check verifies that FTS5 is unavailable.
- Release publication retries individual GHCR uploads when the registry reports a missing blob. Permission failures and duplicate versions remain visible.

## [0.2.0-beta.1](https://github.com/NuvoraClient/nuvora/releases/tag/v0.2.0-beta.1) · 2026-12-22

- Published the first public beta with a signed universal Android APK, Nuvora Server images for Linux amd64 and arm64, Compose files and checksums. See the [installation guide](docs/beta.md) and [publication record](PROGRESS.md#2026-12-22--beta-1-publication).

- Fixed release signing and APK verification on runners where `sdkmanager` is missing from PATH.

- Verified both native server images and the SHIELD regression, family and upgrade suites on `687bcf6`. The [candidate report](PROGRESS.md#2026-12-22--beta-1-candidate-report) records retries and the earlier two-hour stability run accepted for this build.

- Switched the server runtime to Alpine with Node.js 24 and OpenJDK 17. npm stays in the build stage. AMD64 and ARM64 scans now report independently and retain package details when findings block release.

- Removed Apple simulator CI while Apple development is deferred.

- Fixed Android verification and beta builds requesting the obsolete SDK package `tools`.

- Combined preparation and publication into one manual Release workflow on `main`. It reuses CI, checks the APK and both native images, signs automatically and waits for one approval before creating the tag and publishing. Added public download checks. Existing maintainers need to [update GitHub environments and tag rules](docs/release.md#maintainer-setup) once.

- Removed the web library. Administrators open Connections at setup and Users on later sign-ins. Members keep profile tools, device pairing and authorized M3U uploads. Empty Connections now reads “No connections yet.”
- Added Android TV and Dashboard screenshots and a feature overview to the README.
- Android explains Offline mode and offers source settings to people with permission when a title has no matches.
- Regular Android members can stay signed in for 30 days when signing in or pairing. Devices shows the expiry. Administrator and browser sessions keep the 12-hour limit. Added per-account and per-profile attempt limits.
- Added a profile performance setting, bounded artwork cache and faster broad TV guide search. Added keyboard access to Dashboard content and improved Android Settings focus and sizing.
- On Android TV, closing Tracks or Playback options restores focus to the button that opened the menu, even if the movie controls timed out. Fixed intermittent missing MPEG-TS bitrate readings.
- Added a local, opt-in diagnostics export and license information under About Nuvora.
- Released the source under the MIT license and gave the signed Android app a separate application ID so it can run alongside the development build.

- Fixed an Android sign-in message after a device is revoked while the player is in the background. Returning to the player now explains that the session expired or was revoked.

- Android movie and episode source cards show separate video and audio details from Jellyfin, Emby, Plex and Xtream metadata. Missing details stay hidden. The picker never probes a stream.

- Removed the empty generic Playlist tab from the Android source picker. Matching playlists get named tabs. Cards show available provider, route, duration and group details. Direct media servers can offer separate playable versions.
- Removed media servers, downloads and network shares from Android Live TV playlist settings and Dashboard guide choices. Playlist reordering preserves other libraries.

- Jellyfin and Emby libraries can match episodes missing TVDB IDs using the series ID, season and episode. Refresh the library after upgrading. Android combines duplicate Continue Watching cards for the same IMDb movie.
- Guide previews can use a matching poster from the profile, then the channel logo or a local badge. Server migration 43 indexes poster lookups.
- Managed addon playback recognizes extensionless HLS and DASH manifests and supports separate public HTTPS delivery hosts. The picker prioritizes web-ready options and explains recognized IP blocks.

- Fixed missing Jellyfin and Emby sources in the Android movie and episode picker. Refresh server-indexed libraries to import available IMDb, TMDB movie and TVDB episode IDs.
- Fixed false Xtream connection failures when a provider supports the player API but disables playlist exports. The Dashboard now distinguishes account, HTTP and network errors without displaying private request details. Large Xtream catalogs stream in batches up to 512 MiB per response. Bulk playlist imports refresh database statistics before applying group selections.
- Managed guides accept the standard XMLTV declaration and additional timestamp formats. Guide failures keep the last successful playlist refresh time.

- Android keeps form inputs available after rejected sign-ins, PINs, provider submissions and edits. Android and the Dashboard warn about HTTP sign-in and provider connections. Compose keeps localhost:8787 available when an additional host address is configured.

- Renamed API proxy to Server-managed in connection settings. Server-managed keeps browsing on Nuvora Server and streams video straight from the provider.
- Expanded Android recording and timeshift to clear MPEG-TS, HLS master playlists, fragmented MP4 and compatible DASH. Added a profile quality preference and support for alternate audio and HLS WebVTT tracks.

- Removed recording permissions and playlist opt-in tags. Anyone with Watch access can record or use timeshift on supported channels. Added Android Direct recording and scheduling. Upgrade connected installations through migration 42.

- Added Direct device catalogs with profile activity, selective Xtream imports and lazy episode loading. Updated Dashboard source choices, recovery and playback renewal handling.

- Added signed SMB 2/3 folder indexing and seeking through Full proxy.

- Added one provider download per shared refresh, per-profile group ordering, artwork relay, and opt-in outbound media server progress for profile-only sources.

- Added visual profile settings and synchronized recording limits. Connected layouts follow the profile.

- Added reviewed profile creation and grant mapping during server restore. Preserve matching managed activity after removing a connection.

- Added optional profile creation and existing profile assignment when creating a login. Users without access can retry the profile picker.

- Added separate user and profile deletion with confirmation, session revocation and retained audit events. Deleting a login keeps every profile.
- Added shared connections for all current and future profiles with independent visibility. Server migration 37 removes addon host rules. Use Connections to share a configured addon.
- Added deletion of saved backups in the Dashboard and Android Offline mode. Android also supports removing an unlocked Offline profile and detaching its backup folder.

- Added Jellyfin and Emby password sign-in, Plex approval and server selection, and advanced token setup to managed connections.
- Added managed AllDebrid, Premiumize and TorBox downloads plus TheTVDB, licensed IMDb gateways, OMDb and Fanart.tv metadata.
- Android now groups profile connections by provider, offers a server metadata shortcut and supports OMDb for local lookups.

- Dashboard Connections now groups providers and shows their own address, credential, network and schedule controls. Connection tests use provider-specific resources.
- Added server-managed Stalker Portal (MAG) live TV with registration checks, profile assignments, optional XMLTV and fresh playback links through Full proxy. Android device imports remain separate.

- Moved profile controls into Profiles and made Synchronization a device status view. Migration 36 preserves existing recording permissions on each profile grant. The Users page manages sign-ins and devices.
- Removed appearance groups and theme templates from the Dashboard. Added a visible Delete action for each settings template and renamed Addons to Addon policy.
- Gave Backups and Audit log dedicated pages. Added restore from saved files, schedule summaries, dated searchable events and a web preview notice.

- Reorganized the Dashboard into searchable Users, Profiles and Connections pages. Added profile access and settings tabs, provider-specific forms, routing guidance and a warning before removing assignments.

- Added shared and Offline profiles, optional PINs, profile settings and grants, Dashboard support tools and searchable Android Settings categories.
- Added encrypted server-managed connections, explicit credential exposure controls, scheduled provider indexing and playback relay support. See [family setup](docs/family.md) for adapter coverage.

- Android movie posters and details now show playback progress. Completed movies keep a full bar after leaving Continue Watching.

- Android now supports editable Home rows and navigation shortcuts, custom themes, programme artwork previews and per-screen remote controls. Connected devices now share the selected profile’s layout.
- Dashboard administrators can apply saved settings templates once, lock settings and manage inherited defaults. Upgrade Nuvora Server through migration 33 for customization sync.
- Restoring a server library updates saved guide shortcuts and startup channel references to use the restored IDs.

- The live TV info card shows the playlist and group. On Android TV, the card opens with **Pause** focused. Opening or switching channels goes straight to the player, where “Opening stream…” appears until playback starts.
- A failed save to Recent channels in Offline mode no longer interrupts live playback.

- **Choose backup stream** can now browse other playlists, groups and favorites. A saved backup can take over from a different playlist if the primary channel fails.

- Android player info cards show the color format beside the codec for movies, episodes and live TV.

- Android playback statistics separate stream type, container, video codec and video format. Dolby Vision and HDR10+ profiles appear when reported. Network speed and HDR capability labels distinguish them from the playing video.
- Playback options on TV open without dimming the picture or animating the window.

- Android Offline mode can create, schedule and restore encrypted backups. Private links and provider credentials are opt-in.
- Connected devices can transfer eligible credentials with a separate passphrase, coordinate playlist and guide refreshes, sync episode progress and recover pending edits after connection loss.

- Dashboard administrators can schedule encrypted backups, export individual accounts and preview a transactional restore.

- Nuvora Connect now synchronizes Android playback defaults, row and tab order, saved titles and catalog resume cards. Dashboard administrators can enforce playback preferences and check device activity.

- Android plays clear MPEG-DASH and lets viewers switch between available MPEG-TS, HLS and DASH streams. The player remembers each channel’s selection on the device.
- The guide, mini guide and Multiview return to the selected group when reopened, including groups beyond the first page.

- Android playback statistics show the active stream type and bitrate. Continuous MPEG-TS channels now show a bitrate estimate in the live controls and statistics while the connection stays open.

- Automatic live playback in Offline mode can use continuous MPEG-TS on supported Xtream subscriptions and fall back to the saved HLS channel.
- Android Live TV now keeps more video in reserve on rolling HLS channels to reduce freezes when segments arrive late. Failed segment requests can retry without waiting for a long error response to finish. Quick start keeps the lower-delay tuning behavior.

- Android Offline mode skips rebuilding identical named playlists and TV guides after the first successful import. Changed guides retain matching listings. Playlist metadata and guide search indexing now use batch writes.

- Android shows per-episode progress below thumbnails on series pages and in the player. Update Nuvora Server for saved progress on connected playlist episodes.

- Added separate streaming addon tabs, in-memory catalog caching, Continue watching progress bars and a Home row that updates when you save a title.
- Held D-pad keys cross guide pages. Returning to Android checks overdue playlist and guide schedules. Playlist settings explain the two file import choices.
- Combined movie controls and the scrubber in one panel, added horizontal episode cards and protected audio when changing speed. Selected addon streams can follow permitted HTTPS redirects. Stalled live streams use bounded reconnection.

- Android now puts Continue watching first, links episode cards to series details and groups playable matches by source. Debrid profiles omit account IDs and usernames.
- Added compact bottom controls, stream and track details, episode selection and decoded audio for speed changes. Live TV includes programme details and playlist and group selection in the mini guide and Multiview.
- Batched playlist writes, reduced work during group edits and deletion, added independent 1–24 hour refresh intervals and kept provider errors in the setup form. Update Nuvora Server for filtered channel counts and connected episode lists.

- Added Android loading placeholders, search after typing, group filters, sidebar focus restoration and horizontal season and episode rows. Season 0 is hidden from the public catalog.
- Watch now shows individual source checks and playable matches immediately, with a 15-second deadline. Update Nuvora Server for connected group and version filters.
- Optimized standalone playlist import and episode updates. Discovered guides load in the background and retain retry schedules after an initial network error.
- Added a live playback card, D-pad and swipe channel switching and Back to hide playback controls.

- Fixed Home posters and backdrops on Android. Browsing opens the metadata catalog and lists load more on scroll. Removed the library tab, library filter and login link player. Added a gear icon and renamed standalone access to Offline mode.
- Live TV and group settings follow playlist order. Connected mode needs Nuvora Server migration 31. Offline mode upgrades to SQLite 19. Refresh existing playlists once to capture provider order.

- Added catalog browsing on Android phones, tablets and TV with key-free Cinemeta, Series, watchlists, on-demand indexing and source selection and a Settings menu. TMDB remains optional.
- Added whole-playlist imports with content choices, reversible group visibility and lazy Xtream episodes. Update Nuvora Server for migration 30. Standalone Android upgrades to schema 18 and the device index to schema 3.
- Live TV opens the guide with a playlist sidebar and automatic artwork. Supported imports can discover XMLTV. Current programmes tune fullscreen. Playback controls hide over the picture and statistics identify Dolby Vision when signalled.

- Added Android Discover in both library modes with show and season navigation, movie and episode details, cast, crew, artwork and external trailer links. Added TMDB charts, local recommendations, advanced search, watchlists and named collections. The device upgrades its unified index to version 2. Update Nuvora Server for playlist series identifiers and refresh Discover. No server migration is needed.

- Added Android Unified library with movie and episode matching, version selection, manual corrections and encrypted on-demand metadata and artwork caching. Refresh combines playlists, folders and media servers. Cloud and addon videos can be linked individually. Connected refresh requires the updated Nuvora Server without a migration. Live metadata verification remains open.

- Added Android Media folders for device storage, USB, signed SMB and HTTPS WebDAV. Both libraries support cancellable scans, browsing, playback and on-device resume after rescans. Update Nuvora Server for local, USB and SMB playback in connected mode. No migration is needed.

- Added Android debrid accounts for Real-Debrid, AllDebrid, Premiumize and TorBox. Both libraries support account checks, subscription details, cloud browsing by priority, HTTPS playback and device resume. Connected playback uses existing server reservations. Production account checks remain open.

- Added Nuvora Addons on Android with encrypted HTTPS installations, priority, catalog filtering, metadata, episode and stream selection, subtitles and local resume. Nuvora Dashboard manages required, allowed and blocked hosts. Connected mode requires Nuvora Server migration 29.

- Added personal Jellyfin, Plex and Emby connections on Android, with discovery, library browsing, direct video, server-transcoded HLS and provider resume. Connected playback shares Nuvora Server limits. No migration is needed.

- Added Android live pause and rewind, instant and scheduled recordings, TV guide bookings, storage controls and playback of saved video. Recording requires an authorized HLS channel. Server migration 28 adds an audited Dashboard permission for members. Standalone Android upgrades to SQLite 17.

- Established the Nuvora architecture, contributor workflow and ten-phase roadmap.
- Added the M3U parser, standalone mpv player and SQLite recent-file history.
- Added the Nuvora Server API, PostgreSQL migrations, roles, encrypted playlist addresses and versioned playback state.
- Added the browser player, Nuvora Dashboard, account setup, accessible library filters and cross-client resume.
- Added a PostgreSQL Compose deployment, Android Media3 player and SwiftUI AVPlayer targets.
- Added Nuvora Connect single-use codes and device session management.
- Added offline addon inspection, upgrade tests and a 100,000-channel database benchmark. Refreshing query statistics improved first searches after bulk imports.
- Added dark, light and OLED preferences with audited per-user theme locks, server-side enforcement and automatic restoration on unlock.
- Added the Kotlin HTTPS client, encrypted session storage and an Android contract test against Nuvora Server.
- Connected Android phone and TV screens to pairing, library search, favorites, managed themes and revision-aware playback progress.
- Added streamed Android M3U uploads with permission checks, destination confirmation and cancellation.
- Added audited Dashboard password resets for regular users with administrator verification and device sign-out.
- Added local owner password recovery with hidden terminal prompts, owner session revocation and an audit event.
- Added rotating device sessions, replay revocation, cross-tab coordination and encrypted Android renewal. Existing sessions retain their original expiry.
- Added local ownership transfer with password verification, atomic role changes, session revocation and an audit record.
- Added a server default theme, browser and Android inheritance controls and a confirmed administrator reset for a member’s theme.
- Added Dashboard appearance groups and independent browser and Android device themes. Administrator locks and resets cover all devices.
- Added active member sessions and audited single-device revocation to the Dashboard.
- Added locally generated browser QR pairing with account preview, explicit confirmation and protection against replacing an active session.
- Added a paginated administrator audit log with readable actions, actors, targets and redaction of unknown event data.
- Added audited per-member device limits for login and pairing. Browser and Android show managed limits. Request bodies now require the documented JSON types.
- Added versioned appearance templates with searchable member selection, review and atomic updates in the Dashboard.
- Added administrator copying of account theme preferences with a stale-source check and per-recipient audit events.
- Added server-side account search, status filters, sorting and pagination to the Dashboard.
- Added an administrator overview with process and disk usage, database size, signed-in accounts, devices and library totals.
- Added concurrent playback limits, expiring player reservations and Dashboard activity counts. Connected clients must now use `POST /media/{id}/playback` to obtain stream URLs.
- Added per-device player counts and confirmed remote playback stops for members and administrators without exposing viewing details.
- Added Android phone and TV device lists with active player counts, confirmed remote stops and sign-out of other sessions.
- Fixed Android replay after a completed stream so seeking back requires a fresh playback reservation.
- Added pairing code status and cancellation. The browser hides inactive codes and shows the remaining time.
- Added one-time pairing codes and locally rendered QR links on Android phones and TVs with countdown, replacement and cancellation.
- Added account and server confirmation before manual pairing on Android and the web. Back leaves the code unused.
- Added session names on Android and the web with read-only Dashboard labels. Restored player counts and timestamps in narrow browser device lists.
- Fixed Android HTTP 415 errors when starting and releasing playback. TV startup keeps the keyboard closed and pairing confirmation now receives focus.
- Added an opt-in Android TV hardware test with disposable accounts, generated HTTPS video and session restoration after process restart.
- Added a private Home API with recently saved resume points, favorites and recent imports.
- Added connected Android Home with TV sidebar, phone tabs, search, featured playback and favorites.
- Added playlist runtimes and Android title details with resume, favorites and restart. A failed restart preserves saved progress.
- Added a standalone Android library with local M3U import, encrypted media URLs, search, favorites, themes, history controls and playback resume across restarts.
- Added named playlists to Nuvora Server with versioned controls, staged imports, atomic refresh and shared progress for matching media URLs.
- Added Android playlist management in both modes with encrypted HTTPS refresh links, named file imports, visibility controls and confirmed removal.
- Added playlist-scoped library queries with per-source labels and shared favorites and progress.
- Added Android Xtream Codes connection testing, category and season imports, encrypted refresh credentials and browsing within individual playlists.
- Added per-playlist XMLTV and gzip guide imports on Android and Nuvora Server, with live channel matching, current and next listings and programme details.
- Added live Stalker/MAG category imports and refresh on Android, with encrypted device registration, fresh playback links and server-enforced playback reservations.
- Added a multi-day Android TV guide with D-pad and touch navigation, favorite channels, programme details and selection restoration after live playback. SQLite and Nuvora Server load bounded channel and time windows.
- Added programme title search and channel group filtering to the Android guide in both modes. Search results open the matching channel and time. Server migration 15 and SQLite schema 4 index existing schedules.
- Added per-playlist channel guide corrections on Android and Nuvora Server. Select or enter an XMLTV ID, apply a signed offset, reset to automatic matching or explicitly retain unmatched listings during import.
- Added device-local Android programme reminders, a guide bell for opening or cancelling saved listings and a schedule check before navigation in either library mode.
- Added optional Android background refresh for HTTPS playlists and XMLTV guides, separate intervals, encrypted guide links, manual guide refresh and per-source status.
- Added manual playlist ordering in standalone and connected Android with D-pad and touch controls, conflict detection and focus restoration. Server migration 17 and SQLite schema 6 preserve existing order on upgrade.
- Added personal channel groups in the Android guide with immediate membership updates, rename and removal, filtered programme search and conflict handling. Connected mode uses server migration 18 and standalone mode uses SQLite schema 7.
- Added personal names and numbers for live channels on Android. The guide, library, Home and search show saved labels. Reset restores provider defaults. Connected mode requires server migration 19 and standalone libraries upgrade to SQLite schema 8.
- Added hiding and restoring live channels and provider groups in the Android guide. Home, Library, favorites and searches respect the same choices. Connected mode requires server migration 20. Standalone libraries upgrade to SQLite schema 9.
- Added manual live channel ordering in the Android guide and Live TV. Moves survive playlist refresh and support filtered destinations and conflict detection. Connected mode requires server migration 21. Standalone libraries upgrade to SQLite schema 10.
- Added personal live channel logos from files, direct HTTPS links and provider artwork. Android previews, saves and removes thumbnails in both modes. Connected mode requires server migration 22. Standalone libraries upgrade to SQLite schema 11.
- Added CH +, CH − and Last during Android live playback in both modes. Switching follows guide filters and saved order, releases the previous playback slot and restores guide focus on exit.
- Added an Android mini guide for browsing current and next programmes during live playback. Both library modes support filtered channel selection, paging and Back without reopening the stream. Nuvora Server now supports compact guide reads with `nowNext=true`.
- Added numeric channel selection during Android live playback with remote keys and an on-screen keypad. Standalone and connected lookups use saved personal numbers and respect the current guide filters. Connected mode requires the updated Nuvora Server.
- Added Recent channels to Android Home and Library in both modes. Search or clear live history without losing favorites or resume points. Connected visits follow the signed-in account.
- Added an Info overlay for live TV on Android. Both modes show current and upcoming programmes and broadcast progress. Nuvora Server can return listings for one visible channel. No migration is needed.
- Android now refreshes the open TV guide while preserving the selected channel, time and filters. It reports missing stations and rechecks visibility before playback.
- Split Android TV hardware checks into selectable suites. Run `npm run test:tv` to list them or `npm run test:tv -- all` for a full regression.
- Added XMLTV programme artwork to Android guide details in both modes. Refresh existing guides to import images. Connected artwork uses server migration 24 and standalone libraries upgrade to SQLite schema 13.
- Added Xtream catch-up to the Android guide in both modes. Refresh live playlists to see eligible broadcasts. Replay rechecks expiry and playback limits. Connected libraries require server migration 25.
- Added Xtream radio browsing and refresh in both Android modes. The station player supports pause and retry. Refresh existing Xtream live playlists to recognize marked stations.
- Fixed Android timeouts publishing large playlists, discarded interrupted uploads and reduced unchanged media writes during refresh. Added an Xtream catalog benchmark and a focused Shield playback check.
- Added reviewed sign-out of other devices to connected Android. Nuvora Server rejects stale reviews. Signing out releases playback slots and invalidates unused pairing codes.
- Fixed Android holding a playback slot when switching away during startup. Added a focused Shield check for movie resume and remote sign-out while stopped or playing live TV.
- Added audio track and subtitle selection to the Android video player in both library modes. Choices follow the open video through pause and resume.
- Added Android playback defaults for audio and subtitle languages, forced subtitles and subtitles off. Each account and the local library keep separate choices on this device.
- Added Android subtitle size and style presets with a preview, Android caption defaults and reset for each library on the device.
- Android now opens movies and episodes with a user-selected UTF-8 SRT or WebVTT file. The file stays on the device for the current viewing.
- Added playback speed controls from 0.25× to 2× for Android movies and episodes. The open video retains its speed through pause and resume in both modes.
- Android now saves separate rewind and fast-forward intervals for movies and episodes. Connected playback resumes from the position selected while paused.
- Documented 14 [Android session goals](docs/goals.md) with reusable commands and verification steps.
- Added Android double-tap seeking with saved intervals for movies and episodes.
- Added Android audio and subtitle delays, aspect ratios, crop and zoom with per-library or account preferences and reset. Added chapter navigation and live playback, codec, network and buffer statistics.
- Added episode ordering, playback selection checks and shared watched status to Nuvora Server.
- Added previous and next episodes, cancellable autoplay with a saved delay, intro and credit skips, and watched status for Android movies and episodes. Refresh existing Xtream seasons to enable navigation. Connected Android requires server migration 26.
- Added two-channel multiview, a quick channel list, picture-in-picture on supported phones and tablets, and optional background audio for live TV and radio on Android. Live playback now offers buffer presets, automatic retry and a user-selected backup channel.
- Nuvora Server migration 27 enforces declared provider capacity across active sessions within an account. Refresh Xtream playlists or reimport [tagged lists](docs/providers.md#provider-connections) to apply the limits.
- Added Android display matching, video decoder preferences, decoder initialization fallback and audio passthrough controls. Playback statistics now show active output, advertised HDR formats and startup time. Movies and episodes need less buffered media to start.
