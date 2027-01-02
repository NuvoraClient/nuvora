<h1 align="center"><img src="apps/web/public/nuvora.svg" width="38" alt=""> Nuvora</h1>
<p align="center"><strong>Your entertainment. Your universe.</strong></p>
<p align="center">
  <a href="#features">Features</a> ·
  <a href="#showcase">Screenshots</a> ·
  <a href="#start-watching">Get started</a> ·
  <a href="docs/deployment.md">Self-host</a> ·
  <a href="docs/beta-4.md">Beta guide</a>
</p>

Watch live TV, movies and series from your own sources on Android. Use Nuvora on a single device or self-host Nuvora Server to share access with your family.

![Nuvora Home on Android TV with a series logo, mountain backdrop and poster row](docs/images/android-home.png)

## Features

- **Discover movies and series.** Browse by genre or year without an API key. Save titles to My list and pick up unfinished movies and episodes from Continue watching.
- **Play in one step.** Start or resume from your highest-priority playable source. Choose **Sources** to compare versions, resolution, HDR and audio tracks yourself.
- **Build your TV guide.** Connect M3U, Xtream Codes or Stalker, load XMLTV listings and organize channels into favorites and groups. Follow two channels at once with Multiview.
- **Control playback.** Play HLS, MPEG-TS and DASH, switch audio and subtitles, and adjust movie speed. Use timeshift or schedule recordings on supported channels.
- **Make it yours.** Rearrange Home rows, create themes and map remote buttons. Use Offline mode to keep your setup on one device without a server account.
- **Share with family.** Assign connections once in the Dashboard. Give each profile its own PIN, preferences, watch history and synced progress.
- **[Watch together](docs/watch-party.md).** Start a private party for up to eight Android viewers on one Nuvora Server. Join by code, choose your own copy and follow the host’s playback. Available in the development builds.

## Showcase

| Android TV profiles | Episode details |
| --- | --- |
| [![Profile portraits and PIN status](docs/images/android-tv-profiles.png)](docs/images/android-tv-profiles.png) | [![Season and episode navigation](docs/images/android-episode.png)](docs/images/android-episode.png) |
| **Live TV guide** | **Movie and episode sources** |
| [![Channel grid with the current programme and upcoming listings](docs/images/android-tv-guide.png)](docs/images/android-tv-guide.png) | [![Jellyfin and Xtream results with video and audio details](docs/images/android-sources.png)](docs/images/android-sources.png) |
| **Android TV settings** | **Family Dashboard** |
| [![Settings categories with Appearance focused](docs/images/android-tv-settings.png)](docs/images/android-tv-settings.png) | [![Dashboard showing logins and profile access](docs/images/dashboard-users.png)](docs/images/dashboard-users.png) |

Select a screenshot to enlarge it. See [Home on a phone](docs/images/android-home-phone.png), [movie details](docs/images/android-phone-title.png), [tablet browsing](docs/images/android-grid-tablet.png) and the [mobile Dashboard](docs/images/first-source-mobile.png). These screens use sample data and artwork. Nuvora includes no channels or movies.

