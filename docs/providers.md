# Sources and Nuvora Addons

See [managed provider routing](family.md#managed-connections) for shared and profile-only connections. The Android adapters below describe Offline integrations. A connected profile can also use supported Android adapters with administrator-approved Direct connections. Configure these under Server connections.

## Managed refreshes

On a server-managed library, a refresh validates a complete listing before publishing changes. New, unique catalogs can skip staging. Small edits can update individual entries. Each profile retains its own permissions, selection, playback state and comparison records. Existing libraries need one successful comparison baseline. A server that returns a strong M3U ETag can answer subsequent checks without sending the file. Xtream still sends its full selected sections.

Jellyfin, Emby and Plex request pages of up to 500 items. Once a total is known the importer can read two pages at a time. It follows smaller advertised page sizes sequentially. On a recoverable error it retries sequentially at 100 entries per page. A retry delay above 60 seconds fails this refresh. Failed authentication, changing totals, repeated pages and incomplete transfers leave the prior publication in place. A bounded Plex endpoint can still send a complete section in one response. Missing totals limit the server's ability to distinguish a final short page from a provider silently cutting off its listing.

See [library import measurements and diagnostics](catalog-performance.md#library-imports-on-schema-54) for storage, timing and monitoring.

## Managed downloads

Use [Dashboard Connections or Android Server connections](family.md#managed-connections) to index cloud downloads for a profile. Choose AllDebrid, Premiumize or TorBox and enter an API key. In Full proxy and Server-managed the server reads supported video files and classifies names containing a season and episode such as Harbour.2024.S02E03.mkv as episodes. Each refresh reads up to 100,000 videos per connection, with limits of 500 Premiumize folders and 10,000 TorBox downloads. A failed read leaves the existing index in place. A successful empty listing clears the connection’s indexed titles. The server asks for a fresh file URL when starting playback. Refresh the connection if a file has moved or changed. Server-managed returns that URL to the device and requires explicit administrator approval.

Real-Debrid and custom feeds still index the download URLs in the feed. A refresh may be needed after a URL expires. All download integrations use existing files and require authorized access.

## Android debrid services

[Link a personal account](../README.md#watch-debrid-cloud-files-on-android) to browse existing cloud files. The adapters use these provider contracts.

| Service | Account and authorization | Cloud browsing and playback |
| --- | --- | --- |
| [Real-Debrid](https://api.real-debrid.com/) | Open-source device OAuth, user-bound client credentials, token renewal, user ID, username, account type and expiry | Page downloaded entries in `/rest/1.0/torrents`. Read `torrents/info`, pair selected files with links in order and call `unrestrict/link` on the chosen link. Mismatched file and link counts are rejected. |
| [AllDebrid](https://docs.alldebrid.com/) | Personal bearer key, username, trial or premium status and expiry from `/v4/user` | Read ready entries from `/v4.1/magnet/status`, flatten the nested paths from `/v4/magnet/files` and request `/v4/link/unlock` for one file. Delayed links require a later retry. |
| [Premiumize](https://www.premiumize.me/api) | Personal bearer key, customer ID and premium expiry from `account/info` | Follow `folder/list` from the root. Recheck ID, name and size through `item/details` when opening a file. |
| [TorBox](https://api.torbox.app/openapi.json) | Personal bearer key, user ID, plan and expiry from `user/me` | Page cached entries in `downloads/mylist`. Use the torrent, Usenet or web download `myitem` and `requestdl` endpoints. Skip quarantined entries and flagged infected or zipped files. The link request requires the API key in its HTTPS query. |

Nuvora displays service names and retains a one-way account binding to verify renewed credentials and separate resume positions. The encrypted account record omits the provider account ID and username. Catalog searches check cloud files on demand. Streaming addons are configured separately.

The combined view previews up to three entries from each enabled account’s first page. Open an account to page through 20 entries at a time. Real-Debrid and TorBox page on the service. Other listings and individual file lists are paged on Android after a bounded read. The client limits responses to 4 MiB, 60,000 JSON values and 24 nesting levels. A very large directory can exceed those limits. Up to 32 directory levels are retained for Back.

Playback requires a direct HTTPS link, a supported media format and provider permission. Redirects and cross-origin HLS children are refused. Provider availability, plan restrictions and link lifetimes vary. If a request is throttled, the client waits for the numeric retry interval or one minute by default. Choose another account or retry later. Cloud browsing never creates transfers, extracts archives or imports playlists. Only individually linked files participate in [unified matching](#android-video-metadata). [Verification results](platforms.md#android-debrid-checks) distinguish demo data from live accounts.

## Android media servers

The Android adapter supports personal video libraries. Use the root HTTPS origin with a certificate trusted by Android, for example `https://movies.example:8920`. Use a dedicated hostname for a reverse proxy. Android adds the Emby API prefix itself. HTTP is available after a warning on manual connections. Proxy subpaths, redirects, Plex Relay and media on other origins are unsupported. Each request uses the selected account. A failure in one connection leaves other connections available.

- **Jellyfin** uses [local discovery](https://jellyfin.org/docs/general/networking/) and the [Jellyfin API](https://api.jellyfin.org/). Android sends a MediaBrowser authorization header and reads the signed-in user’s views and items.
- **Emby** uses its [UDP discovery](https://dev.emby.media/doc/restapi/Locating-the-Server.html), [user sign-in](https://dev.emby.media/reference/RestAPI/UserService/postUsersAuthenticatebyname.html) and user-specific items under `/emby`. Both systems negotiate playback through PlaybackInfo and report start, progress and stop with the source and play session IDs.
- **Plex** uses [link codes](https://support.plex.tv/articles/203395277-connect-app-to-your-plex-account/) and HTTPS connections advertised by the linked account. Manual setup accepts an existing authorized server token. The [server API](https://developer.plex.tv/pms/) supplies sections, metadata, video parts, transcode decisions and timeline updates. Select the connection for the correct Plex user. There is no Plex Home user switcher.

Discovery runs on request. UDP broadcasts use port 7359 and wait up to two seconds. Suggestions preserve the advertised scheme and port. Check the actual domain and port. Network isolation, Android local network controls or a server without a trusted certificate can prevent discovery or connection.

Browse movies and individual episodes in pages of 40. Plex supports movie and show sections. Android selects the first compatible media source or first Plex version. Multipart Plex videos and non-video libraries are outside this adapter. Each library can save up to 32 connections. Metadata responses are limited to 4 MiB each. Direct video needs range support for seeking. Transcoding requests HLS and requires provider permission, working server codecs and any subscription required by that provider. If playback fails, go back and choose the other method.

Progress belongs to the provider. Android reads it again when selecting a title and sends updates during playback, on pause and on exit. Server thresholds can ignore short clips and early stops or mark a nearly finished title watched. The client does not queue offline reports. Provider titles appear in **Media servers** and, after refresh, **Playback sources**. They remain outside Nuvora playlist search, history and Home shelves.

## Direct media

The M3U adapter reads a UTF-8 byte stream and yields individual source records. Preserve the provider identifier and group. Map radio flags, series paths, live paths, positive durations and common movie extensions in that order. Treat unclassified streams as live. Use `packages/providers/direct.ts` to validate browser playback addresses. A valid client URL does not authorize an outbound server request.

Only import authorized lists. Direct playback may expose tokens to the device and local process list. Do not include real addresses in diagnostics. Provider URL changes currently create a new library entry.

## Android recording formats

Viewers can record channels they can watch. A normal M3U entry is enough.

```text
#EXTINF:-1 tvg-id="local-news" nuvora-connections="1",Local news
https://media.example/live/news.m3u8
```

Nuvora ignores older recording flags. Server migration 42 removes the separate recording permissions. Profile access, source availability, playback limits and device storage limits still apply.

Android inspects the stream when recording or starting timeshift. When a channel lists an HLS alternative, capture prefers it. Otherwise capture uses the primary address. The live player’s format choice stays independent.

| Input | What Android saves |
| --- | --- |
| MPEG-TS | Clear 188-byte transport packets, including embedded audio and captions. Device time provides a fallback when the programme clock is absent. A reconnect can leave a gap. |
| HLS | Media playlists and master playlists with MPEG-TS or fragmented MP4 segments. Separate audio and WebVTT playlists in the selected variant’s groups are supported. |
| MPEG-DASH | Single-period clear fragmented MP4 with separate initialization and media files. SegmentTemplate and SegmentList can provide the segment index. The recorder selects one video representation and one audio representation per audio adaptation set. |

**Recordings → Quality and storage** selects the highest advertised resolution up to the preference. If all exceed it, capture uses the lowest available resolution. **Best** uses the highest. The setting does not transcode single-quality streams.

Use HTTPS on one origin for manifests and media, with continuous sequences. Each manifest can be up to 512 KiB with up to 4,096 segments per capture window. Each segment can be up to 32 MiB and 30 seconds. The recorder takes up to eight separate audio tracks and eight HLS subtitle tracks. It does not follow redirects, keys, byte ranges, changing initialization maps or source discontinuities. DRM, DASH subtitles and open-ended timeline repeats are unsupported.

## Provider connections

The Android Xtream adapter copies a positive `user_info.max_connections` into generated M3U entries when you import or refresh. Refresh when your subscription changes. The value is a capacity, independent of a provider’s momentary count of active connections.

Set `nuvora-connections="2"` on each authorized extended M3U `#EXTINF` entry for a two-stream subscription. Supply the actual positive decimal limit (up to six digits). Missing, zero and malformed values give no declared capacity. The limit cannot raise an administrator’s playback limit.

Nuvora Server counts live streams by configured connection across assigned profiles. Separately configured connections have independent allowances even when they use the same address or relay. Personal playlists separate reservations by playlist and origin. When a playlist is selected, its authorized membership determines the entry limit. Without a selection, duplicate entries retain the smallest declared limit. Playback, including replay, counts across sessions. A reservation keeps its limit through a playlist replacement. Portal references share one slot per account. Android Offline also counts scheduled readers and Multiview together.

Nuvora cannot count other applications, unrelated accounts, aliases of a provider host or independent standalone installations. The provider remains authoritative. Never declare a higher limit than the subscription permits.

## Live channel artwork

The Android importers recognize `tvg-logo` on M3U entries, `stream_icon` and `cover` on Xtream entries and `logo` on portal channels. Use direct, absolute HTTPS image URLs without embedded user information or fragments. Relative paths and images requiring provider cookies, custom headers or redirects are unsupported. A missing image leaves the channel usable. See [channel logos](../README.md#set-a-channel-logo).

## XMLTV programme artwork

Inside a `<programme>` element, supply a direct child such as `<icon src="https://images.example.org/episode.jpg"/>`. Android keeps the first supported absolute HTTPS link up to 2,048 characters. Escape ampersands as `&amp;` in XML. A channel-level icon has no effect on a programme.

The client accepts PNG, JPEG and WebP files up to 2 MiB and 4,096 pixels on each side. Redirects, fragments, embedded user information and provider authentication headers are unsupported. Android contacts the host when you focus a programme on a wide guide or open details, revealing the device address and any token already in the link. Nuvora session cookies stay on the account connection. Treat image URLs as private.

Connected guides also check the profile’s enabled library for an unambiguous poster if the programme image is missing or fails. The lookup stays inside Nuvora Server. Android falls back to the channel logo or an initials badge when logos are enabled.

## Episode order

For an episode path or on-demand video, supply all three attributes in the extended M3U record.

```text
#EXTINF:1200 series-id="coast" season="2" episode="3",Arrival
https://media.example/series/71.mp4
```

Use a stable series ID of 1–128 ASCII letters, digits, dots, underscores or hyphens. Season accepts 1–4 decimal digits and episode accepts 1–5. Zero is allowed. Ordering is numeric across enabled playlists with the same stream origin and series ID. A duplicate number counts as one slot. Missing or malformed identifiers leave the entry playable without inferring order from its name.

Android generates the three attributes for Xtream seasons from the subscription username and series ID (hashed together), the selected season and the provider’s `episode_num`. Refresh existing imports to add them. A changed stream URL still creates a separate media record.

## Playback markers

Android uses the [TheIntroDB v4 media endpoint](https://theintrodb.org/docs) for seekable catalog titles with a known duration and supported public identifiers. A request sends the IMDb or TMDB ID, runtime in milliseconds and applicable season, episode and TVDB episode ID. The service sees the device IP address. Nuvora keeps account information and playback links out of the request. This public lookup needs no API key. Turn all four playback segments off to prevent requests.

Android keeps up to 128 responses in memory for 24 hours, with 15 minutes for missing results. It observes rate limits and ignores conflicting ranges, wrong episodes and out-of-bounds markers. The player remains usable when metadata is missing. Named chapters take precedence over overlapping results. Choose each action separately in Playback defaults. Automatic skipping runs once per range during playback. Dashboard administrators can set or enforce each action under **Profiles → Settings → Playback segments**.

The Android player reads visible Media3 chapters. It recognizes the English chapter titles `Recap`, `Previously on`, `Preview`, `Next time`, `Intro`, `Opening credits`, `Opening titles`, `Credits`, `End credits` and `Closing credits`, ignoring letter case. Use the chapter end or a following chapter start to delimit each section. Final credits may end at the known media duration. An intro never skips to the end of the video. Ambiguous names, hidden markers and unusable ranges do not generate buttons.

## Xtream live playback

Android checks a linked Xtream account’s advertised output formats when tuning. It only constructs alternatives for the matching provider, account and numeric live channel. A first lookup has 1.5-second connect and read timeouts. Successful results last 15 minutes. A failed check leaves any imported alternatives available and can retry after one minute. A connected player can use formats supplied by Nuvora Server without a local account link.

## Android DASH and format selection

Android plays clear HTTP or HTTPS `.mpd` manifests, including links with query strings. For extensionless DASH, put `#KODIPROP:inputstream.adaptive.manifest_type=mpd` or `#KODIPROP:mimetype=application/dash+xml` between the channel metadata and the URL. No DRM licenses are requested. See [Android recording formats](#android-recording-formats) for DASH capture limits.

For a channel with more than one delivery format, optional Nuvora M3U attributes `nuvora-mpd`, `nuvora-m3u8` and `nuvora-ts` supply alternate addresses on the same origin. In this example, Automatic tries MPEG-TS first and falls back to the original HLS link if that attempt fails.

```m3u
#EXTM3U
#EXTINF:-1 nuvora-mpd="https://media.example/news.mpd" nuvora-ts="https://media.example/news.ts",News
https://media.example/news.m3u8
```

Refresh the playlist after updating the app and, for connected mode, Nuvora Server. The primary live player lists the declared formats under **Playback options → Stream type**. Changing formats keeps the same channel and history. Changing the set of addresses in the playlist can create a new channel entry.

## Xtream radio

The Android adapter recognizes [`stream_type: radio_streams` in `get_live_streams`](https://github.com/Dispatcharr/Dispatcharr/releases). It also accepts `stream_type` set to `radio` or an explicit `is_radio` or `radio` flag set to `1` or `true`. Channel and group names alone never establish the type. The Radio browser needs an unfiltered live catalog and matching numeric category IDs in `get_live_categories`. Missing markers or unmatched categories can leave it empty.

The importer requests the chosen live category again, emits `radio="true"` for stations and uses the numeric stream ID as the provider ID. Playback uses the same encoded HTTPS live path and output format as TV. Direct source overrides, station archive tags and alternate hosts are ignored. Dedicated radio APIs and providers that return only custom audio URLs remain unsupported.

## Xtream catch-up

The Android adapter reads the [archive flag and retention](https://iptvblog.net/guides/catch-up-tv-timeshift-for-operators) on live streams. It requires `tv_archive` enabled and `tv_archive_duration` from 1 to 365 days. Import preserves these as `catchup="xc" catchup-days="3"` with `nuvora-zone` set from `server_info.timezone`. A missing time zone defaults to UTC. Use a time zone recognized by both Android and the server.

Android accepts a direct HTTP or HTTPS path of the form `/live/{user}/{password}/{id}.m3u8` or its `.ts` equivalent. It constructs the [Xtream timeshift path](https://github.com/worldofiptvcom/xtream-codes-api-documentation/blob/master/XTREAM_CODES_API_DOCUMENTATION.md#timeshiftcatchup-streaming) on the same origin. It formats the corrected start in the provider time zone as `YYYY-MM-DD:HH-MM` and rounds the interval outward to whole minutes. The path contains private credentials.

This implementation ignores arbitrary catch-up templates, alternate hosts and query-based archives. Synthetic HLS playback has been tested. Provider-specific formats, real archive coverage, repeated local times at daylight saving transitions and MPEG-TS archive playback need separate verification.

## Stalker / MAG live TV

For shared live channels, choose **Dashboard → Connections → Add connection → Stalker Portal (MAG)**. Use the exact API endpoint and a registration authorized for Nuvora Server. The server verifies the profile on connection tests, catalog refresh and playback. It retains provider group order and channel references and can match an optional XMLTV feed. A single login and catalog download serve all assigned profiles during a refresh. One stream can use the connection at a time. Full proxy requires NUVORA_ORIGIN. The login cookie and bearer go only to the configured portal endpoint. The media host must accept a fresh playback URL without additional headers.

The managed adapter accepts up to 10,000 genres, 200,000 live channels and a 64 MiB uncompressed channel response. A partial response fails refresh. No alternate portal paths or simulated device identities are tried. Verify provider compatibility before sharing a connection.

The Android device adapter targets the [documented MAG portal actions](https://github.com/worldofiptvcom/xtream-codes-api-documentation/blob/master/XTREAM_CODES_API_DOCUMENTATION.md#5-mag-portal-api-portalphp). Ask your operator for the exact HTTP or HTTPS endpoint and a registration authorized for Nuvora on this device. A browser landing page such as `/c/` is insufficient. Some operators require other forms of authorization, including [login and device binding](https://wiki.infomir.eu/eng/ministra-tv-platform/ministra-installation-guide/faq/how-to-organize-the-access-to-the-portal-by-login-and-password).

- Android identifies itself as Nuvora, sends the registered MAC cookie to that endpoint and verifies the returned profile using the session bearer. A supported profile has a positive ID, a matching MAC and status zero. Explicit expiry or blocking stops access.
- The live catalog needs numeric genre and channel IDs, `tv_genre_id` and a channel command. The first release handles `get_genres` and `get_all_channels` with an array in `js` or `js.data`. A reported channel count must match the full response. Restricted entries are omitted. Use `xmltv_id` for guide matching, with the channel ID as fallback.
- Each play authenticates again, checks for the channel in the selected category and uses `create_link`. The result must use HTTPS or the configured HTTP portal origin, optionally prefixed by `ffmpeg `. Android strips that prefix and passes the URL to Media3. It never executes a command. Nuvora Server streams the channel array and checks the final count and any provider error before requesting a link. The server still downloads the full list for each tune, so provider latency and list size affect startup.
- A server-connected library can show titles imported on Android on another device. Playback, refresh and provider browsing require the importing device’s saved registration. After clearing its app data you must import again. A new import creates an independent playlist identity.

The integration has been exercised against a synthetic HTTPS portal. Real deployments, provider-specific authentication, redirects, hardware-bound clients, custom playback headers, VOD, series and catch-up remain outside the verified scope. Never reuse another device’s registration.

## Offline addon inspection

Run the following command at the repository root.

```sh
npm run addon -- tests/fixtures/manifest.json tests/fixtures/catalog.json
```

The example reports one accepted item, one duplicate and one rejected item. Each input must be local JSON up to 1 MiB. The optional catalog accepts at most 10,000 rows. Nuvora reads data only and runs no plugin code.

This subset follows the Stremio SDK [manifest](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/manifest.md) and [metadata](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/meta.md) formats. Resource checks consider type and identifier prefixes. Keep provider IDs scoped to the source. Never combine unrelated titles solely by name.

## Android addon compatibility

Follow the [installation guide](../README.md#use-nuvora-addons-on-android). The Android client implements the HTTP and HTTPS transport in the [Stremio protocol](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md). The [official SDK check](platforms.md#android-addon-checks) uses local synthetic media identifiers.

For server-managed addons with direct HTTPS video, Android can detect HLS or DASH from the response type even when the link has no file extension. It follows up to four HTTPS redirects and allows separate public HTTPS delivery hosts on port 443 without forwarding login headers or cookies. A delivery host that resolves to loopback or a private network may prevent playback even when the playlist loads. Try another source. Nuvora does not change your DNS or routing. The picker prioritizes links marked web-ready without custom headers and reports recognized IP refusals when no links remain.

| Resource | Android behavior |
| --- | --- |
| [Manifest](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/manifest.md) | Direct HTTP or HTTPS URL ending in `/manifest.json`. A configured path is supported. Use a dotted ID, name, three-part version, types, resources and catalogs. Include an empty catalog array for resource-only addons. Long resource declarations have their own types and optional prefixes. Short names inherit manifest restrictions. |
| Catalog | The catalog array can declare a feed without a separate catalog resource. Android sends declared extras as encoded path arguments, with multiple options joined by commas up to the declared optionsLimit. Search, required fields, option lists and `skip` are supported. Skips count raw entries, including duplicates and rejected records. |
| [Metadata](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/meta.md) | Exact type and ID, title, description, release information and video list. Episode selection uses the video ID. TV uses the channel ID. The catalog preview remains available when metadata fails. |
| [Stream](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/stream.md) | HTTPS URLs or same-origin HTTP URLs from matching handlers or metadata videos. Use canonical lowercase hosts. Selected media can follow up to four HTTPS redirects. For locally installed addons, HLS variants, keys and segments must use the selected origin or a successfully resolved origin for this playback. Playback support depends on Media3 and the device. |
| [Subtitles](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/subtitles.md) | Video-ID lookup and inline stream lists with language, URL and optional label or ID. Android checks UTF-8 WebVTT, SRT, ASS and SSA text or binary PGS/SUP display sets before rendering. Supply format, forced and SDH metadata when available. |

Home and Search combine enabled personal installations in saved order with Dashboard assignments in connection order. In Automatic mode, metadata uses the earliest matching provider and fills gaps from later providers and Cinemeta for IMDb titles. Custom title IDs retain the source namespace locally. Requests use the original publisher video ID. Inline video streams take precedence over a stream lookup. For other videos the source picker checks the stream declaration against the media type, video ID prefix and import settings. A compatible stream provider can still report no matches for a particular title. Subtitle, catalog, metadata and Live TV support alone do not add a movie or episode source tab. Unsupported torrent, external browser, YouTube and unsafe header results are labeled. Existing debrid accounts and addon-resolved HTTP links use their usual playback paths.

Dashboard **Profiles → Settings → Sources** supports metadata selection and source ranking. The editor checks enabled assignments and addon declarations separately. Subtitle-only and TV-only addons do not appear in the video ranking list. A temporarily unavailable addon retains its saved place. Referencing a provider never grants access. On Android the active title still needs to match the provider’s declared types, prefixes and enabled imports.

Check the configured manifest’s catalogs array for individual feeds. A catalog handler with no listed catalogs supplies no rows. Global Search uses movie and series catalogs that declare a search extra and require no other input beyond pagination. Other types remain available on Home or in the addon browser. A TV stream or metadata handler alone cannot supply a channel list. Home includes enabled default catalogs of any type that require no additional input. Custom types such as `other` open the addon browser with the original publisher ID and video list. Assigned catalogs are also reachable through Browse catalogs in Server connections. A linked M3U URL or a TV catalog enables the Live TV control.

For a new catalog play or resume, Android ranks fresh, playable results by the current profile’s source order. Each provider keeps its own result order. Cached matches alone never start playback. A lower-ranked result waits until the three-second deadline measured from the user action, unless all checks finish sooner. Checks that are still running can supply the first playable result after the deadline. A separate 45-second deadline covers initial picker work from the user action, including setup and time waiting for a free worker. At expiry the picker retains playable matches and offers a retry. The first round includes up to three uncached Xtream editions per playlist. If the picker stays open, it automatically checks the rest across all playlists, even when you view just one tab. Two workers rotate through playlists. Each remaining check gets up to 45 seconds and a free worker immediately takes the next edition. These results cannot start playback on their own. The count next to **Checking…** tracks the versions left in the selected tab. Focus or tap an empty tab to see whether it is still checking, found no matches, timed out or could not finish. Dismissal or refresh cancels outstanding checks. **Show sources** stops automatic selection for this request, including after a refresh. Selecting a result still uses the normal authorization and stream-opening path.

When you use **Play next** or autoplay from the catalog, Android requests fresh results for the next episode. It checks the addon identity, the publisher’s `bingeGroup` when supplied and release details from the stream label and filename. A detailed release filename takes priority over the description. The comparison allows changes to episode numbers, title spelling, file sizes, bitrates and seeder counts. The addon label still distinguishes different mirrors. If the addon provides no group, a resolution alone is insufficient. Playlist matches use the playlist or connection, series and category when available. Media server matches use the server, library, series and available track details.

The player remembers this choice for the current playback session. It never saves a playback URL for reuse on the next episode. Only a single matching playable result from a completed lookup can start automatically. Android keeps the picker hidden until the selected source fails or returns no unique match. Select **Show sources** during the check to open the results collected so far. Once the picker opens, a late result cannot start playback. A manual selection becomes the reference for the next episode.

The [Stremio guide protocol](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/epg.md) uses TV catalogs with a date extra and the epgProvider hint. Android pages through large channel lists and requests schedule blocks for the visible channels. It fetches the UTC dates covering the visible grid, checks start and end times and tunes by channel ID. The guide index keeps opaque channel keys. Optional M3U links add live entries to the same playlist. Reopen the playlist to refresh the channel list. Schedules refresh on date changes and after 15 minutes while polling. The source picker and live stream lookups allow 20 seconds for an addon stream response. If the first supported link fails to start, Android tries up to two more links in provider order, releasing the previous slot first. Recording, catch-up and timeshift are unavailable for addon channels. Artwork uses the existing trusted image hosts.

Each library supports 12 personal installations. Manifest responses are limited to 128 KiB. Resource JSON and subtitle files are limited to 1 MiB each. JSON permits at most 24 nesting levels and 60,000 values. A catalog page can contain up to 10,000 rows. The screen builds 20 choices at a time. Each handler contributes at most 100 distinct stream links. Android accepts up to 500 entries per subtitle list. The separate pre-play addon browser shows up to 500 combined choices.

When opening a movie or episode with a known video ID, Android fetches matching personal and assigned subtitle lists in the background. Inline results are available immediately. The player groups embedded and addon tracks by language and numbers otherwise identical choices. It downloads only a manually chosen file or a match for the preferred language. An unavailable or invalid automatic match can fall through to two more matches. The selected subtitle type order applies within the preferred language. A supported embedded track wins a tie. A higher priority match can replace the first automatic choice once in the first five seconds. Manual choices and external documents take precedence. **Forced only** and **Off** keep addon files out of automatic selection. **Automatic** uses the text language requested by Android when available.

For manifests, resource requests and subtitle downloads, Android uses five-second connection and read timeouts and checks elapsed time between reads. It limits each origin to 60 such requests per minute on the device. A failed addon may delay results until timeout. Back cancels the pending selection. A failed manifest update leaves the last working installation intact. Check the last successful request and retry with **Check for updates**.

Nuvora never joins a peer network. A torrent hash or magnet link alone cannot play. An addon can return a resolved video URL under the normal HTTP and HTTPS rules, even if the response also contains a hash.

Redirects for manifests, resource requests and subtitles, query-based manifest credentials, embedded user info, arbitrary headers, legacy transports, torrent playback, archive extraction, executable extensions, file-hash-only subtitle searches and player or library event reporting are outside this subset. Configure private links on the publisher’s site. Keep credentials out of display names. See [the security guide](../SECURITY.md#nuvora-addons).

## Android media folders

Android treats each selected tree or network folder as an independent read-only source. A scan includes subfolders and indexes the following extensions, ignoring case.

- Video containers include MP4, M4V, MOV, MKV, WebM, AVI, TS and M2TS.
- Audio containers include M4A, MP3, AAC, FLAC, WAV, OGG and Opus.

These extensions determine visibility. The device and Media3 must support the actual streams for playback. No server transcoding, playlist expansion or sidecar import runs during scans. The [device results](platforms.md#android-media-folder-checks) list tested formats.

**Device and USB** use [Android document trees](https://developer.android.com/training/data-storage/shared/documents-files). The system must support folder selection and persistable read access. Android can restrict roots and protected directories. Some providers supply non-seekable streams. Seek and resume require a readable stream at the requested offset. Re-select a folder after permission loss. A different volume or document ID can create a new source.

**SMB on Android** uses [SMBJ](https://github.com/hierynomus/smbj) with SMB2 or SMB3, signing required, NTLM credentials and port 445 by default. Specify a share and optional subfolder. DFS, guest access, SMB1 and Kerberos-only shares are outside this adapter. The scanner skips reparse points. Set up a read-only account on a private network. [Server-managed shares](family.md#server-smb-shares) use the Rust SMB reader with signing, private addresses and TCP 445.

**WebDAV** requires a direct HTTP or HTTPS URL, anonymous access or HTTP Basic authentication and [Depth 1 PROPFIND](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1). Each collection must return a UTF-8 207 response with its own entry, direct children, successful resource types and ideally file lengths. The client accepts absolute paths or same-origin links. Redirects, embedded credentials, query strings, path traversal, DTDs and responses over 8 MiB fail the scan. Reads use GET. Seeking needs byte ranges with a matching 206 response.

Each scan accepts up to one million entries, 8,192 characters per document ID or relative path and 1,024 per name. Cancellation takes effect between operations. A blocked provider read can delay the next scan. A completed scan replaces the previous listing. Matching document IDs or network paths and reported file sizes keep resume points. Moving, renaming or resizing a file can change its identity. Replacing a file with another of the same size at the same path can retain its position. Select **Play from beginning** to start over. Overlapping roots keep independent positions.

## Android video metadata

[Playback sources](../README.md#choose-a-version-on-android) matches movies separately from episodes. A recognized external ID from a provider, M3U `tvg-id` or filename tag such as `[tt1234567]` takes precedence. Use individual episode IDs for IMDb and TVDB. Series IMDb IDs require coordinates, for example `tt1234567:2:1` for season 2, episode 1. A series ID reused on several episodes can group the wrong files. Use **Correct match** to fix the affected versions.

Without such an ID, automatic grouping requires a normalized title and release year. Episodes also need a series year, season and episode number. For example, `Harbour (2024) S02E03` and `Harbour.2024.S2E3.mkv` match. Different years, missing years and unrecognized words after the year stay separate. Distinct works sharing the same normalized name and year can require a manual split. Android does not translate between ID systems. Assign a common ID to connect different identifiers or to replace a name match. Custom labels only group items locally.

| Service | What to enter in Metadata providers | Lookup and result |
| --- | --- | --- |
| [TMDB](https://developer.themoviedb.org/reference/movie-details) | API read access token | `tmdb:42` for a movie or `tmdb:42:1:3` for [series 42, season 1, episode 3](https://developer.themoviedb.org/reference/tv-episode-details). A name match must return one exact title and year on a single results page. Fetches a title, overview and poster or still when available. |
| [TheTVDB](https://github.com/thetvdb/v4-api/blob/main/docs/swagger.yml) | v4 key and subscriber PIN if required | `tvdb:42` selects the extended movie or episode record. Android signs in for the lookup and reads the name, overview, image and available series ID. |
| [Fanart.tv](https://api.fanart.tv/) | Project API key | Uses a TMDB movie ID or the series ID returned by a TVDB episode lookup. Tries a poster, then background art. The original metadata service image is the download fallback. |
| [OMDb](https://www.omdbapi.com/) | API key | Looks up an exact IMDb movie or episode ID when no licensed IMDb gateway is configured. Reads title, plot, rating and available poster. |
| [IMDb](https://developer.imdb.com/documentation/api-documentation/sample-queries/title-name/) | HTTPS origin of your licensed gateway and its bearer token together | A title ID such as `tt1234567` requests title text, year and aggregate rating. Android checks the returned ID and title type. |

The IMDb option requires an independently operated gateway authorized for the data. Supply a bare HTTPS origin, without a path. The gateway must accept a JSON `POST /graphql` with `Authorization: Bearer …` and a `query` string for `title(id: …) { id titleType { id } titleText { text } releaseYear { year } ratingsSummary { aggregateRating } }`. Return the GraphQL result under `data.title`. Keep upstream signing credentials on that gateway. Nuvora ships no gateway or data license.

Use the services only with permission to display and cache their data. Check [TMDB attribution](https://developer.themoviedb.org/docs/faq) and each provider’s terms before distribution. The language setting accepts `de` or `de-DE` and defaults to `en-US`. It selects the TMDB locale and preferred Fanart.tv language. Blank fields retain credentials and a dash clears a field. Saving clears the metadata cache. Resetting provider settings also restores the default resolution preference.

Lookups run on request with at least two seconds between starts in each library. If a provider fails, check credentials, quota and ID before trying again. A failed lookup leaves the earlier record available. Android keeps up to 100 encrypted records per library, each up to 512 KiB including one compressed image. Refreshing a source list does not refetch images or descriptions.

Jellyfin, Emby and Plex versions use the file IDs returned with each library item. The chooser shows available size, height, codecs, range, audio language, bitrate and subtitle languages when reported. Items without file IDs use default provider playback. Files under a single provider item share its provider resume position. The existing single-part Plex restriction applies. Manual addon selection lists current stream choices. Automatic playback uses the first resolved link for that addon video.

## Android discovery

The Home header and details can use a transparent logo from the active catalog, an addon or a managed provider. Managed TMDB matches with a known type use the [movie images](https://developer.themoviedb.org/reference/movie-images) or [series images](https://developer.themoviedb.org/reference/tv-series-images) endpoint. The server prefers an English PNG and falls back to an unlabelled logo. Fanart.tv can supply a higher-priority logo. If the lookup or image fails, the title stays readable as text.

The default Android catalog reads [Cinemeta](https://v3-cinemeta.strem.io/manifest.json) directly. Catalog filters, typed searches and title IDs go to Cinemeta. Images load from MetaHub and TMDB. Device addresses are visible to these providers. The app accepts the expected catalog CDN redirect, an HTTPS redirect from `images.metahub.space` to the identical resource on `live.metahub.space`, and the episode image redirect to the TMDB image host. Responses are cached by library for three hours and artwork for one day, subject to size limits and eviction.

Watch checks for exact provider IDs or normalized title and year, with season and episode coordinates for series. It sends the video ID to compatible enabled streaming addons and reads the linked, enabled cloud libraries. Each cloud search stops after 100 pages and marks an incomplete lookup. Provider accounts and playback links remain under their existing authorization rules. A title without a year or matching ID may need a manual correction. Use the individual source browsers for ambiguous titles.


[Discover](../README.md#discover-on-android) uses the same account and provider configuration as Playback sources. Opening a chart reads the first page of TMDB’s [weekly movies](https://developer.themoviedb.org/reference/trending-movies), [weekly TV](https://developer.themoviedb.org/reference/trending-tv), [popular movies](https://developer.themoviedb.org/reference/movie-popular-list) or [popular TV](https://developer.themoviedb.org/reference/tv-series-popular-list). Up to 20 distinct entries remain in memory during navigation. Returning from a title reuses that chart. Reopen the chart to refresh it.

TMDB movie, series, [season](https://developer.themoviedb.org/reference/tv-season-details) and episode details request [credits and videos together](https://developer.themoviedb.org/docs/append-to-response). The app shows available dates, ratings, runtime, genres, up to 12 cast members, eight crew credits and one YouTube trailer. An official trailer takes precedence. Missing fields are omitted. Available seasons and episodes come from indexed versions. Refresh metadata on older cached titles to add credits. The existing per-library lookup interval also applies to charts.

Chart playback requires a matching TMDB ID in the index. A similar name or a metadata lookup alone cannot grant access. Use **Correct match** on the source version to assign the movie ID or the show ID with episode coordinates. A series name and year with episode coordinates can also support separate show and season lookups. Without these, Android can still group episodes by a provider series reference or a shared title prefix before an S01E02 marker. Incomplete names can group unrelated shows or use an episode title as a fallback. Grouping by name alone does not merge video versions.

## Android provider transfer

Sign in to the same Nuvora account on both devices. In **Settings → Synchronization** review the provider names. Enabled states and order apply to installed personal addons and unambiguous cloud services. Relink any missing providers. Accounts with several connections to one cloud service need local review.

1. On the source device open **Provider transfer → Save or replace**. Enter a separate passphrase of 12–256 characters. Keep it outside Nuvora.
2. On the second device use **Provider transfer → Unlock** with that passphrase. The device fetches addon manifests, validates static debrid keys, and scans linked network shares. Use a trusted network with access to those providers.
3. Check playlist and guide access. Only matching playlist handles can receive saved M3U, Xtream and XMLTV links. An updated playlist may require a new transfer. Repeat **Save or replace** after changing access details.
4. **Reset** deletes the shared vault. Existing device access, backups and provider grants remain. Revoke compromised credentials with the provider.

Personal addon addresses, static cloud keys, metadata credentials and supported network share details can transfer. Reconnect media servers, Real-Debrid and device-bound portal registrations separately. Android folder grants and managed addons stay outside the vault. Changing the account password does not unlock a saved vault.