[Compare beta 3 and beta 4](docs/beta-4.md#what-changed-since-beta-3) side by side. [Android beta 4](docs/releases/android.md) adds [long-press actions](docs/images/android-title-actions.png), [automatic source preferences](docs/images/android-source-settings.png) and four opt-in [Android TV channels](docs/images/android-tv-channels.png). Continue watching and Next up open details so you can choose when to play.

**[Download Nuvora](https://github.com/NuvoraClient/nuvora/releases)** for the signed Android APK, server setup files and checksums. Use the [beta 4 installation guide](docs/beta-4.md) for the separate Android and Server downloads, verification and upgrades from beta 3. This English-language beta targets NVIDIA SHIELD. Phone and tablet support is experimental.

## Start watching

- **On one Android device**, choose **Offline mode**. Browse the catalog, then add a media server, addon or folder in **Settings → Sources**. Add IPTV in **Settings → Live TV → Playlists**. Online content requires a network.
- **For a family**, [start the server](docs/deployment.md) and create the administrator in a browser. Use [Connections](docs/family.md#first-connection) to assign a provider to your first profile. Enter the server address on Android and choose **Use a password** or pair from **Devices** in the browser.

The catalog shows titles even when no source has them. Select a movie or episode to check availability. If no match is found, people with Manage sources access can open source settings directly.

## Family profiles and managed services

For a connected library, [upgrade Server first](docs/beta-4.md#upgrade-from-beta-3). Watch parties require the beta 6 server and beta 5 Android client. See [Family setup](docs/family.md) for user grants, PINs, server connections, proxy coverage and the searchable Android settings page. Use **Dashboard → Profiles** for support and **Dashboard → Connections** to assign a provider. On Android use **Settings → Profiles** to switch, **Settings → Live TV → Playlists** for imports and **Settings → Sources → Server connections** for managed services.

For Jellyfin or Emby, enter the server address, username and password. Nuvora saves an encrypted access token and discards the password after sign-in. Plex uses a link code and server picker. Existing tokens are available under **Advanced**. For [managed downloads](docs/providers.md#managed-downloads) choose Real-Debrid, AllDebrid, Premiumize, TorBox or a custom feed.

On connected Android devices, **Settings → Metadata → Server metadata** controls assigned TMDB, TheTVDB, licensed IMDb gateway, OMDb and Fanart.tv services. In Offline mode, open **Metadata providers** for [device lookups](docs/providers.md#android-video-metadata).

## Release builds

The [Server beta 6 candidate](docs/releases/server.md) includes the Dashboard and web in one image. The [Android beta 5 candidate](docs/releases/android.md) uses build 6 for phones, tablets and TV. They can ship separately. [Server beta 5](https://github.com/NuvoraClient/nuvora/releases/tag/server-v0.2.0-beta.5) and [Android beta 4](https://github.com/NuvoraClient/nuvora/releases/tag/android-v0.2.0-beta.4) remain available. Returning to an earlier server requires an [offline schema rollback](docs/rust-migration.md#rollout-and-rollback).

Install the first updater APK manually over beta 3. Then use **Settings → System → Updates** for compatible releases. Administrators can [review device versions and send reminders](docs/family.md#client-updates). Self-hosted servers never check for releases. Operators [deploy the image manually](docs/deployment.md#backups-and-upgrades).

Maintainers can choose **server**, **android** or **combined** in **Actions → Release**. Review the [setup, signing and publication steps](docs/release.md) before dispatch.

## Local development

For local development on Linux, install Rust 1.101.0 with rustfmt and Clippy, a C toolchain, pkg-config, OpenSSL development headers, Node.js 24.12 or newer within 24.x, npm and Docker or Podman. The server uses PostgreSQL 18. Node builds the Dashboard and runs development tools. The deployed server needs neither Node nor Java.

For the [persistent local library and SHIELD](docs/local-library.md) with Docker Engine and a systemd user session, run one command from the repository root.

```sh
npm run server
```

On the SHIELD, use the PC’s LAN address printed by the command. On the PC, open [http://127.0.0.1:18787](http://127.0.0.1:18787). The server runs in the background and keeps your accounts, connections, keys and PostgreSQL data. Repeat the command after reboot. Use `npm test` for live checks on the configured workstation. `npm run dev:rust` uses the same persistent launcher.

Once the library is configured, plain `npm run dev` also reconnects to it. On other machines or with a separate `NUVORA_RUST_HOME`, [foreground development](docs/rust-migration.md#development) uses its own volume and defaults to port 8787. A fresh checkout runs `npm ci` automatically. For a previous embedded installation, [transfer a stopped copy](docs/rust-migration.md#rehearsing-pglite-transfer) into a new local home before first use.

Source is available under the [MIT license](LICENSE). See [third-party notices](docs/third-party.md), [contributing](CONTRIBUTING.md) and [security](SECURITY.md). Project references include the [specification](PROJECT_SPEC.md), [architecture](ARCHITECTURE.md), [roadmap](ROADMAP.md) and [current status](PROGRESS.md).

Run `npm run check` for Biome, type checking, Rust formatting and Clippy, release builds and tests. Set `CONTAINER_ENGINE=podman` for test commands on Podman. The [Rust migration guide](docs/rust-migration.md) covers the paired beta 4 comparison, signed SMB and performance checks. Run `npm run bench` for the standalone TypeScript M3U parser. Use `npm run bench:xtream -- --small` with the [Android toolchain](docs/platforms.md) to exercise both Android modes. See the [full catalog benchmark](docs/performance.md#android-xtream-catalogs) for dataset sizes.

[Choose the Android test device](docs/platforms.md#choosing-an-android-test-device) for the change. Use Android Studio for mobile layouts and repeatable TV checks. Use the NVIDIA SHIELD for TV playback, remote controls, performance and hardware output. Always sign in with the [existing Rust server accounts](docs/local-library.md#accounts-and-private-data) for connected device checks. For a [watch party with real sources](docs/watch-party.md#verification-before-release), use the SHIELD and a phone emulator with separate profiles.

The automated suites use disposable servers and generated media. Run `npm run test:android:party` on two emulators for synchronization and `npm run test:tv -- family` on a test TV for [profile switching, revocation and Direct playback](docs/family.md#rehearse-family-setup).

## Android first

Active development targets Android phones, tablets and TV alongside Nuvora Server and the Dashboard. Other playback clients are on hold.

See [Android session goals](docs/goals.md) for 14 numbered goals, copyable `/goal` commands and verification steps.

On TV the sidebar expands over the page and collapses to icons when you enter a shelf. In two-pane Settings, press Right to enter the selected category and Left to return to it. Right again restores its last focused setting. On phones, use the bottom tabs, or swipe across them if you added more destinations.

### Performance and support

Server updates enable [shared video catalogs](docs/catalog-performance.md#automatic-library-upgrades) automatically. On the first start of a new server version, Nuvora refreshes each assigned server-managed library in the background, including libraries with scheduled refresh turned off. Normal restarts resume unfinished work. Check **Overview → Library upgrade**. When moving an older managed library to shared storage, Nuvora fetches and validates a fresh copy, switches catalogs and deletes old rows in the background. Reserve space for both copies and database logs. Favorites, progress, settings and active streams are protected. Untouched titles can receive new IDs, so you may need to redo device-only manual matches.

A new large catalog becomes available for browsing, exact movie and episode checks and playback as soon as the server verifies it. Broad searches may show **Search indexing** until the remaining indexes finish. The matching Android client retries automatically and can send just the changed blocks when replacing eligible personal M3U playlists. Check the Dashboard for pending catalogs, indexing time and upload bytes avoided.

See the [library import and source picker measurements](docs/catalog-performance.md) for PostgreSQL CPU, memory, lookup times and refresh behavior. Use [`npm run test:picker`](docs/local-library.md#source-picker-checks) for the saved library. The synthetic benchmarks run separately.

Open **Settings → System → Performance profile**. Automatic adapts the catalog cache to the device. Low memory reduces artwork memory and concurrent work. Balanced requests 16 MiB and High performance requests 32 MiB for decoded artwork. Hardware limits still apply. The selected profile syncs in connected mode.

**Settings → System → About Nuvora** shows version, licenses, release links and playback counters. **Export** writes the displayed diagnostic summary to a file you select. A TV without a document picker can still display the summary. Buffering events include startup and seeks. Review the file before sharing it.

### Standalone Android

Choose **Offline mode** while signed out. Your settings and sources stay on this device without a Nuvora Server account. The online catalog, artwork and remote streams still require a network connection. To add your own sources, open **Settings → Live TV → Playlists**. Use **Settings → Live TV → Playlists → Import M3U** for the older quick import into **Imported files**. Select an authorized UTF-8 M3U or M3U8 channel list up to 512 MiB with absolute HTTPS media URLs.

### Discover on Android

**Home**, **Movies**, **Series** and **Search** use [Cinemeta](docs/providers.md#android-discovery) by default. On first entry a circle covers the page until the first cards and header are ready. Slow artwork can hold that screen for up to two seconds. Nearby rows keep loading in the background.

Move focus or hover over a poster to preview its landscape, title and synopsis together. The previous preview stays visible briefly while the new one loads. If an image is slow, the fallback stays put until you revisit the title. Turn off **Clear logos** under Appearance → Advanced options to always use text. On TV, the [sidebar](docs/images/android-sidebar.png) highlights the whole row while the icons stay put. On a [phone](docs/images/android-home-phone.png), tap a poster to open details.

Open **Filters** beside Movies or Series to choose a catalog, browse by genre or year, sort each batch or reset your choices. On phones, tap the sliders icon. On TV, press Up from the first row to reach Filters and Down to return. Search updates shortly after you stop typing. Press Down from the query or Clear button to enter results and Up from the first row to edit your query. Scroll to load more. Recently viewed pages stay in memory for up to 15 minutes. Use the heart on a movie page or hold a poster and choose **Add to My list**. Connected profiles sync saved titles. Offline profiles keep separate lists.

**Continue watching** appears above the other Home rows for partially watched movies and episodes. Episode cards use the matching episode still when available, with a landscape backdrop as a fallback. Each card shows the time left and a progress bar when the runtime is known. Focusing a card loads the title artwork and synopsis in the hero. Movie progress also appears along the bottom of catalog posters and above the playback buttons on movie pages. Finished movies leave Continue watching. A check beside a title indicates it is watched. Progress bars appear only for partially watched videos. To hide bars, turn off **Settings → Themes and styling → Advanced options → Progress bars**. Open a card to review details. Choose **Resume** or **Sources** on a movie page. On a series page the saved episode is selected. For each matched movie or series, Home shows one card. Switching sources keeps your position for that movie or episode. Finishing an episode brings back the most recently played unfinished episode, if any. Older entries without an unambiguous catalog match open the original library details.

Hold **Select** on a poster or press and hold on a touchscreen to open [title actions](docs/images/android-title-actions.png). Choose **View details**, **Play** or **Resume**, **Choose source**, **My list** or **Collections**. A series uses the highlighted or saved episode when available. Choose episode or season status to change watched markers. Marking watched clears the saved position.

On a series page, select an episode to play or resume it on [TV](docs/images/android-episode.png) or [phone](docs/images/android-episode-phone.png). Up moves to the selected season and Down returns to the episodes. The catalog skips season 0. Hold an episode to open [episode actions](docs/images/android-episode-actions.png). **Play** or **Resume**, **Choose source** and watched status apply to that episode. **My list** and **Collections** apply to the series. **Season watched status** asks for confirmation. **Hide from Continue watching** appears for the episode with saved progress on Home.

In [Watchlist and Collections](docs/images/android-watchlist.png), select a saved catalog title to open its full page, even if this device has yet to find a local copy. Back returns to the updated list. Hold an indexed edition to choose a source. For playlist items, watched status and resume actions appear when Nuvora confirms that the original item is still available.

Use **Hide from Continue watching** to keep progress and remove just that checkpoint from Home. Hold the poster and choose **Show in Continue watching** to undo. Playing again and saving progress also brings it back. These choices sync with a connected profile on Server beta 4. Earlier servers keep them on this device until the first compatible sync. Offline profiles remain separate.

**Next up** shows the next unwatched episode after a completed catalog episode, including across seasons. It skips specials and waits for known release dates. An episode already in progress stays in Continue watching. Select a card to open the series page with that episode selected. Browsing these rows never starts playback. Automatic advancement during playback is a separate setting.

On Android TV 8 or newer, open **Settings → Home & navigation → [Android TV channels](docs/family.md#android-tv-home-screen)**. Add Continue watching, Next up, Combined or Watchlist separately. Everyone using this TV can see titles and artwork. Nuvora asks for the profile PIN before opening a protected card.

On [TV](docs/images/android-grid-tv.png) and [wide tablets](docs/images/android-grid-tablet.png), Movies, Series and Search show six posters per row. On [phones](docs/images/android-grid-phone.png), the grid adapts to the space and text size. Search shows the first results while slower sources are still responding. In **Media**, open **Media options** (•••) for account and library tools.

On TV, moving up or down between Home rows brings the row heading into view. Use Left and Right to switch tabs. Moving vertically back to the row restores its selection. Focus or hover over an icon to see its action.

Open **Settings → Playback → [Automatic source selection](docs/images/android-source-settings.png)** to choose how Play and Resume work. **Provider first** is the default. It prefers your highest-ranked provider and compares versions from that provider. **Best match** compares versions across providers, using provider order to break ties. **Always ask** opens the manual picker.

**Include Remux** starts off. Remux files can use considerably more bandwidth. You can still select them manually. To include them in automatic playback, turn the setting on, then open **Release type priority** to move Remux, Blu-ray, WEB-DL, WEBRip and other releases earlier or later. Turning Remux off hides it from the editor and keeps its saved position. Detection depends on release labels and filenames. Use the file size limit if bandwidth is a concern.

Android compares resolution, release type, dynamic range, audio language and video codec in that order. Release type starts with no preference. With Auto resolution, Android prefers higher resolutions when you use Best match or set a custom release order. Provider first keeps the provider’s original order when no preferences are set. Choose a maximum resolution or file size to exclude unknown and over-limit versions from automatic playback. Manual selection still offers all authorized versions. File size uses decimal GB. The language preference ranks sources. Playback track selection stays in **Playback defaults**.

The default wait is three seconds from your selection. Choose **First match** or 1, 3, 5, 10 or 15 seconds. An exact top-provider match in Provider first can start immediately. If checks finish sooner, Android uses the best eligible result then. If no source has arrived, it keeps checking. With a time limit and a maximum size or resolution, the first late reply opens manual selection if there is no eligible match. **First match** keeps waiting for an eligible source. Once playback starts, a late reply cannot replace it.

**Profile** syncs with Server beta 4. Release and subtitle priorities and the Remux switch require sync version 6 on the updated server. **This device** overrides only the fields you change, including provider order. Choose **Use profile** on a field to clear its override. Switch back to **Profile** to disable all local overrides. Administrator locks take precedence. Earlier servers keep new preferences locally until compatible sync is available.

Choosing a source or closing the picker cancels the remaining lookups. An episode import already accepted by Nuvora Server may finish. When only new, unplayed episodes arrive, Home keeps your focus and shows the additions on its next refresh.

Choose **Sources** on the title page or **Show sources** during the check to take over. Hold an episode for **Show sources** or use **More actions** for episode and season controls. During playback, open **Playback options → Show sources** to stop and compare versions. If playback fails, choose **Retry** to run the checks again or **Choose another source** to pick manually.

Use **All** or switch to a playlist, media server, debrid or folder tab. Addon tabs appear when an enabled addon supports video streams for that title or supplies links directly. Subtitle-only addons stay in **Tracks → Subtitles**. **Refresh** starts a fresh count on the selected tab. It counts confirmed matches as they arrive. An **Incomplete** count means some checks failed or timed out. Choose **Retry** to check again. Debrid searches files already in your linked cloud. Install a separate authorized streaming addon for additional direct HTTPS sources. You can play a match while the other checks continue. Press Down from a source tab to reach the first result. As providers respond, the list stays at the top until you enter it and then keeps your focused source selected. By default the picker follows saved playlist and addon order, then Dashboard order for other assignments. Use **Reorder sources** in Automatic source selection or the picker header to move providers up or down. Save uses your selected profile or device scope. Reset restores the inherited order. Offline mode keeps its own choices on this device. Each provider keeps its own stream order. Background Home updates wait while you browse sources. Press Back to return to the episode you selected. The picker shows results as each provider responds. The first round has a 45-second deadline, including setup and queued requests. After that, two workers take turns across playlists until every remaining edition has been checked. Each check gets its own 45 seconds. Closing the picker cancels its outstanding requests. One unavailable provider does not hide matches from others. Update Nuvora Server for connected playlist lookups and filtered guide groups. If no version matches, check the year or provider ID in **Settings → Playback sources**. Catalog listings and artwork do not grant playback rights.

Use **Settings → Playback sources → Refresh** before searching newly added sources manually. Open a saved playlist in **Settings → Live TV → Playlists** to manage its groups.

- **Advanced search** combines up to 12 whole words with type, source, year, minimum resolution and sort order. Tap a filter or press Select to cycle through its options. Words can match the title, source label or cached title, credits and genres. Year and resolution use the indexed source information. Unknown values do not pass an explicit filter. The details page shows all matching versions, including alternatives outside the filters.
- On a title, choose **Add to watchlist** or **Add to collection**. You can create, rename and delete collections from **Collections**. Deleting a collection keeps your videos. A saved title without a playable version stays on the list. Add the source back and refresh to restore the same match.
- **Recommended for you** finds other episodes of saved shows and related titles based on shared metadata or release year. Save some titles first. Suggestions are generated locally. Connected accounts sync lists and collections.

For weekly trending and popular movies and shows, configure a [TMDB read access token](docs/providers.md#android-discovery) under **Metadata providers**. Open a chart to fetch it. You can save a chart entry even without a matching source. Open **Look up metadata** on a matched movie, show, season or episode for available artwork, synopsis, credits and trailers. **Watch trailer on YouTube** opens an external app or browser. No token is required to browse and play your own indexed media.

### Choose a version on Android

The Android and Rust builds in this checkout look up movie and episode versions by provider ID, title, year and episode number. With an older server Android uses the earlier lookup. Allow for the [one-time PostgreSQL upgrade](docs/catalog-performance.md#deployment) when installing the current server. A full library rebuild on the phone or TV is unnecessary.

When you choose **Sources**, the picker checks indexed versions of the selected movie or episode. Matching playlist results appear under the playlist name. Playlist cards show the group. Media servers can show the library, runtime and file size. Check routing modes in connection settings. A Direct media server can return multiple versions with separate resolution, track details and file size. Select the version you want to play.

From **Home**, open **Settings**, then **Playback sources → Refresh**. Connected accounts need the current Nuvora Server. Refresh reads your enabled movie and episode playlists, scanned media folders and available media server libraries. For cloud files and addon videos, open the individual selection and choose **Link for playback**. Refresh again after changing a playlist, folder scan or server library.

For episodes, Android shows authorized cached results first and automatically searches the remaining Xtream versions. While the picker stays open, you can browse or play any result. After the first round, **Checking…** shows how many versions remain for the current tab. **All** counts versions across playlists.

Focus a connection on TV or tap its tab to see why it has no results. A completed search with no matches is normal. If the connection timed out or was unavailable, use **Refresh** to try again. On Android 8 and later, hovering over an empty tab also shows its status.

On wide screens the source picker puts file details and track information side by side. Up and Down move one row at a time. In long lists, Channel Up and Down or Page Up and Down move by a screen. Long descriptions wrap to show all lines.

The **Video** and **Audio** lines use metadata from Jellyfin, Emby, Plex and Xtream Codes. They can show resolution, codec, dynamic range, frame rate, audio channels and language. These describe the source file. Transcoding can change what plays. You can pick a source while its details load. The picker retains results while you switch tabs. Playlist titles can supply explicit codec and resolution tags, including on plain M3U entries. Nuvora leaves missing fields blank and never opens a video to identify tracks.

- Open a title to compare versions. **Play automatically** prefers the highest known resolution. Select the resolution preference to switch to lower quality, or choose **Play** beside a specific source. If playback fails, choose another version. Each source keeps its own resume rules.
- Choose **Correct match** on a version to assign a provider ID or group copies with the same label, such as `custom:holiday`. **Keep separate** splits one version out. **Reset** on this screen restores automatic matching. **Remove this link** unpins an addon or cloud selection without deleting the original.
- To fetch descriptions and pictures, open **Metadata providers** and supply [authorized credentials](docs/providers.md#android-video-metadata). Open a matched title and choose **Look up metadata**. **Refresh metadata** updates that title. The library works without metadata keys.

The index and cached details stay on the device. Connected accounts sync corrections for matching sources and portable provider preferences. A correction survives refresh while the source retains its identity. Changing a match leaves playback progress with the original item.

### Watch media folders on Android

From **Home**, open **Settings**, then **Media folders**. Choose a folder you have permission to read. In connected mode update Nuvora Server first. The Dashboard playback limit applies to these files too.

- **Device or USB folder** opens the Android folder picker. Select a folder and grant access. If the root of a drive is unavailable, try a subfolder. Android must expose the drive through a document provider.
- **SMB share** accepts a folder address such as `smb://nas.example/Films/Family` and a username and password. You can use `DOMAIN\user`. Connect only on a trusted network to a server that supports signing.
- **WebDAV** accepts a direct HTTP or HTTPS collection such as `https://files.example/dav/Films/`. Enter your username and password or leave both blank for public access. Choose **Connect and scan**.

Select **Browse files**, then a folder or file. Choose **Play now**, **Resume** or **Play from beginning**. Back returns to the selected file. The index and resume points stay on this device, separately for each library.

Use **Scan again** after changing the files. Back or Cancel stops a scan. If the drive or share disconnects, reconnect it and retry. A failed scan leaves the previous list available. If Android revokes access, select the same folder again. Use **Update sign-in** for a changed password. **Remove** forgets this folder and its resume points in the current library and leaves the original files intact.

See [supported files and connection limits](docs/providers.md#android-media-folders) and [shared-device precautions](SECURITY.md#media-folders).

### Watch debrid cloud files on Android

From **Home**, open **Settings**, then **Debrid accounts → Link account**. Use only your own accounts and files you have permission to play.

- For **Real-Debrid**, visit [real-debrid.com/device](https://real-debrid.com/device) on another device. Enter the displayed code, approve access and choose **Check approval** on Android. If the code expires, go back and start again.
- For **AllDebrid**, **Premiumize** and **TorBox**, enter your personal API key from the provider’s account settings. Android masks the key and checks the account before saving it. Keep the key private.

Open a linked account to review the plan and expiry, **Test connection** or **Browse cloud**. Choose a folder, a file, then **Play now**. On a return visit choose **Resume** or **Play from beginning**. If a link expires, go back and play the file again to request a fresh link. If access is denied, check your subscription and link the same account again to replace its credentials.

**Browse all** previews each enabled account in priority order. Use **Move up**, **Move down** or **Disable** on an account to change these results. **Remove** forgets its credentials and resume positions on this device. Other accounts, provider files and subscriptions stay intact.

Each library can link up to 12 accounts. Connected playback uses the same server limit as personal media servers. See [supported libraries](docs/providers.md#android-debrid-services) and [shared-device precautions](SECURITY.md#debrid-accounts).

### Use Nuvora Addons on Android

From **Home**, open **Settings → Sources → Nuvora Addons**.

1. Choose **Add from URL** and enter a trusted HTTP or HTTPS link ending in `/manifest.json`. If the addon requires configuration, configure it with its publisher first. Treat the resulting link as a password.
2. Select **Review addon**, check the host, version and capabilities, then **Choose what to import** and **Install**. You can paste a `stremio://` manifest link or open the publisher configuration page in a browser. Open an addon with a catalog and choose a collection. Fill in any required fields marked with an asterisk. Resource-only addons contribute to compatible titles in other catalogs.
3. Choose a title, then an episode or **Find sources**. Review the provider and media host. If offered, choose **Addon subtitles** before selecting a stream. Choose **Player defaults** to use the normal track settings. If a link expires, go back and refresh the source list.
4. To change priority, open an addon and choose **Move up** or **Move down**. Earlier enabled addons supply metadata and stream choices first. Use **Check for updates** to refresh the manifest or **Change configuration URL** for the same addon and host. You can disable or remove personal installations. **Clear addon progress** clears this library’s addon resume positions on this device.

In **Settings → Metadata → Title metadata provider**, choose Automatic, Cinemeta, one enabled metadata addon or one assigned metadata service. Connected devices share this choice through the active profile. Automatic combines providers. Cinemeta supplies missing episode lists for IMDb titles. Custom catalog IDs stay with the original publisher when a provider is pinned.

Home shows compatible catalogs including TV and custom collections. In **Settings → Sources → Server connections**, open an assigned addon and select **Browse catalogs** to see all enabled feeds. Global Search sends your query only to enabled movie and series search catalogs. TV and custom collections stay available in their own browsers. Turn either off per addon in **Choose what to import**. Movies and Series include a catalog picker with filters. During playback, audio, subtitles and video each scroll independently on wide screens. For movies and episodes with a known video ID, **Video, audio and subtitles → Subtitles** groups built-in tracks and enabled addon results by language. Open a language to compare releases without restarting the video.

In **Live TV**, open **All groups** (or the current group) and scroll to **Addon playlists**. Choose the addon name. Channels come from enabled TV catalogs and the optional M3U URL you enter during setup. For paginated catalogs use **More channels** or **Previous channels** in the playlist picker. Schedules load for visible channels from compatible guide catalogs. Select an airing to tune the live channel.

To share a configured manifest, use **Dashboard → Connections → Add connection → Stremio addon**. Select **Review addon features** to set allowed resources and catalogs. Choose specific profiles or **All current and future profiles**. Each profile can hide its copy. See [family setup](docs/family.md), [provider requirements](docs/providers.md#android-addon-compatibility) and [privacy](SECURITY.md#nuvora-addons).

### Watch a media server on Android

From **Home**, open **Settings** and choose **Media servers**. Use a personal account that can access the movies or shows you want to watch.

- **Jellyfin or Emby** — Enter the HTTP or HTTPS origin, username and password. **Find nearby servers** offers local suggestions. Check the hostname and port before signing in. Replace the suggestion with your trusted HTTPS address if needed.
- **Plex** — Choose **Link with Plex**, enter the displayed code at [plex.tv/link](https://plex.tv/link) and then choose **Check for Plex servers**. Select a trusted secure connection. For manual sign-in, supply the HTTPS origin, a connection name and your own server access token.

Choose a library, then a movie or episode. **Direct play** opens the original video. Use **Transcode on server** if your device cannot decode it and your server allows transcoding. Both use the server’s resume point. To restart, choose **Play from beginning** or **Transcode from beginning**. Back returns to the current page. Use **Refresh** to pick up changes from another device.

Hold a movie or episode and select **Choose source** to see the current editions, then choose direct play or transcoding. Personal connections also support **My list** and **Collections**. The media server controls its own progress and watched flags. In a playlist series row, **Choose episode** loads episodes from the selected playlist.

Select a saved connection to browse again or remove it from this device. Removing it keeps the server library and history intact. Revoke the session at the provider to invalidate its token. Connections are separate for each Nuvora account and Offline mode. Connected playback needs the updated Nuvora Server and counts against its playback limit. See [supported configurations and limits](docs/providers.md#android-media-servers).

### Manage playlists on Android

This page lists imported playlists and assigned M3U, Xtream and Stalker playlists. Manage connected media servers, downloads and network shares in **Settings → Sources → Server connections**. Reordering playlists leaves those libraries in place.

From Home open **Settings → Live TV → Playlists**. Choose **Add file** or **Add M3U URL**, enter a display name and select an authorized file or direct HTTP or HTTPS playlist URL. Links that redirect require the final address. Android saves the refresh URL encrypted on this device. Connected imports upload the playlist contents, including media links, to the displayed server. Members need import permission.

Choose **Channels**, **Movies**, **Series** and **Radio** before import. Unchecked types are skipped. A single named playlist holds all included groups. Open **Manage groups** and switch content type to choose which groups appear. Turning off a group hides those entries immediately, including from the guide. Turn it back on without refreshing. A stream shared with another enabled group remains accessible. **All groups** includes new groups after refresh. A custom selection keeps new groups off until you enable them.

Live TV and Manage groups follow the first appearance of each group in an M3U file or the provider’s category order. Update Nuvora Server through migration 31 for connected accounts. Refresh older playlists once to store the original order, especially for Xtream and portal imports.

Select a playlist to rename it, disable or enable it, refresh a saved URL, replace its contents from a file or URL, or remove it. On another device use **Replace from URL** to supply the address again. Unsupported entries are skipped, so a replacement keeps only the accepted entries. Matching media URLs share favorites and progress. Removing a title from its final playlist deletes that data. Use **Disable** to hide titles temporarily.

Choose **Browse titles** on an enabled live playlist to open the guide scoped to that playlist. The guide shows the selected channel’s position and the filtered total. Radio-only playlists and playlists imported without channels open their titles instead.

### Reorder playlists

Open **Playlists** with 2–10,000 sources. Choose **Reorder** (the arrows on a phone), then select a playlist. You can also choose **Move playlist** from a playlist’s menu.

- On TV, use Up and Down to move the highlighted row. Press OK to place it.
- On a touchscreen, tap the desired position. Scroll to reach more positions.
- Repeat as needed, then choose **Save order**. Cancel or Back discards the draft.

New playlists appear first. Reordering includes disabled playlists and **Imported files**. It preserves favorites, progress, guide assignments, refresh schedules and which source supplies shared titles. Standalone order stays on this device. Connected order follows your account and requires Nuvora Server migration 17 and import permission. If the list changes elsewhere, review the new order and try again.

### Schedule playlist and guide updates

In **Playlists**, select an enabled source and choose **Automatic playlist refresh** or **Automatic guide refresh**. In Android **Server connections**, open an indexed connection and choose **Refresh schedule**. You can edit your own connections with import permission. Ask an administrator to change a shared schedule.

Turn on **Automatic refresh** and open the [visual schedule builder](docs/images/cron-editor.png). New calendar rules start at 03:00 local time. Set the time zone and choose **Minutes**, **Hours**, **Day of month**, **Month** or **Weekday**. Each field offers **Any**, **One value**, **Pick several** and **Range or step**. The summary and next three runs show what you have chosen. Turn off **Automatic refresh** for manual updates only.

To run every 20 minutes during working hours on weekdays, follow these steps.

1. Open **Minutes → Range or step**. Leave **From** at 00 and **Through** at 59. Set **Step** to **Every 20**.
2. In **Hours → Range or step**, choose 07 through 18. Keep **Every value** to include each hour.
3. In **Weekday**, select **Weekdays**. Leave the two other fields at **Any**. Check the preview before saving. The first run each weekday is at 07:00 and the last is at 18:40.

Use [**Add rule**](docs/images/refresh-editor.png) to pair different times with different days. For example, use one rule for 16:15 on weekdays and another for 09:30 on weekends. Within a rule, every selected minute runs in every selected hour. When two rules match the same minute, the job runs once.

An existing interval still counts from the last successful run. **Build a calendar schedule** lets you replace it when you save. For example, a step of 35 minutes starts on the hour and runs again 35 minutes later. A saved 35-minute interval continues across the hour. Cancel to keep the old schedule.

The builder generates the cron expression for you. To edit it directly, select the expression beneath the fields. The expression always uses a 24-hour clock.

| Example | When it runs |
| --- | --- |
| `*/10 7-21 * * MON-FRI` | Every ten minutes from 07:00 through 21:50 on weekdays |
| `0 8,18 * * SAT,SUN` | At 08:00 and 18:00 on weekends |
| `30 4 1,15 * *` | At 04:30 on the first and fifteenth of every month |
| `@monthly` | At midnight on the first day of each month |

The fields are minute, hour, day of month, month and weekday. Use `*` for every value, commas for lists, a hyphen for a range and `/` for a step. If you specify both a day of the month and a weekday, either can trigger a run. For example, `0 9 1 * MON` runs on every Monday and every first of the month. [See the full syntax](docs/api.md#refresh-schedules).

Clock schedules initially use your current time zone. Change it in the editor to follow another region. During a clock change a missing time is skipped and a repeated time can run twice. A delayed device catches up once. Android requests background checks every 15 minutes for device clock schedules. Power management can delay them further. Opening the app also checks for overdue updates. Use a server-managed connection for more frequent checks. Connected devices check with Nuvora Server to avoid repeating an import. Update Nuvora Server and connected clients for multiple rules (sync version 9). Existing intervals and clock schedules still work.

In **Dashboard → Connections**, select a server-managed connection and choose **Refresh now**. You can leave the Dashboard. Reopen that connection or **Overview** to see the stage, elapsed time and available item and transfer counts. A moving bar indicates a job without a known total. Repeated requests join the current refresh. After a failure, check the connection and choose **Retry refresh**. Search may continue indexing after the library is ready. Direct connections refresh on the Android device.

**Finished** shows when the latest refresh ended, including a failed attempt. The next line identifies the next library refresh, programme guide update or retry. Look for **Today at 14:30**, **Tomorrow at 08:00** or **Sat 9 Jan at 08:00**. The server checks once a minute and another job can delay the start.

Choose **Time format** under **Dashboard → Customization → Appearance** or **Settings → Appearance** on Android. **Automatic** follows the detected time zone’s regional clock convention and falls back to the browser or device preference. Choose **AM/PM** or **24-hour** to override it. The Dashboard saves this choice in your browser. Android saves it per profile and syncs it on connected devices with sync version 7. Display changes leave the scheduled time and time zone in place.

In **Dashboard → Connections**, select **Import content** options for M3U and Xtream and open [**Refresh schedule**](docs/images/refresh-editor.png) to set separate times for the library and programme guide. **Stream limit** controls how many streams can play at once. Direct connections refresh on the next visit after a scheduled time. See [automatic backups](docs/backups.md) for scheduling profile copies.

- Playlist scheduling uses an M3U URL, Xtream or portal connection saved on this device. Guide scheduling uses a saved or automatically discovered XMLTV URL. Reimport files manually.
- Disabling a playlist pauses both schedules. Replacing it from a new file or URL clears both schedules and the saved guide link. Reimport a guide to change its link. Changes on another device can invalidate schedules, so review them after editing elsewhere. Signing out clears connected schedules and saved guide links.
- A failed download or invalid import leaves the previous data for that source in place. Network failures retry after about an hour. Automatic M3U refresh rejects skipped entries. A successful replacement can remove titles and their viewing data. The playlist and guide update independently.

In Offline mode, the first successful refresh after updating the app records a fingerprint for each feed. Future refreshes still download the source. When the data and import options match, Android skips rebuilding the playlist or guide. A changed guide keeps matching listings and removes expired entries missing from the new file. Changing the playlist or a manual channel mapping makes Android check guide matches again.

### Xtream Codes on Android

1. Open **Playlists → Xtream Codes**. Enter the provider’s HTTP or HTTPS origin (for example, `https://media.example:8443`), username and password. Choose **Connect and browse**. Connection errors appear inside the form so you can edit the details and retry. Omit paths and query strings.
2. Name the playlist, check the desired content types and select **Import playlist**. Series import saves show titles first. Open a matching catalog series or check an episode on the importing device to load its seasons and episodes. The episodes stay cached until playlist replacement.
3. Choose **Manage groups** on the saved playlist. Use **Import complete playlist / edit content** to change the imported types or expand an old category import. **Refresh** keeps the saved scope. **Browse individual categories** is still available for legacy imports.

**Connected imports send playback links containing your provider username and password to Nuvora Server.** Only use a trusted server and devices. Choose Offline mode to keep the import on this device.

### Radio on Android

For a legacy category import choose **Browse individual categories → Radio** after testing an Xtream connection. Select a category to import just its stations. **Live TV** imports the whole category, including any marked radio stations. The Radio list can take longer to open because Android checks the [provider’s live catalog](docs/providers.md#xtream-radio) for station flags. Refresh an older Xtream playlist to pick up those flags.

Choose **Browse titles** on a radio playlist and select **Listen**. Use **Pause** or the remote’s play/pause button. If a stream stops, choose **Try again**. Back returns to the list. Stations support favorites. They stay out of the TV guide, Recent channels and Continue watching.

Choose [Background audio](#advanced-live-tv-on-android) to keep listening while using other apps. In connected mode a pause releases the playback slot. Listening again opens a new stream and may jump to the live broadcast.

### Share Stalker Portal live TV

Open **Dashboard → Connections → Add connection → Stalker Portal (MAG)**. Enter the complete portal endpoint, a MAC address registered for Nuvora Server and an optional XMLTV guide URL. Assign profiles, save, then use **Test connection** and **Refresh now**. The server handles playback through Full proxy, with one active stream per connection. See [provider requirements](docs/providers.md#stalker--mag-live-tv).

### Stalker / MAG live TV on Android

1. Confirm that your provider authorizes this Android device and third-party playback. Open **Playlists → Stalker / MAG**.
2. Enter the full HTTP or HTTPS endpoint ending in `/portal.php` or `/server/load.php` and the MAC address registered for this device. Choose **Connect and browse**. Connection errors appear inside the form so you can edit the details and retry.
3. Name the playlist, review the destination and select **Import playlist** for the live catalog. Open **Browse titles** to play. Use **Refresh** to update channels or **Browse provider** to add another category.

Only the importing device can resolve these channels. In connected mode update Nuvora Server first. It receives channel metadata and references. Android retains the encrypted portal registration. See [portal compatibility](docs/providers.md#stalker--mag-live-tv) for requirements and limits.

### Add a TV guide

Named M3U imports check the first usable HTTPS guide link in the `url-tvg`, `x-tvg-url` or `tvg-url` header. Xtream imports with channels try the provider’s XMLTV endpoint. Nuvora saves the playlist first and loads the guide in the background. Discovered feeds refresh every 12 hours and network errors retry after an hour. Opening Live TV in Offline mode can recover a missing guide from a linked playlist. No public guide service is queried. To override the feed, open **Settings → Live TV → Playlists**, select a playlist with live channels and choose **Import TV guide**. Choose a UTF-8 XMLTV file (plain or gzip) or enter a direct HTTPS link. Connected libraries require server migration 14 and import permission.

Open **Browse titles → Live TV** to see what’s on now and next. Select a channel for programme times and descriptions. By default, the XMLTV `channel` must match the playlist’s channel ID or a manual assignment exactly. For automatically discovered feeds, Offline mode can also match differences in ID capitalization and unique XMLTV display names. If no listings match, the existing schedule stays intact. Event channels can lack listings.

### Correct a channel or programme time

1. Open **Playlists**, choose an enabled live playlist, then **Browse titles**. Open a channel’s details and choose **Edit channel guide**. You can edit channels without listings. This action is available in the playlist’s own guide with import permission.
2. Select an imported XMLTV ID or enter one directly. Type part of an ID and use **Find IDs** to narrow the list. Clear the field to use the automatic ID. If you know the ID, you can save it before importing the guide.
3. Enter a signed offset in minutes from −1440 to 1440. For a schedule running an hour late, use `-60`. Choose **Save**. **Reset** clears both fields to their defaults and takes effect when you save.

When the correct ID is missing, import again with **Keep unmatched IDs** enabled. This saves the whole schedule, uses more storage and replaces the previous schedule even when no channels match. Manual assignments and offsets apply to one playlist and survive refreshes of the same stream. Connected corrections require server migration 16.

### Browse and search the schedule

Choose **Live TV** to open the guide. Open **All groups** to switch playlists or groups in the sidebar. Type in **Filter groups** to narrow the results in playlist order. Press Right or Back to dismiss it. OK or a tap on a current programme tunes fullscreen. Use Info or a long press for channel settings, logo corrections and recording actions. Earlier and later programmes open their details. Back from playback restores your selection.

Playback fits the whole picture by default. Use **Playback options → Crop to fill** to fill the screen. Tap or press OK to reveal controls. Live channels show a live indicator and available programme information. Press Left with the controls hidden for the mini guide. Time shift retains seeking. **Playback options → Playback statistics** identifies the stream format separately from display and decoder capabilities.

Hold Up or Down to cross page boundaries in the guide. While you browse, Android checks the open guide for published changes every ten seconds. It keeps your channel, time and filters as listings change. If the channel leaves this view, a notice explains the change and you can choose another station. Playback continues through updates. **Back** loads the latest schedule. A temporary connection failure leaves the last page visible while Android retries.

Choose a date to move up to a week in either direction, **Now** to return to the current time, or the heart to filter favorites. A rose line marks the current time. Times use the device time zone. Channels without listings are still playable.

Use **All groups** to pick a channel group. Choose **All channels** to clear the filter. **Ungrouped** includes channels without a group label. Open **Search** inside Live TV to find a channel by name or number, or enter words from a programme title. For example, `eve new` finds “Evening News”. Search covers the imported schedule across dates and respects the selected playlist, group and favorites. Select a channel to jump to its row even without a schedule. Programme results jump to the airing time. Addon guide search uses the loaded channels and imported programmes. On TV, press Up from the first channel to reach the guide controls.

Search and group selection require Nuvora Server migration 15 in connected mode. Standalone Android upgrades its own database automatically. Both upgrades index existing schedules and may take extra time on the first launch.

Each playlist has one guide. Android encrypts its guide link on this device and remembers **Keep unmatched IDs**. Use **Refresh TV guide** for an immediate update or enable automatic guide refresh. Reimport older guide links once to save them. Importing a guide from a file clears the saved guide link and its schedule. Connected imports send programme information to your server, including unmatched listings.

### Xtream catch-up

Refresh your Xtream live playlist once and import an XMLTV guide that includes past programmes. Connected mode requires Nuvora Server migration 25.

In **TV guide**, move left to an earlier programme marked ▶. The heading says **Replay**. Open the listing and choose **Replay programme** below **Watch live**. Back returns to the selected broadcast. Replay leaves Recent channels and movie progress unchanged.

The indicator uses the provider’s advertised retention window. A recording may expire or be missing even within that window. If replay fails, choose another programme or explicitly select **Watch live**. See [supported archives](docs/providers.md#xtream-catch-up).

### Programme artwork

Open a listing in **TV guide** to see its picture alongside the programme details. **Watch live** remains available while the picture loads. Missing or unsupported artwork leaves the text and controls in place.

Refresh or reimport your XMLTV guide once to pick up [programme icons](docs/providers.md#xmltv-programme-artwork). Connected libraries need Nuvora Server migration 24. Older servers continue to receive text listings. Android contacts the image host directly when you open details, so use trusted feeds.

### Watch episodes on Android

Update Nuvora Server to migration 26 before using connected episode playback. Standalone libraries upgrade automatically. Refresh older Xtream seasons or reimport playlists with [episode identifiers](docs/providers.md#episode-order). The player follows season and episode numbers across enabled playlists from the same series. If some episodes are missing, it offers the next imported number.

- Select the episode icon in the bottom controls. Choose a season, then move across the episode cards. The current episode has a play marker. On the series page and in the player, purple bars show progress below each episode image. Bars appear only for unfinished episodes with a known runtime. Catalog shows can include stills and descriptions. Selecting another catalog episode starts the same priority check as **Play**. Update Nuvora Server to include saved progress in connected playlist episode lists.
- Open **Playback options** during playback to see **Next episode** or **Previous episode** with the number and title. Only available neighbors appear. If the order changes while the player is open, reload the library. Back returns to the original browsing view.
- With the playback controls hidden, press **Select** once to activate the visible **Skip** or **Play next** prompt. During final credits, **Play next** appears if another episode is available. If a scene follows the credits, **Skip credits** takes you to that scene. **Skip preview** also takes priority over **Play next**. Only one prompt appears at a time.
- **Play next** also appears near the end when final credits are unmarked. Play next and autoplay look for the release you picked for the current episode. Android starts the next episode only when the same source returns one matching playable result. The picker opens if the check fails or there is no unique match. Select **Show sources** during the check to choose manually and stop automatic selection. Your new choice carries forward to the following episode. Move to **×** and press **Select** to dismiss the prompt and cancel autoplay for this episode.
- When an episode ends, choose **Play now** to continue immediately or **Cancel** or Back to stay on the finished episode. The countdown starts at 10 seconds by default. The last episode and titles without ordering data have no countdown.
- In **Home → Settings**, choose **Playback defaults → Autoplay next episode**. Choose **Off**, **5**, **10** or **15 seconds** and save. Connected accounts sync this preference. Reset restores 10 seconds. Manual navigation also works with autoplay off.
- Under **Settings → Playback → Playback defaults → Playback segments**, choose **Show button** (default), **Automatic** or **Disabled** separately for recaps, intros, credits and previews. Connected devices sync these choices through the active profile. Offline mode keeps them on this device. The player checks [named chapters and TheIntroDB](docs/providers.md#playback-markers) on eligible seekable videos. Disabling all four stops the lookups.

### Manage watched status and resume

Hold **Select** on an episode card on the series page, a movie poster or a movie’s **Play** or **Resume** button. On touchscreens, press and hold. Choose **Mark watched** or **Mark unwatched** to change the status and clear the saved position. To update a whole season, move Up from an episode to its season tab, hold **Select**, choose the action and confirm the episode count. Playback counts as finished during final credits, or after 95% with at most two minutes remaining for episodes and five minutes for movies. Playback must advance after a seek. Reaching the end also marks the video watched. Playing a watched title starts a new viewing once playback actually begins. With a saved position, select **Resume** or **Play from beginning**. Switching episodes saves each position separately. The next episode resumes from its own position.

Connected devices use the latest accepted position when opening an episode. A conflicting restart or save asks you to reload. Standalone history and watched status stay on this device. **Clear history** resets both along with resume points.

### Set rewind and fast-forward intervals on Android

During a movie or episode, open the controls or pause to see the current time and estimated finish time in the upper right. The estimate adjusts for pauses, seeks and speed. If the duration is unknown, only the current time appears. Turning a phone resizes the video while the same player stays connected.

From **Home**, select **Settings**, then **Playback defaults**. Choose **Rewind** and **Fast forward** separately. Each accepts 5, 10, 15, 20, 30 or 60 seconds. Select **Save** to apply the intervals to the next movie or episode. **Reset → Save** restores 5 seconds back and 15 seconds forward along with the other playback defaults.

Tap the video or use the TV remote to show the player controls. The arrows beside Play show how many seconds each press skips. You can also use remote rewind and fast-forward keys when Android forwards them. If you seek while paused, press Play to continue from the new position. With the updated Nuvora Server, movies, episodes and live TV keep the same player and buffer on pause. Once upstream transfers stop, the idle player frees capacity. Play checks availability again before fetching more. A continuous connection can keep using a slot. Long pauses can outlast the provider’s live window. Older servers use the previous reopen behavior.

On phones and tablets, double-tap the left half of the video to rewind or the right half to fast-forward by those same intervals. A single tap toggles the controls. When touch exploration is active, use the accessible player buttons instead.

The player disables unavailable actions on streams that cannot seek. Seek intervals sync across connected devices. Offline mode has its own settings. Live TV, radio, catch-up and direct links keep their existing controls.

### Adjust picture and timing on Android

While watching video, select the gear in the bottom controls to open **Playback options**. On TV, use the D-pad and OK. Changes apply immediately and stay on this device for Offline mode or the current server account. Direct links share the local settings.

- **Audio delay** adjusts sound relative to the picture by up to one second in 50 ms steps. If sound arrives early, press **+**. If it arrives late, press **−**.
- **Subtitle delay** adjusts captions relative to the picture by up to five seconds in 100 ms steps. Positive values show captions later. Use **Tracks** to select a track first. Burned-in captions cannot move.
- **Aspect ratio** uses the source proportions by default. Choose 4∶3, 16∶9 or 2.35∶1 to correct a stretched image.
- **Crop to fill** removes empty space by trimming the edges. **Zoom** enlarges the center of the video from 100% to 200% in 10% steps. The controls and subtitle layer stay inside the player.

Use **Reset picture and delays** for the original picture and zero delays. Language, caption appearance and seek intervals stay unchanged. **Playback defaults → Reset → Save** resets all these preferences together.

### Jump to a chapter

Open **Playback options → Chapters** and select a chapter by title or time. The list highlights the current chapter. A paused video stays paused. **Back** returns to the options. **No chapters** means Media3 found no usable chapter markers. The player disables jumps while seeking is unavailable.

### Match the display and choose decoders on Android

From **Home**, open **Settings**, then **Playback defaults**. Scroll to **Video and audio output**. Select **Save** for the next play. Settings stay on this device for the current library or server account. Direct links use local defaults. **Reset → Save** restores all playback defaults.

- **Display matching** starts on **Seamless only**. Nuvora lets Android match the video frame rate without a disruptive switch. Choose **Refresh rate** to also request a compatible refresh rate at your current resolution. **Refresh rate and resolution** prefers the source dimensions when available. These two options can briefly blank the screen while the display switches. Use **Off** to stop requesting changes.
- **Video decoder** follows the platform order by default. Try **Prefer hardware** or **Prefer software** if playback is unreliable. Nuvora can try another available decoder when initialization fails. If the device has no compatible video track, choose another version of the title.
- **Audio passthrough** starts on **Automatic**. Media3 can send encoded sound to a compatible audio output. Try **Off** if your receiver is silent or unreliable. This requires an audio track the device can decode to PCM. If video plays without sound, check **Tracks** for another language or format.

Only the primary video requests a display mode. Android decides which mode to use. If playback relies on encoded audio with no suitable alternative, Nuvora skips disruptive switches to protect sound. An HDMI change can briefly interrupt sound. If the player loses its selected audio track for four seconds without finding a replacement, it withdraws the mode request for that play. Keep **Seamless only** if your receiver has trouble switching. Check **Playback options → Playback statistics** during playback to see the active mode, decoder and audio output. The display and decoder can report different HDR formats. Neither list confirms that the current picture is HDR.

### Check playback statistics

Select **Playback options → Playback statistics** or use **Playback statistics** in the radio player. The panel updates once per second while open. It shows playback state, position, speed, available video and audio codecs, source dimensions and frame rate, rendered and dropped frames, audio channels and sample rate, and buffered time.

**Stream type** shows how the movie, episode or channel arrives. HLS and MPEG-DASH use a manifest. A direct transport stream shows MPEG-TS. Ordinary files show Progressive. **Container** identifies the media inside that stream. For example, an HLS movie can use MPEG-TS or MP4 segments.

**Video codec** identifies the compression, such as HEVC (H.265), AVC (H.264) or AV1. **Video format** describes the source picture. Look for SDR, HLG, HDR10, HDR10+ or Dolby Vision. The player info card shows the color format beside the codec, for example **HEVC (H.265) · Dolby Vision**. Open **Playback statistics** for Dolby Vision and HDR10+ profiles when available. A Dolby Vision tag such as `dvhe.08.06` indicates HEVC and Profile 8. The final number is the level. Missing color information appears as **SDR (assumed)**. Limited PQ information appears as **HDR (PQ)**. Some sources and decoders omit dynamic metadata.

**HDR decoder profiles** lists capabilities advertised across Android decoders, including ones the player is not using. **HDR formats reported by display** lists the connected display’s capabilities. Check the TV’s input information to confirm the actual HDMI signal.

**Stream bitrate** shows the reported video bitrate, or the audio bitrate for audio-only playback. An **≈** marks a live estimate. A continuous MPEG-TS stream needs about four seconds of media before the first estimate, which includes audio and container overhead. Streams that supply too little information may show **Unavailable**.

**Player startup** measures the time from the new player’s setup to its first playing event. It excludes library lookup, server authorization and any later display switch. **Audio output** shows the encoding passed to Android. A receiver can process that signal further.

**Download speed · latest sample** measures the data received per second of transfer time. **Network estimate for quality selection** is the player’s estimate of the connection speed it can use to choose an adaptive stream. A 5 Mbps movie can download in short bursts at 50 Mbps. Values can stay unchanged while buffered media plays. These readings describe the current player and may be unavailable until data arrives. Closing the panel stops the updates.

### Change playback speed on Android

While watching a movie or episode, select **1×** beside **Tracks**. Choose a speed from 0.25× to 2× in 0.25× steps. The button shows the current speed. On TV, press Up from Play to reach the progress bar and Up again to reach the actions. Press Left from **Tracks**, then OK. The menu opens on the selected speed. **Back** cancels the change. Choose **1× · Normal** to reset.

If HDMI passthrough prevents speed changes, the player tries decoded audio. If the device cannot decode the track, playback stays at normal speed. Choose another audio track and try again. The speed stays with the open video through pause, resume and app switches while Nuvora retains the player screen. Opening a title from the library always starts at normal speed, even when resuming from a saved position. The control is disabled when the player cannot change speed. Live TV, radio, catch-up and direct links keep their existing controls.

### Choose audio and subtitles on Android

During a movie or episode, open the controls or pause to see the current time and estimated finish time in the upper right. The estimate adjusts for pauses, seeks and speed. If the duration is unknown, only the current time appears. Turning a phone resizes the video while the same player stays connected.

From **Home**, select **Settings**, then **Playback defaults**. Choose an audio language and a subtitle option. Select **Save** to use them on the next video. **Back** discards the draft. **Reset → Save** returns audio, subtitles and appearance to **Automatic** and restores the default seek intervals.

- **Automatic** uses the player’s normal selection, including Android caption preferences where available.
- To start English subtitles automatically, select **English** under **Subtitles** and save. In **Subtitle type priority**, order **Normal**, **SDH** and **Forced**. For that language, the player compares supported embedded and addon tracks together. Embedded tracks win ties. Playback uses an available match immediately and allows one automatic upgrade in the first five seconds. Choosing a track or Off stops further automatic changes. The same rule applies to other languages. If no match is available, you may still see forced translations for the audio language. Missing preferred audio falls back to an available track.
- **Forced only** shows tracks marked as forced for the current audio language, such as translations of foreign dialogue. **Off** disables all automatic subtitles, including forced tracks.

Connected accounts sync language preferences and subtitle appearance. Offline mode has its own defaults. Results depend on the stream’s language and forced-track labels.

While watching video, open **Tracks**. Select an audio track or choose **Off** under **Subtitles**. A number next to a language shows how many tracks are available. Open the language to see provider names, release details, SDH and Forced indicators, and known subtitle formats. A manual selection takes priority over results that arrive later. To prevent an addon from receiving automatic subtitle lookups, disable **Subtitles** in its import settings. A check mark shows each current choice. On TV, use the D-pad and OK. **Back** closes the menu without changing playback. Captions and Audio Track keys also open the menu when Android forwards them.

Choices stay with the open video through pause and resume when the same tracks remain available. Reopening a title or changing channels uses your saved defaults.

### Play a movie or episode with a subtitle file

Select a movie or episode in **Library** or a Home row. Choose **Play with subtitle file** or **Resume with subtitle file**, then select a UTF-8 SRT, WebVTT, ASS or SSA document or a Blu-ray PGS/SUP file in the Android file picker. Some TVs have no document picker. Cancelling or choosing an unreadable file leaves you in the library.

The file takes precedence over your subtitle defaults for this viewing, even when the default is **Off**. Open **Tracks** to switch to embedded subtitles, turn them off or select your file again. PGS subtitles contain images with fixed lettering. ASS/SSA support follows Media3 and may simplify complex positioning, effects and fonts.

Nuvora keeps one file in memory while this title is open. It never uploads the file or saves its location. After leaving the player or restarting the app, choose the file again. Text files can contain up to 1 MiB and 5,000 timed captions. PGS/SUP files can contain up to 48 MiB and 20,000 display sets.

### Adjust subtitle appearance on Android

In **Playback defaults**, choose **Subtitle size** and **Subtitle style**. The sample updates before you save, even when subtitles are off. Choose **Save** to apply the changes to the next video.

- Size options range from 75% to 200% of the player’s standard text size. The text scales with the video area.
- Choose white text with a dark outline, white or yellow on black, or black on white.
- Leave either field on **Automatic** to follow Android caption settings when available. To keep your language choices while restoring the original appearance, set just these two fields to **Automatic**.

Custom styles replace formatting supplied by text tracks. An explicit size overrides embedded font sizes. Picture-based subtitles and captions already drawn into the video cannot be restyled.

### Advanced live TV on Android

Update Nuvora Server to migration 27. Standalone Android upgrades to SQLite 16 automatically. Refresh your Xtream playlists or reimport [lists with provider limits](docs/providers.md#provider-connections) to pick up connection counts.

While watching live TV, select **Playback options** for these actions.

- **Multiview** adds a second channel alongside the first or below it on a phone. Sound starts on the newly added channel when its audio is available. Choose **Listen to** to switch back. Once the switch succeeds, the button names the channel you can switch to next. **Close multiview** or remote Back releases the second player. Pausing the primary, switching channels or opening a docked guide or keypad also ends multiview.
- **Picture-in-picture** puts the current channel in a floating window on supported Android 8 or newer phones and tablets. Use Android’s window controls to expand or close it. Android TV uses in-app multiview.
- **Background audio** keeps the audio playing when you leave the app. It requires an active audio track. Radio has its own **Background audio** button. Reopen Nuvora to return to the player. Use the system playback controls to stop listening or choose **Turn off background audio** in Nuvora before leaving. The choice lasts for this play only. Closing the task ends playback.
- **Choose backup stream** opens the current channel list. Select **Playlists and groups** to browse another playlist, search its groups, or choose **All channels** or **Favorites**. Selecting a feed saves it on this device for the current channel and account without interrupting playback. Nuvora checks that the backup is still available in the chosen list before switching. Each failure can trigger one switch, even when two channels point to each other. **Remove backup stream** clears the choice.

If one pane stays black, try that channel full-screen and swap the order of the two channels. If the same channel stays black in both panes, check another available stream type for that channel. A feed can send valid video frames with no visible picture.

Multiview needs two available decoders and two authorized connections. Each player takes a separate account slot, including during buffering. Each configured connection has its own allowance, even on the same server. Playlists assigned through one connection share its allowance. Two single-stream connections can each supply one channel. Select the intended playlist under **Playlists and groups** if multiple lists contain the channel. Only one portal channel can be open. A denied second start leaves the original playing. Picture-in-picture and background listening use one player.

From **Home → Settings**, choose **Playback defaults → Live buffer**. Save for the next channel or radio station.

During live playback, choose **Playback options → Stream type** to switch between MPEG-TS, HLS and clear MPEG-DASH. A check mark identifies the saved choice. **Playing** identifies the current stream. Connected channels save your choice to the profile. Offline and Direct channels keep it on this device. Select **Automatic** to clear it.

**Automatic** tries MPEG-TS first whenever the channel offers it, including in Multiview. **Quick start** and **Steady** only affect buffering. If MPEG-TS is missing or an alternate stream fails, the player uses the original channel link. A saved manual format takes priority when available. Existing channels with known alternatives work immediately. Refresh the playlist if you have added [M3U alternatives or extensionless DASH hints](docs/providers.md#android-dash-and-format-selection).

Reopening **Playlists and groups** in the guide, mini guide or Multiview brings the selected group back into view. Multiview keeps its own selection while the primary player is open.

On ordinary live HLS channels, **Automatic** aims to start about 20 seconds behind the newest available video so delayed segments are less likely to interrupt playback. **Steady** aims for about 30 seconds and buffers up to 45 seconds. **Quick start** keeps the provider’s normal starting position and buffers up to 8 seconds. Choose it for less delay when watching sports. Short playlists limit the available reserve. Explicit provider start positions and low-latency HLS keep their original starting point. The buffer does not provide timeshift.

After a stall, **Automatic** aims to refill up to five seconds of video before resuming so one late segment is less likely to trigger repeated pauses. This does not change the initial playback threshold.

The live player retries I/O failures after one and three seconds. If playback stalls for 12 seconds or never starts within 20 seconds, the player uses the same retry limit and reconnects using the selected live buffer setting. If the primary still fails, Nuvora releases its slot before trying the saved backup. A failed secondary channel leaves the primary available. A lost server authorization stops playback. Reopen the channel when the server is available again.

### Record and rewind live TV on Android

Anyone who can watch a [supported live MPEG-TS, HLS or DASH channel](docs/providers.md#android-recording-formats) can record or use timeshift. This includes Direct playlists and Offline mode. No special playlist tags or separate Dashboard permission are needed. Upgrade connected installations through server migration 42 and use the matching Android build. Existing playlists work without reimporting.

- While watching, select **Playback options → Start timeshift**. The player reopens the channel and builds a temporary buffer. Pause, rewind, seek forward or choose **Go to live edge**. The oldest segments expire as the buffer fills. A paused channel keeps its connection. Changing channels, closing playback or stopping the player discards the buffer.
- Choose **Playback options → Record now**, select a duration from 15 minutes to 3 hours and confirm. Nuvora closes live playback to free its slot. Capture starts with the latest available segments. Earlier timeshift video stays out of the recording.
- Use **Playback options → Schedule a recording** to pick a date, local time and duration. In **TV guide**, open a current or future listing and choose **Record programme**. Confirm the title and end time. With no listing, choose **Schedule a recording** to set the time yourself.
- Open **Home → Settings**, then **Recordings**. Choose **Refresh** for current status. Select a row to cancel a booking, stop a capture, play saved video or delete it. Stopping keeps complete segments. Interrupted recordings may still play. Deletion frees space on this device.
- In **Recordings → Quality and storage**, choose **Best**, **1080p**, **720p** or **480p** for recording and timeshift on adaptive channels. Press each setting to cycle through the choices and select **OK**. The default timeshift limit is 256 MiB (64–1,024 MiB) with at most 720 segments. The separate recording budget starts at 2,048 MiB (512–16,384 MiB). Connected profiles sync these settings. Recordings and schedules stay on this device. Stop recording before changing limits. Delete saved video before reducing the budget below current usage.

One recorder serves this device. Overlaps are rejected, including across libraries. Up to 64 bookings and saved entries fit on the device. A guide recording can run up to 24 hours. Capture stops at the limit or when less than 64 MiB would remain free. Nuvora keeps existing recordings until you delete them.

Keep the device powered and online. Android can delay or interrupt jobs. A changed guide entry, expired login, unavailable channel or exhausted connection limit can prevent recording. Playback and recording use separate slots. Sign-out cancels connected bookings. Saved video stays in private app storage. Playback requires the original enabled channel and, for connected video, access to the same profile and server. See [storage and privacy](SECURITY.md#recordings).

### Switch live channels on Android

Press **Back** to cancel while a channel loads. When the info card appears on TV, **Pause** has focus. The card shows the playlist and group above the channel name, along with available guide information. Use the D-pad to move between controls. Press **Back** to close the card or let it hide automatically. It stays open while paused.

With the card closed, press **Up** for the next channel in guide order or **Down** for the previous one. Press **OK** to reopen the card or **Back** to exit playback. Dedicated channel keys work with the card open or closed. On touchscreens, swipe vertically to change channels. **Last** switches between the two most recent channels that started playing. Leaving the player clears this shortcut.

Starting from the guide keeps the playlist, group and Favorites filters. Hidden channels stay out of the rotation. The controls stop at either end. **Back** returns to the guide at the last channel that played and the time you were browsing.

If a stream fails, choose **Try again**, **Previous channel** when available, or **Back**. Connected playback releases the current slot before opening the next stream. Another device can take that slot in between.

### Check what’s playing

The bottom panel includes channel, group and available programme details. Both players show resolution, video and audio formats and frame rate when known. Live playback also shows bitrate, with an ≈ for estimates. **Tracks** includes reported channel layouts and subtitle formats. For more programme information, press the remote’s Info key if Android forwards it. The overlay shows the channel name, personal number and saved logo, the current programme’s time range, progress and minutes left, and the next scheduled programme. Progress follows the broadcast schedule. The overlay uses the current time even if you started from another day in the guide.

A schedule gap can still show the next listing. If the lookup fails, choose **Reload guide**. Use **Close**, **Back**, the Info key or a tap outside the card to dismiss it. The same stream continues playing. The mini guide and number pad replace the overlay when opened.

### Revisit a live channel

**Home → Recent channels** shows the last ten visible channels that started playing. Replaying a channel moves it to the front. Failed starts and browsing the guide leave the list unchanged. Select **See all** to search older visits, or choose **Recent channels** in the Library category menu. Opening that category inside a playlist limits the results to that playlist.

Choose **Clear live history** and confirm to remove all live visits, including hidden channels and other playlists. This keeps favorites and resume points. In standalone mode the change stays on this device. Connected history belongs to your account and updates on other devices when they reload. Upgrade Nuvora Server for connected history. A lost start report can leave a channel out of the list.

### Tune by channel number

1. In **TV guide**, open a live channel, select **Edit channel** and save a personal number such as `42`.
2. During live playback, press the remote’s number keys and confirm with **OK**. You can also choose **123**, tap the digits or select them with the D-pad, then choose **Tune**.
3. Use **Del** to correct a digit. **Close** or **Back** cancels entry and returns to the player.

Only confirmed numbers trigger a lookup. The current stream keeps playing if the number is unknown, hidden, outside the active playlist, group or Favorites filter, or already playing. **Last** returns to the previous station after a successful change. Connected tuning requires the updated Nuvora Server. No database migration is needed.

### Browse the mini guide

During live playback, choose **Guide** or press the remote’s Guide key if Android forwards it. The video stays visible beside the channel list on wide screens and above it on portrait phones.

- Choose **Playlists and groups** in the mini guide or Multiview to browse other playlists and groups while the original channel keeps playing.
- Browse with the D-pad or scroll by touch. More channels load as you approach the end of the filtered list. **Playing** marks the current station.
- **Now** and **Next** use the current time, even when you started from another day in the full guide. Channels without listings are still selectable.
- Select a station to switch. **Back**, **Close** or selecting the playing station closes the panel and keeps the same stream. Back also hides visible controls before leaving playback.

Update Nuvora Server for the compact current and next listings. Older versions can omit programmes beyond their three-hour guide window. No database migration is needed for this feature.

### Create custom channel groups

1. Open a channel in **TV guide**, then choose **My groups → New group**. Name the group and save. This adds the channel immediately, even when it has no programme listings.
2. On another channel, choose **My groups** and select a group to add or remove that channel. A check mark shows membership. Changes save immediately.
3. In the guide toolbar, choose **All groups → My groups**, pick a group and choose **Show in guide**. Search and Favorites respect the filter. To clear it, open the active group button and choose **All groups**.
4. To rename or remove a group, open the active group button and choose **My groups** again. Removing a group keeps its channels and provider categories.

Each standalone library or connected account supports 100 personal groups. Names are case-sensitive. Membership follows the same stream across playlist refreshes. Disabling a source hides its exclusive channels until reactivation. Removing a stream from its last source clears its memberships. Connected mode requires Nuvora Server migration 18. Members can manage their own groups even with playlist imports disabled.

### Rename or number a live channel

Open **TV guide**, select a channel and choose **Edit channel**. Enter a name, a number or both. Choose **Save**. Clear one field to restore its default, or choose **Reset → Save** to restore both. Back discards an unsaved draft.

- Names allow up to 80 characters on one line. Numbers range from 1 to 999999 and must be unique within the library. Use them to [tune during playback](#tune-by-channel-number). Changing a number preserves guide order.
- Library search accepts the personal name, number or original provider name. Programme search still matches programme titles and shows the updated channel label.
- The same stream shares one label across playlists. Disabling a source preserves its labels and reserves its numbers. Removing the stream from its last source clears the label. Reset shows the latest provider name, including changes made during refresh.
- Standalone changes stay on this device. Connected changes follow your account and require Nuvora Server migration 19. Members can edit labels with imports disabled. If another device edits the same channel, review the new values before saving.

### Set a channel logo

Open **TV guide**, select a live channel and choose **Channel logo**.

- Use **Choose image** for a file or **Image URL** for a direct HTTPS link. Use a PNG, JPEG or WebP up to 2 MiB and 4096 pixels per side.
- To restore provider artwork, check the host shown under **Use provider logo** and select that button. Refresh older playlists once to import their logo links. The option appears only when the selected source supplies a supported link.
- Review the thumbnail and choose **Save**. Back discards the preview. **Remove logo → Save** clears the image while keeping the provider link.

The guide, Library, Home cards and channel details show the saved image. One stream shares one thumbnail across playlists. Refresh preserves it. To pick up changed provider artwork, choose **Use provider logo** again. Each library holds up to 1,024 logos.

Standalone logos stay on this device. Connected logos follow your account and require Nuvora Server migration 22. Android sends the thumbnail when you save. Only previewing a remote image contacts its host. See [artwork privacy](SECURITY.md#channel-logos).

### Move live channels

In **TV guide**, long-press a channel and choose **Move channel**. Tap another channel or highlight it with the D-pad and press OK. An earlier row places your channel before it. A later row places it after it. Check the preview and choose **Save order**. Back or Cancel discards the move.

Use **First page** to bring a channel near the top of a long list. Filters narrow the available destinations. The saved order applies across playlists in the guide and Live TV. Refresh keeps the position while the stream stays in your library. If another device moves either channel, reopen the guide and review the new order.

Standalone order stays on this device. Update Nuvora Server to migration 21 before using the connected guide. Connected order follows your account.

### Hide or restore channels and groups

In **TV guide**, long-press a channel and choose **Hide…**. Choose **Hide this channel** to hide the same stream across playlists or select its provider group to hide all live channels with that exact group name. **Ungrouped** matches the empty category. A playlist’s own guide uses that playlist’s categories. The combined guide uses the library’s preferred source.

Open **All groups** (or the active filter) and choose **Hidden**. Select a row to restore it. An empty guide also offers **Hidden channels and groups** directly. Channel and group choices are independent. If both apply, restore both.

Hidden channels disappear from Home, Library, favorites, the guide and searches. Your favorites, viewing history, custom labels and group memberships stay saved. Hiding is a display preference. It does not restrict access, stop playback or cancel scheduled alerts.

Refreshing a playlist preserves hidden streams and hides new channels in matching groups. Removing the last copy of a stream drops its individual entry. Group choices persist until restored. Standalone choices stay on this device. Connected choices follow your account and require Nuvora Server migration 20.

### Set a programme reminder

In **TV guide**, open a future listing and choose **Remind me 5 min before**. Allow notifications when prompted. If the programme starts in less than five minutes, the alert appears immediately. Android may delay background delivery. Use the bell beside Search to see reminders for the current library on this device. Choose **Show in guide** or **Cancel reminder**. You can also cancel from the listing.

The alert shows the scheduled time. Opening it checks the current guide before selecting the channel and programme. Changed or missing listings are removed from reminders. Choose **Watch live** to start the channel. Signing out clears connected reminders. Standalone reminders stay on the device.

### Android keyboard

Open **Search** or select a locked profile to start typing. On TV, moving focus through a form leaves the keyboard closed until you select a field. Use **Next** to move between fields and **Back** to put the keyboard away. On touchscreens, tap outside the field to dismiss it. Playlist results update as you type without moving the cursor.

### Connected Android

After sign-in, choose a profile if prompted. A lock on the avatar means a PIN is required. On TV, press Up from the first row for Refresh profiles or Sign out. Press Down to return to the profile you left. Home shows Continue watching above the catalog when a movie or episode has saved progress. Open a title to see details and check sources. For a profile with Manage sources access, open **Settings → Sources → Server connections** to add providers. Use **Settings → Profiles** to switch profiles and **Settings → System** to sign out.

## Standalone desktop

Install mpv on PATH. Use `npm run desktop -- /path/to/movie.mp4` to play a file. Pass an authorized M3U file to list entries, then append a one-based number to play one. Local history and mpv resume files live in `~/.config/nuvora` or `NUVORA_HOME`. This is a command-line client. FFmpeg and mpv enable the headless playback test.

## Nuvora Server

For local use, follow [Local development](#local-development). For a separate PostgreSQL deployment, run `npm run build` and set `NUVORA_DATABASE_URL`, `NUVORA_MEDIA_KEY` and `NUVORA_HOME`. Start `target/release/nuvora-server` from the repository root or use `npm start`. Keep the same 32-byte hexadecimal key across upgrades. Check `/health` and `/api/status`. See [deployment](docs/deployment.md) and the [API guide](docs/api.md).

Run `npm run test:parity` from a checkout with beta 4 history to compare the published API, rehearse upgrades and rollback, and test interrupted restores. The test script provisions its own disposable PostgreSQL databases.

Open the local address and create the administrator. The Dashboard opens on **Connections** after setup. Assign your first source to the profile created for the administrator. To give someone else access, open **Users → Add user** and choose an existing profile or **Create a new profile**. A login with no profiles cannot watch. Family members sharing a profile also share progress and favorites.

Use Android for playback. After setup, administrators signing in through a browser land on **Dashboard → Users**. Select a row to manage devices, reset a password or disable a login. Open **Profiles** to set PINs, grant access and manage profile settings. Open **Connections** to share a provider. On narrow screens the menu beside **Connections** opens the customization and server tools.

Open **Dashboard → Overview** to check server resources, accounts, signed-in devices and library counts. Choose **Refresh** for a new reading. Devices include idle sessions. CPU and memory describe the server process. Local disk space refers to the filesystem holding `NUVORA_HOME`. A separate PostgreSQL server may use different storage.

In **Dashboard → Users**, search by part of a username. Filter by account status, sort by creation order or username and use the arrows to see ten accounts at a time.

Open **Dashboard → Audit log** to review administrative changes, newest first. Changes are grouped by local date. Search the loaded entries by action, actor or target and filter by event type. Choose **Show older changes** to include earlier events or **Refresh** to return to the newest page.

To replace a regular user’s password, open **Dashboard → Users → select a user → Reset password**. Confirm your administrator password and enter the new user password twice. The user must sign in again on each device. Their library, settings and playback progress remain available. For a lost administrator password use [local owner recovery](docs/deployment.md#recover-the-owner-password).

Run `npm run e2e` after building with Chrome and FFmpeg (libvpx and libx264) installed. The test starts an isolated server and checks setup, pairing, profile access and import permissions. A separate test page checks generated HLS and WebM playback, resume points and stream limits. This page is excluded from the web build. Set `NUVORA_SCREENSHOTS` to an output directory for UI captures. Streams must be accessible from the client. HLS providers may need CORS and HTTPS.

## Deployment and native players

See [Compose setup and recovery](docs/deployment.md) and [platform builds and verification](docs/platforms.md). Android supports an on-device library, direct HTTPS links and Nuvora Connect. For a connected phone or TV, prefer HTTPS with a trusted certificate. For [real-data checks with Compose](docs/deployment.md#testing-with-real-data-via-compose), open [localhost:8787](http://localhost:8787) on the host. Setting `NUVORA_HOST` to the host’s LAN IP in `.env` also makes that address available to Android on the same port. Android and the Dashboard warn about unencrypted HTTP connections. Failed submissions keep the active form and masked fields available to edit. Enter the origin without a path, then use a pairing code or your account credentials. Choose **Import M3U** to send an authorized playlist to the displayed server. If your Android device lacks a file picker, use a playlist URL on Android or ask the administrator to assign a connection in the Dashboard. Web profiles no longer offer file uploads. Imports require permission. Search the Android library and select a title to play, resume or change its favorite status.

Pair without retyping your password by opening **Devices → Pair a device** in a signed-in browser or the Android library. Scan the QR code with a trusted camera, check the server and username, then select **Confirm sign-in** in the other browser. To enter the code manually, choose **Sign in with a pairing code** in a browser or enter the server address and code on Android. Select **Check code**, verify the account and server, then choose **Confirm sign-in**. Going back leaves the code unused. Use a shared HTTPS address for different devices. A loopback address works only on the same computer. Codes grant account access, expire after two minutes and work once. Choose **Cancel code** to invalidate the displayed code immediately. Closing the browser dialog or leaving the Android screen only hides it. On Android, **New code** replaces the previous one. Refresh Devices to review and revoke sessions.

On connected Android, open **Devices → Sign out other devices**. Review the names, device numbers, sign-in times and active player counts. Choose **Sign out** to end those sessions or **Cancel** to keep them. This device stays signed in. Other devices’ unused pairing codes expire immediately and their players stop at the next server check. If the list changes, review the refreshed list and confirm again. The option appears only when another session is active and the server supports reviewed sign-out.

In **Devices**, choose **Rename** in the browser or select a device and choose **Rename device** on Android. Enter a name such as `Living room TV` and choose **Save name**. Save an empty field to clear it. Names last for one sign-in and are visible to the administrator. Check the device number and sign-in time before stopping playback or signing a device out.

Administrators can open **Dashboard → Users → select a user → Devices**. Match the device number and sign-in time before choosing **Revoke**. This signs out that session and invalidates its unused pairing code. Other sessions remain connected. The member can still sign in again if capacity is available.

In the same dialog, enter a positive **Device limit** and choose **Save limit**. Leave it blank for unlimited sessions. Each unexpired sign-in uses one slot. Lowering a limit leaves existing sessions active. To free a slot, sign out or revoke a session. A blocked pairing code can be retried before its two-minute expiry.

In a browser or the connected Android library, open **Devices** and choose **Refresh** to see how many players each signed-in device has open. Select **Stop playback** and confirm to release all playback slots for that device. Its players stop at their next server check. The device stays signed in and can start again. If the list changed, reload it and review the new counts. On Android, select a device to see the actions. **Sign out** on another device also invalidates its pairing code. Administrators can use the same controls under a member’s **Devices** in the Dashboard.

Set **Playback limit** and choose **Save playback** to limit simultaneous players separately from sign-ins. Each active player counts. Pausing, closing or ending playback frees the slot. After a lost connection, allow up to 45 seconds before retrying. Lowering a limit affects new starts. Leave it blank for unlimited playback. **Overview** shows the number of active players, including streams still opening or buffering.

On Android, switching away while a title is opening cancels the request. Select the title again when you return. Switching away during connected movie playback saves your position and frees the slot. Returning requests a new slot. If another device signed you out, sign in again to continue.

Upgrade connected clients with the server. Older clients that read stream addresses directly from the media details endpoint need the new [playback API](docs/api.md#connected-playback).

Browser and administrator sessions renew for up to 12 hours. On a trusted Android device, regular members can choose **Stay signed in for 30 days** when signing in or pairing. Leave it unchecked for 12 hours. Check the deadline under **Devices**. Sign in again when prompted. On shared devices use **Sign out** before leaving. See [session renewal](docs/api.md#session-renewal).

Only the local server operator can [transfer ownership](docs/deployment.md#transfer-ownership) with the current owner’s password and an active member account.

## Diagnostics

Use [offline addon inspection](docs/providers.md) for manifest and catalog fixtures. After a release build, run `NUVORA_RUST_BINARY=target/release/nuvora-server bash infrastructure/rust-postgres.sh node tests/library-benchmark.ts` to benchmark imports, indexed searches, live history, Home and the administrator overview. See [measurements](docs/performance.md).

## Appearance

Open **Appearance** in the browser or **Settings → Appearance** on Android. Choose Dark, Light, OLED or inheritance for the active profile.

Choose the default under **Dashboard → Customization → Appearance → Server default theme**. To set a preference or lock for one profile, open **Dashboard → Profiles**, choose the profile and select **Settings → Theme**. To release a lock, choose **Enforce value**, check **Remove this lock** and confirm. Clearing a preference returns it to inheritance.

## Customize Android

Open **Settings** from Home. Existing accounts keep their row and tab order. In each editor, **Apply** saves your edits, **Cancel** discards them and **Reset** prepares the category defaults for review. Managed choices show a lock.

- **Appearance** selects a built-in theme. **Themes and styling** lets you preview colors and typography, save up to 12 named themes and adjust spacing, motion and badges under **Advanced options**. Choose **Background image** for a device-local wallpaper. Blur requires Android 12 or later.
- **Home screen** controls the backdrop and featured row. Continue Watching stays first when enabled. Choose **Add row** for a catalog, saved list, addon, media server, playlist or guide feed. Open a row to rename, move, hide, duplicate or filter it. Up to 40 rows can be saved. Source selection supports up to 12 feeds of the chosen kind. Sorting applies to each combined page as it loads.
- **Navigation** sets the startup page, sidebar position on wide screens and shortcuts, including groups and addon catalogs. Home, Search and Settings remain available. Connected devices use one layout per profile.
- **Live TV and guide** controls programme cells, time scale, channel labels, artwork, starting group or station and switching behavior. The default opens the guide. Artwork previews use programme images. No extra stream is opened.
- **Remote control** assigns taps and holds for Home, TV guide and each fullscreen player. D-pad shortcuts only apply in fullscreen playback with the controls hidden. Hold **Back for five seconds** in the app to clear this profile’s mappings. You can also reset a single screen in the editor.

In **Dashboard → Profiles → Settings**, choose **Metadata provider** or **Source picker order** under **Sources**. Under **Playback segments** set each skip action separately. Use **All profiles** for server defaults or select a profile for an individual preference. **Enforce value** prevents changes until the lock is released. Update both Android and Nuvora Server for these six settings.

In Dashboard open **Settings templates**. Choose settings or copy saved values from a profile. Save the template, review the recipients and apply once. You can also enforce or release locks, clear saved choices or set server defaults. Select **Delete** next to a saved template to remove it. Previously applied settings stay in place. Recipients need their own access to the referenced sources.

## Synchronization on Android

Upgrade Nuvora Server through migration 37. In Settings open **System → Synchronization** to see last contact and pending edits or choose **Sync now**. Open **Home screen** or **Navigation** to edit your [layout](#customize-android). In Dashboard open **Synchronization** for device contact times. Manage playback preferences and locks in **Profiles → Settings**. Offline mode has its own layout and settings.

On connected Android installations, the last accepted edit wins for each ordinary preference. Decoder, display and channel format choices follow the profile. File grants stay local. Managed playback still needs authorization. Cold starts require server access to confirm the profile grant and PIN requirements. Pending changes resume on reconnect.

Saved titles and collections, catalog progress, episode indicators, provider order for matching installations and playlist refresh schedules follow the profile. Resetting progress takes precedence over an older queued checkpoint. The server coordinates scheduled playlist and guide updates across connected devices. Allow WebSocket upgrades to `/api/sync/events` through the HTTPS proxy for prompt updates. Polling provides a fallback.

Use **Dashboard → Connections** to share credentials. Android integrations configured directly on a device remain separate.

Use **Dashboard → Backups** for connected accounts or **Settings → System → Backups and restore** in Offline mode. Both can schedule daily encrypted copies with seven retained by default. These files contain configuration and personal changes. Reconnect sources to fetch catalogs and reimport local files separately. See [backup and recovery](docs/backups.md) before choosing a storage location.
