# Playback compatibility

| Surface | Evidence | Still required |
| --- | --- | --- |
| Browser | Chrome on Linux decoded synthetic WebM and segmented H.264 HLS, with 375 and 1280 pixel views | Safari, Firefox, real live streams, mobile devices, advanced codec and subtitle matrix |
| Desktop | Linux CLI played generated WebM headlessly via mpv | Windowed UX, installers, Windows and macOS |
| Android | Debug APK, lint, Robolectric layouts, HTTPS server test and paired API 36 phone and Android TV emulators with Media3 playback | Tablet playback, other OS versions and hardware-specific output |
| NVIDIA SHIELD Android TV | Android 11, ADB D-pad, pairing, Keystore, H.264 HLS and MP4 video, silent AAC HLS decoding, MP4 audio switching and timed text, language defaults, styled SRT and WebVTT files, forced Matroska subtitles, MP4 chapter seeking, intro and credit skips, episode navigation, autoplay and watched status, picture settings, timed frame and caption offsets, playback statistics, pause, resume and activity transitions | Physical remote, system file picker, audible output, panel geometry and live-edge streams |
| Apple | SwiftUI and AVPlayer sources plus XcodeGen targets | Xcode builds, signing, iPhone, iPad and Apple TV tests |
| Server | Native Linux amd64 and arm64 Rust and PostgreSQL 18 checks, beta 4 rollback, signed Samba fixtures | Power-loss recovery and representative NAS load |

## Android launcher artwork

The Android icon uses the Nuvora ribbon on a dark background. The [adaptive icon](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive) has a separate themed silhouette. The [Android TV banner](https://developer.android.com/design/ui/tv/guides/system/tv-app-icon-guidelines) uses the full Nuvora name. Android 7 devices receive density-specific square PNGs. The launcher and activity declare the same 16∶9 banner.

To regenerate the PNGs from the Android ribbon vector and bundled Manrope font, set `NUVORA_SCREENSHOTS` to an empty output directory. Run `./gradlew :app:testDebugUnitTest --tests '*LauncherArtworkTest*' --rerun-tasks` from `apps/android`. Review the two icon layers and copy the five generated `mipmap-*dpi` folders into `app/src/main/res`. The APK check requires a launcher icon, both launcher entry points and a banner on the application and TV activity. The navigation fixture checks the icon and banner reported by the TV package manager. Check the actual Home row on each launcher because launchers may cache previous images.

## Android TV preview channels

On Android TV 8 and later, Nuvora uses [app preview channels](https://developer.android.com/training/tv/discovery/recommendations-channel). Each row is optional. A tap opens details. The separate system [Watch Next program](https://developer.android.com/training/tv/discovery/watch-next-add-programs) has its own eligibility and playback requirements. Nuvora publishes only app channels. For setup see [Android TV Home screen](family.md#android-tv-home-screen).

Use `npm run test:tv -- channels` on an authorized idle Android TV. The isolated test application creates synthetic previews, checks distinct episode stills on Continue watching, Next up and Combined, 640×360 images, matching 16:9 poster and thumbnail fields, native resume positions and private artwork URIs, exercises PIN entry, then removes its rows. The fixture intercepts the Android confirmation request and returns Cancel. Test cards are inserted into unlisted channels without asking the launcher to show them. The test leaves the regular Nuvora installation alone.

For a manual check, enable a row on a test profile, accept the Android prompt and inspect the actual launcher. Check artwork after reboot and after an update. Dismiss a card with the remote, open Nuvora again and verify it stays off that row. Try a different profile, remove the channel and revoke access from the Dashboard. A disconnected TV can learn about revocation only once it reconnects. Check third-party launchers separately.

## Android playback output

Run `npm run test:tv -- output` on an idle, authorized Android 10 or later TV with the [hardware setup](#android-tv-hardware-test). Expect short HDMI interruptions during mode changes. The test needs FFmpeg with libx264, libx265, libvpx-vp9, libaom-av1, AAC, AC-3, E-AC-3, DCA and TrueHD encoders. It uses synthetic patterns and silent audio. See [startup measurements](performance.md#android-playback-startup).

The output suite includes a generated 10-bit HEVC clip with synthetic HDR10+ Profile A metadata. It requires a 10-bit libx265 build. Verify the codec and video format independently from the display and decoder lists. The test samples only the generated video surface with PixelCopy and checks for motion after opening Playback options. That cannot verify the signal at the HDMI output.

Run `npm run test:tv -- xtream` to check a progressive MP4, an HLS movie with MPEG-TS segments, a DASH episode with MP4 segments, live stream switches, repeated menu opens and picture updates.

The output suite reads the active Android display mode, decoder name, rendered frames and AudioTrack encoding during each play. Check the requested and active modes separately. Each exit should clear the request and restore the original mode. A standalone test inserts an unavailable first decoder into a separate test player and waits for recovery using a real AVC decoder.

For physical checks, enable each [output preference](../README.md#match-the-display-and-choose-decoders-on-android) in turn. Test 23.976 and 24 fps, a speed change, an adaptive stream, a missing resolution, audio route changes, picture-in-picture and app switching. Compare Android statistics with the display’s input information and the receiver’s reported codec. Use authorized HDR10, HLG and Dolby Vision clips and an audible channel test. Verify an SDR display and a device without passthrough. Reopen after a process restart and check Reset in both libraries.

### Shield output matrix

The Android 11 SHIELD started at 3840 × 2160 and 59.940 Hz. The attached display reported HDR10. Android listed Dolby Vision, HEVC HDR10, VP9 HDR and VP9 HDR10+ decoder capabilities. The initial standalone and connected checks used synthetic SDR clips. A codec listing alone cannot establish HDR output.

| Synthetic input | Observed Android output |
| --- | --- |
| 640 × 360 10-bit HEVC with synthetic HDR10+ Profile A | NVIDIA HEVC decoder, source profile detected, display reported HDR10. No external HDR signal measurement. |
| 1920 × 1080 HEVC at 24 fps with AC-3 and AAC | NVIDIA HEVC decoder, 1920 × 1080 at 24 Hz, AAC to PCM-16 after switching |
| 640 × 360 VP9 at 25 fps with E-AC-3 and AAC | NVIDIA VP9 decoder, 3840 × 2160 at 25 Hz, AAC to PCM-16 after switching. The display has no 640 × 360 mode. |
| 320 × 180 AV1 with AAC | No compatible video decoder. The player stopped with a warning and left the progress revision unchanged. |
| H.264 with separate AC-3, E-AC-3, DTS and TrueHD fixtures | NVIDIA AVC decoder. Android reported the corresponding encoded AudioTrack for each fixture at the original mode. |
| H.264 with AC-3 and AAC, passthrough off | AAC to PCM-16. The software preference still allowed NVIDIA AVC. |
| H.264 with only AC-3 and refresh matching enabled | The player stayed at 3840 × 2160 and 59.940 Hz with AC-3 still selected after 12 seconds. |
| AVC with an unavailable first decoder, standalone test player | Initialization failed for the injected candidate. The NVIDIA decoder then rendered at least 24 frames. |

The initial mode-switch trials lost the only AC-3 or E-AC-3 track during HDMI renegotiation. Even returning to the prior mode could leave the running player without sound. The player now avoids a disruptive switch when encoded sound has no compatible alternative. Try **Seamless only** and reopen the title if a receiver fails to reconnect.

The test checks Android APIs and frame counters. No external HDMI analyzer, receiver readout, audible signal, physical remote, phone, tablet or second TV was used. Successful AV1 decoding, HDR output, Atmos, other hardware and sustained playback on real networks remain unverified.

## Manual pairing

In Android, enter an invalid code or password twice against a disposable server. Confirm the login mode, address, username and masked input stay in place, the failing field receives focus and editing it allows a retry. Repeat for a protected Offline profile. Failed submissions should leave no persisted draft. Check the HTTP warning with a hostname and a private IP before sign-in or pairing. Cancel it and verify all fields remain editable. Reject embedded user info, paths on server origins and unsupported protocols. Repeat with an HTTP provider and guide URL. Keep [real-data Compose checks](deployment.md#testing-with-real-data-via-compose) separate.

In a signed-out browser and on Android, enter a valid code and select **Check code**. Verify the server and account. Go back and check that the code field is empty and the device remains signed out. Retry with the same code. Cancel it on the issuing device before confirming and verify sign-in fails. Repeat with a fresh code and confirm successfully.

## Browser QR pairing

Use an HTTPS origin reachable from both devices. Scan the code from **Devices → Pair a device** in a signed-out browser on a phone. Check the server and username, cancel, then scan again and confirm. Verify that a second signed-out browser cannot reuse it. Automated Chrome checks decode the actual canvas. Phone cameras and mobile browser handoff still require hardware testing.

## Android

Install JDK 17, Android SDK 36 and Build Tools 36.0.0. Set `ANDROID_HOME`. In `apps/android` run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. Override the development identifier with `-PnuvoraId=org.example.nuvora`. Run `npm run test:android` at the repository root with Node 24, npm dependencies and OpenSSL installed. This runs the separate server test with a temporary HTTPS origin, disposable accounts and a software AES key.

Install `app/build/outputs/apk/debug/app-debug.apk` on a test device. Verify that the welcome screen offers sign-in, pairing and **Offline mode**. Check the Settings gear and confirm the catalog opens before adding sources.

For standalone testing, choose **Offline mode** while signed out. Import an authorized local M3U file using the system picker. Verify the prompt describes local storage. Cancel, then try again. Search by title and group, favorite a movie, play it and reopen the library after restarting the app. Check **History**, **Favorites** and **Continue watching**. Reimport a matching URL with a different title and verify that progress survives. Cancel **On device → Clear history**, then confirm it. Favorites should remain.

For managed connections, open **Settings → Sources → Server connections** with a profile that has Manage sources. Check password sign-in, failed credentials, Plex approval, server selection, a cloud refresh and playback from a second device. Confirm **Settings → Metadata → Server metadata** shows the profile assignments and that a disabled provider stops contributing to fresh title lookups. Repeat with a watch-only grant and verify that no credentials can be entered. In Offline mode check the local OMDb setting with a known movie and an episode ID.

For portal checks, use an authorized test portal and follow the [compatibility guide](providers.md#stalker--mag-live-tv). Verify the registration is masked, a denied profile leaves the server account connected, and refresh preserves the channel’s favorite. Confirm another Android device cannot resolve the channel with only its Nuvora sign-in. The automated test uses a synthetic portal and exercises this missing-registration path without a second physical device.

For TV guides, attach an XMLTV file to an enabled playlist with matching live IDs. Verify **Now** and **Next** labels, a channel with no data, local start and stop times and a change of programme while the library stays open. Repeat with a gzip URL and a mismatched file. Verify the last good guide remains available after the failed import. Check both modes. In an enabled playlist’s guide, open **Edit channel guide**, assign an XMLTV ID and try offsets of both signs. Compare search and guide times before and after refreshing the playlist. Verify a second playlist with the same live stream is unchanged. Choose **Reset** and **Save** to restore automatic matching. Physical phone, tablet and real provider feeds still need verification.

From `apps/android`, run `NUVORA_LOCAL_BENCH=1 ./gradlew :app:testDebugUnitTest --rerun-tasks --tests '*GuideTest.streamingImportReadsTheFinalBatchAndRollsBackLateCancellation'` for 100,000 synthetic programmes. The reported time covers decompression, parsing, matching and SQLite writes. Normal runs use 1,000 programmes.

For a larger Android import check, run `NUVORA_LOCAL_BENCH=1 ./gradlew :app:testDebugUnitTest --rerun-tasks --tests '*LocalLibraryTest.streamLargeLibraryAndSearchTheFinalBatch'` from `apps/android`. The test streams 100,000 synthetic channels, checks a group containing only the last channel and searches for that channel by its personal name and number. It times a one-channel live history read and verifies that hiding the channel removes it from the results. It times three exact number lookups including a filtered match and an unknown number. It moves the final channel to the first position and verifies that the number still resolves while visible. It reads both the first page and a page anchored by media ID. It then hides the channel, checks the group and search again and reads the hidden list. The 100,000-channel run also fills all 1,024 logo slots, times a page with 50 thumbnails and verifies replacement and removal at capacity. Read its timings in the Gradle XML report under `app/build/test-results/testDebugUnitTest`. Normal runs use 1,000 channels.

Open **Playlists** on the phone and TV in each mode. Add a named M3U file and a direct HTTPS URL with one shared media URL. Verify a favorite and resume point across restart, refresh and removal of one source. Disable the remaining list and confirm the title disappears. Enable it and check the same position. Verify failed refresh, cancellation and remote permission revocation. Test replacement from a second device and confirm the first device no longer offers the previous refresh URL.

Run the current server through migration 31. After sign-in, check Home posters and the focused backdrop with no sources attached. Scroll past the first 50 results in Series, open a show and press Back. Verify that focus returns to the same poster. Check the phone tabs, TV sidebar and search focus. Import a playlist with nonalphabetical groups spanning two batches. Check group order in Live TV and Manage groups after filtering, disabling a group, restarting and refreshing in a different order. Repeat in Offline mode. Check playback controls, failure messages and resume from a second connected device.

For connected testing, pair using **Devices → Pair a device** in a signed-in browser. On Android, check the destination shown by **Import M3U**, select a UTF-8 playlist and confirm the processed and skipped counts. Cancel a large upload and retry it. Completed batches persist and matching URLs merge. Check pagination and D-pad focus after returning from a title. Pause a movie and resume from another login. Choose a group default, set **This device** to another theme, then sign out and reconnect. Verify the browser still follows the group. Set a device limit in Dashboard, reopen the Android app and verify the managed limit is shown. Try signing in at capacity, free a slot and retry. Set a playback limit of one and start a movie on Android. Confirm a second player is blocked. Pause on Android and start the other player. Test Android resume at capacity and after releasing the other player. Repeat by letting the movie end, filling the slot elsewhere and seeking back on Android. Check that the player requests a fresh slot. Verify player exit on failed renewal, on revocation and after backgrounding. Apply a theme lock in the Dashboard. Background and reopen the app, disconnect the network, restore it, then revoke the session in Devices. Verify that playback and open dialogs close and a new sign-in is required.

Android uses [ZXing Core 3.5.4](https://central.sonatype.com/artifact/com.google.zxing/core/3.5.4) for local QR generation. The APK includes the Apache 2.0 license in `assets/licenses/ZXing-Apache-2.0.txt`. No camera permission is required.

Use **Devices** on a phone and TV to rename a session, then refresh in a browser. Check the name and number in the Dashboard and the remote stop confirmation. Cancel the stop. Clear the name and check that focus returns to the selected device.

On a signed-in phone or TV, use **Devices → Pair a device**. Check the manual code and the QR link on a second device. Verify replacement, cancellation, countdown expiry and hiding when switching apps. Check that the code stays hidden in recent apps. A scan opens the browser sign-in confirmation.

On a connected Android phone and TV, open **Devices** from the library. Navigate to a second device with active playback. Confirm that cancelling leaves playback running. Change the selected device’s playback from another client, then confirm **Stop playback** and check for the refreshed list and restored focus. Review the new count, stop its players and verify the other device stays signed in. Choose **Sign out** for that device and verify it loses access. Use Back to return to the same library filter.

On connected Android, open **Devices → Sign out other devices** with two or more sessions. Verify the review excludes this device, lists every other session and starts on **Cancel** on TV. Try Back and reopen. Sign in elsewhere before confirming and verify the refreshed list requires another review. Confirm again and check that only this device remains. A server without the review field must offer only the existing individual actions.

### Choosing an Android test device

Choose the device that can answer the question. A small layout change can stay on an emulator. A TV playback issue can go straight to the SHIELD.

| What to verify | Where to test |
| --- | --- |
| Phone and tablet layouts, touch targets, rotation and Android versions | Android Studio phone and tablet emulators |
| TV screens, focus order, repeatable D-pad input and error handling | Android Studio TV emulator |
| Physical remote behavior, scrolling responsiveness, memory use and long playback | NVIDIA SHIELD with the actual remote and display |
| TV playback from an assigned provider, startup, buffering, seeking and resume | NVIDIA SHIELD on the LAN with the persistent Rust server |
| Decoder selection, HDR, frame rate switching, HDMI and audio passthrough | NVIDIA SHIELD with the relevant display and audio equipment |
| Repeatable watch party timing and induced buffering | Phone and TV emulators running `npm run test:android:party` |
| Watch party with real sources | SHIELD and a phone emulator signed in to the same persistent Rust server with distinct existing profiles. Swap host and guest. |

Always use the [existing Rust server accounts](local-library.md#accounts-and-private-data) for signed-in device checks. Device choice and data source are independent. A TV suite running generated video on the SHIELD still uses test media. An emulator can play an authorized provider stream from the persistent library. Record the device, whether playback used generated or provider media, and whether the viewer was on the LAN or [outside it](watch-party.md#watching-from-another-network). Keep private identifiers and connection details out of results.

### Android Studio virtual devices

Create the desired phone, tablet or TV in Android Studio Device Manager. The automated watch party suite specifically requires two emulators. Keep its test app and temporary accounts separate from the persistent library.

For watch parties, start an unlocked touch phone and Android TV with Leanback and English UI. The test inspects app windows using an API available from Android 10. The verified pair uses API 36 with hardware graphics. Keep both devices available for the full run. The test handles the first-use fullscreen tutorial on the verified phone image.

Install the Android prerequisites above, put `adb` on PATH and make sure Docker and FFmpeg with libx264 are available. Run the paired test from the repository root.

```sh
npm run test:android:party
```

The runner detects two online emulators and verifies their roles. If other emulators are running, set both `NUVORA_PHONE_AVD` and `NUVORA_TV_AVD` to the corresponding emulator serials. The runner rejects physical devices. It installs a temporary test package, creates a disposable server and PostgreSQL database, and serves synthetic H.264 clips through two test addons. The emulators connect directly to loopback services through their host alias. The runner removes the package and test data on exit.

### Android TV hardware test

Use the [device guide](#choosing-an-android-test-device) to select an Android TV emulator or an idle, authorized SHIELD. For signed-in playback on the SHIELD, use the [persistent library](local-library.md) directly over the LAN. Preserve the installed app and its data. Run the isolated suites below separately.

On a fresh launch, check for one circle while the header and first visible cards load. Stall an image beyond two seconds and check that you can browse. Pass over several titles quickly and reverse. The previous preview should give way to one new preview. Late logos or landscapes should only appear on a revisit. Repeat on each sidebar edge and check that the icon and content positions stay fixed.

Test Down from Search while results are loading and again after they arrive. Up from the first row should return to the query. In Movies and Series check that Up reaches Filters. Change genre and sort, then reset. Check the full sidebar outline on both edges. Check six posters per row in Movies, Series and Search. Move down several rows, then reverse direction. Repeat with motion disabled. Enter a season or source tab from above and below and confirm that the previous selection survives. Move left and right to change tabs. Move down and back up between Continue watching, Next up and other Home rows. Check that the entire heading stays visible as later rows load.

Open a series and check that focus starts on the saved or selected episode with no action buttons in the header. Move Up to the season tab and Down to return to the episodes. Hold Select on an episode, mark it watched and verify the check replaces the partial bar. Hold again to mark it unwatched. Move Up to the selected season, hold Select and test both season actions, including canceling the confirmation. Verify a short press starts a priority check. Hold Select and choose **Choose source** to compare versions manually. Hold the saved episode and hide its checkpoint, then show it again and verify the position. Repeat the watched toggle on a movie poster. The connected guide-refresh suite tests episode and season menus using a temporary profile. It also triggers a Home update with the source picker open. The picker should stay visible, Back should restore focus to the episode, and Home should receive the update on return. Repeat with a signed-in profile and a slow provider. Leave the picker open through two sync intervals, then check for jumps or repeated redraws after Back.

Test **Play** and **Resume** with two synthetic sources. Reverse their order. Delay the first response past three seconds, then delay both responses. Check that the selected stream starts once, that switching profiles cancels the request and that **Show sources** prevents a late start. Check the player’s source action and the recovery buttons after a media failure. Repeat on a physical TV remote and phone with large text, reduced motion and a custom destination order.

With a disposable profile, finish or mark an episode watched and verify the next released episode appears under Next up. Start it, leave partway through and check that it moves to Continue watching. Revisit a playlist and media server tab in a picker with more than 24 results. Confirm that previously loaded track details remain on the correct title. Let higher-priority providers arrive late. Check that Down from a tab selects the first result, then focus a lower source and confirm that it remains selected as providers finish.

Use `npm run test:tv` to list suites without contacting a device. For each milestone, choose the smallest relevant suite. Add a focused case when needed. Reserve `all` for explicit regression runs.

Start the TV emulator or select the authorized SHIELD. Use the Android prerequisites above with platform-tools on PATH and FFmpeg with libx264. Keep the test in the foreground. From the repository root, set `ANDROID_SERIAL` locally to the selected TV’s serial from `adb devices`. The suites use a temporary package, generated media and isolated storage. Never forward the persistent server through ADB.

```sh
# Set ANDROID_SERIAL locally for the selected TV before running these checks.
npm run test:tv -- guide-refresh
npm run test:tv -- guide-refresh connected
```

| Suite | Coverage | Modes |
| --- | --- | --- |
| `performance` | Ten initial and warm activity pairs, three paged Home traversals, recycling and both output checks including HDMI mode changes | Both |
| `navigation` | Enter each Settings category, move to its last action, return Left and re-enter with Right | Offline |
| `pages` | 150 posters out and back with delayed images on Automatic, Low memory and Automatic | Offline |
| `pages-hd` | [Full-HD artwork](performance.md#vertical-browsing-and-artwork-reuse), first viewport, 108 vertical moves, 900 horizontal moves, sidebar stability, image requests and return from details | Offline |
| `mixed` | Thirty minutes of alternating live and on-demand playback with guide navigation and PSS samples | Offline |
| `priority` | Episode hold menu, catalog Play, timed Resume fallback, manual selection and quick Back from Resume. Check that a late provider reply and three simulated episode cache updates leave Home focus in place. Check that Continue watching opens the saved episode without starting playback. After explicit Resume and Back, move between the card and matching poster twice and verify the same backdrop stays loaded. | Offline |
| `browsing` | Repeated and rapid directional navigation across recycled Home cards with frame and memory samples | Offline |
| `family` | Offline backup and profile removal, connected sync, protected profile restart, grant removal, Direct checks, playback and device revocation | Both |
| `direct` | Import an M3U on the device, record and replay a live channel, queue a favorite during an outage, expire playback and disable the connection | Connected |
| `unified` | Match versions, play, correct, refresh, resume, navigate Discover and manage the watchlist | Both |
| `folders` | Read grant recovery, cancelled scans, playback, WebDAV disconnect, optional Samba and resume | Both |
| `debrid` | Link four accounts, play cloud files, pause, reauthorize, resume and browse in priority order | Both |
| `servers` | Jellyfin, Plex and Emby library access, title actions, direct MP4, switching to a 1080p edition, HLS, resume and revocation with fixtures | Both |
| `recording` | Live pause, rewind, instant capture, guide scheduling, restart and recorded playback | Both |
| `output` | Startup, mode changes, hardware codecs, fallback and audio routing | Both |
| `live-focus` | Direct guide-to-player and channel transitions, initial card focus, uninterrupted playback for ten seconds after a simulated Recent channels write failure, then quiet D-pad switching | Offline |
| `advanced` | HLS recovery, two players, slot limits, playlist selection and D-pad tuning, audio and fallback | Both |
| `series` | Episode order, Play next before the countdown, autoplay, watched status, chapter skips and resume | Both |
| `controls` | Timing, picture, chapter jumps, diagnostics, restart and reset | Both |
| `seek` | Save rewind and fast-forward intervals, restart, seek while paused, resume on the same player, check both bounds and reset | Both |
| `speed` | Measure movie and episode playback speed, cancel, pause, reauthorize, return from background and reset | Both |
| `tracks` | Restore subtitle appearance and language defaults, check rendered captions, switch AAC tracks, test SRT and WebVTT files, forced and unavailable captions, resume and reset | Both |
| `lifecycle` | Release and resume a movie, revoke while stopped and during live playback | Connected |
| `devices` | Cancel review, pair during review, reject stale sign-out and preserve the current session | Connected |
| `catalog` | Cancel a 10,000-channel Xtream refresh, play through the retry and test delayed HLS segments in Offline mode | Both |
| `radio` | Xtream radio selection, import, search, retry, AAC decoding, pause, resume and refresh | Both |
| `catchup` | Xtream archive availability, replay, pause, resume and guide focus | Both |
| `artwork` | XMLTV images, rejected redirects, focus and credential isolation | Both |
| `guide-refresh` | Time local import, unchanged refresh, XMLTV changes and removal, toggle groups, check stream details and mini guide selection, restore focus and reject a hidden station | Both |
| `live` | Channel order, logos, remote pause and buffered resume, switching, overlays, number entry and recent channels | Both |
| `guide` | Portal, XMLTV, search, filters, channel edits and reminders | Standalone |
| `xtream` | Browse, import and refresh a movie source, then check MPEG-TS bitrate, HLS fallback, DASH switching, saved choices and late group focus in three pickers | Standalone |
| `all` | Full regression including refresh, pairing, playback failure and restart checks | Both |

Append `standalone` or `connected` to limit a run. The older `NUVORA_TV_SUITE=standalone` and `NUVORA_TV_SUITE=connected` settings still select that mode and run its regression checks if no feature is specified. Unset the variable to restore the default help screen. Each run uses a fresh test application.

Run `npm run test:tv -- recording` on an authorized idle Android 10 or later TV. Use the temporary APK and untagged playlists. In both libraries, a five-segment rolling HLS feed grows while paused. Rewind and resume must work with a single slot. The connected fixture rejects a second stream. Record a finite HLS feed and play the local copy. Start timeshift and record synthetic MPEG-TS, fragmented HLS and DASH with separate audio. Verify local decoding, selected audio and seeking for each, then book a future XMLTV programme. The next process must restore the booking, complete it, open it through Recordings and decode the video. Check cleanup of the job, files, sessions and reservations.

On phones and tablets, repeat with touch, including a manual date and time. On each device check an actual reboot, low free space, a provider outage, sleep and a long programme across multiple Android jobs. Verify timing and audio separately with authorized material. The automated test uses short synthetic H.264 video.

Run `npm run test:tv -- advanced` on Android 10 or later. A synthetic HTTPS server drops requests until the player reports reconnection. A second channel with a one-stream limit must be refused. Two authorized channels should decode simultaneously. Verify visible motion in both panes. If one is black, test each channel full-screen and repeat with the pane order reversed. Decoder frame counts alone can include blank video. Check that neither pane has a speaker badge and the second channel name disappears from the video once playback starts. The test switches twice with the D-pad, checks audio advancement and the inactive track, and records the output encodings. Listen for the change from the higher tone to the lower one and back on an HDMI receiver. Check for silence, mixed audio and dropped video. Close just the second player, then reopen multiview and exit both. Check the server reports zero players. A failed secondary should leave one player active. Close the failed pane and tune with D-pad Up and switch to another app with background audio enabled. Only audio should stay selected. Return to the same player and verify the video track. A separate 404 tests an explicitly selected backup. For a manual cross-playlist check, choose a backup from a different playlist and a group past the first page. Reopen the picker and verify the check mark and group focus. Confirm the original feed keeps playing until failure and the backup then opens with its own guide. Repeat with the backup group disabled and confirm playback stays blocked. In connected mode the server then stops background playback and checks for zero slots in use.

On a supported phone or tablet, try **Playback options → Picture-in-picture** in each mode. Verify the same player survives entry and expansion, controls disappear in the small window, closing releases the slot, and a remote stop or sign-out removes the video. Repeat with PiP disabled in system settings. Test rotation, portrait multiview, the audio notification, a real headset disconnect and a full network outage. Try a source with no audio, a device with only one available decoder and a provider with a known limit. Test sound with authorized audible media.

Run `npm run test:tv -- priority` on an idle Android TV. The fixture ranks two synthetic stream providers in reverse installation order. The preferred source takes 900 ms for Play and six seconds for lookups two through four. Resume should open the other source around three seconds after Select and decode from the saved position. The reported time includes key dispatch, player setup and polling through the Playing screen. Video decoding is checked separately. On the third lookup, Show sources must keep the picker open through both responses and allow selecting the lower-ranked source. The fourth verifies explicit Resume after opening Continue watching. On devices with enough memory to retain Home, the fixture releases a delayed custom row while episode details are open. The row should appear on Back with focus on the original Continue watching card. The test then selects Best match in Settings, checks playback from the second provider tagged 1080p over a first provider tagged 720p, and applies a 480p limit. Both versions must remain visible manually and neither should play automatically.

Run `npm run test:tv -- series` on Android 10 or later. Two synthetic episodes arrive in reverse order. The first includes intro, story and end-credit chapters. The second has no chapters. Check Skip intro, Play next in place of Skip credits during terminal credits with a successor, Cancel focus, manual navigation across seasons, countdown expiry, resume and the final episode. Verify both watched flags, manual reset, restart from a saved point and autoplay off.

On a physical phone, tablet and TV, verify touch and remote focus with large text. Try Back and switching apps during the countdown. Check a provider series with missing episodes, a video with a scene after the credits and another with no usable markers. Use a second signed-in device to change the next episode's position and to replace the playlist during countdown. Check that the player honors the new position or reports a changed selection.

Use `npm run test:tv -- controls` on Android 10 or later for playback options. Each mode uses a synthetic H.264 movie with silent AAC, one timed text cue per second and two MP4 chapters. The test pauses, uses the D-pad to jump to 18 seconds and sets +300 ms audio delay, +1,000 ms subtitle delay, 4∶3, crop and 110% zoom. It compares queued video timestamps with the player clock and checks the corresponding caption after resume. It also checks codec, frame, buffer and transfer readings and Back focus. A second process checks stored settings, opens an episode without chapters, exercises negative delays while playing and resets the picture and delays. The test reads the surface scale. It cannot certify the final image on a panel, audio output latency or lip sync.

On a phone, tablet and TV, use an authorized sync clip with audible cues. Check both delay directions during playback, after seeking and at different speeds. Try embedded and external subtitles, missing tracks and unseekable streams. Compare the image edges, caption position and visible controls for every aspect ratio, crop and zoom after rotation. Confirm that settings remain separate across accounts. Check chapter navigation with other containers and verify diagnostics during stalls and after closing the player. Chapter support depends on what the extractor exposes.

Use `npm run test:tv -- seek` for configurable intervals. Injected D-pad input saves 10 seconds back and 30 seconds forward. A new process opens a synthetic 45-second movie and episode. The test pauses, rewinds to zero, jumps to 30 seconds and returns to 20 seconds. Resume must continue there with the same intervals and a replacement player in connected mode. On the paused episode the test also attaches a touch-enabled player view to the same Media3 engine and dispatches synthetic double taps. The test restores the TV view before resume. The final jump must target the duration and clear progress on completion.

On physical phones and tablets, tap each arrow while playing and paused. Repeat with double taps on either side of the video. Check both library modes, single taps, dragging the time bar, tapping controls twice and activating buttons with touch exploration. Check the displayed intervals after rotation and after switching accounts. Try an unseekable source, a 60-second jump on a shorter video and a seek with external captions. On TV, try both the D-pad and dedicated remote buttons. Some devices route media keys to another app.

Use `npm run test:tv -- speed` to check the speed menu with injected D-pad input and synthetic MP4 video with silent AAC. The test compares media position with elapsed time over 1.6 seconds at 1.5× before and after pause, 0.5× on an episode and 1× after reset. It checks focus on cancellation, replacement of the connected player on resume, normal speed on a new title and restoration of half speed after an activity stop.

On a physical phone or tablet, try **1×** beside **Tracks** during playback and while paused. Choose 0.25× and 2×, rotate the screen, switch apps and return. Verify that captions follow the dialogue and listen for audio artifacts using authorized media. Check the same actions with the physical TV remote and confirm that opening the title again restores normal speed.

Use `npm run test:tv -- tracks` for Android playback defaults and the video track menu. Each mode starts with seeded German audio and English subtitles. D-pad input selects 150% size and Yellow on black, then saves. The test reopens the library in another process. It draws just the player’s subtitle layer into a 640 × 360 bitmap and checks the yellow text height before and after pause and resume. A synthetic MP4 has silent mono and stereo AAC and timed text. The test checks decoded audio, caption cues, D-pad focus, manual selection through pause and resume, restoration on replay, missing languages and a silent video without subtitles. It selects Forced only, checks forced cues against a competing default track in Matroska, then resets the preferences.

The same test supplies synthetic document results directly to the Android model. Cancellation and malformed timing must keep the library open. Both SRT and WebVTT must override the preferred embedded track, render styled captions before and after resume, and allow switching to embedded captions, back to the file and then Off. Connected resume must use a replacement player.

On a phone or tablet, rotate during playback and while paused. Check that the time and estimated finish appear with the controls and update after a seek or speed change. Watch for a second start, lost playback position or a new reservation. Verify Remux stays available in manual results when disabled and its priority returns after re-enabling. For two connections with one slot each, verify Multiview with two playlists at the same host and confirm a second start on one connection fails.

On physical devices, select **Play with subtitle file** from movie details and cancel the system picker. Retry with an unreadable document, then a valid UTF-8 SRT. Repeat with **Resume with subtitle file** and WebVTT on a partially watched episode. Try ASS/SSA and PGS/SUP locally and from an assigned addon. Seek through a blank interval and verify that the old bitmap clears. Check SDH and Forced labels, same-language ties, an early upgrade and a manual choice while another file is downloading. Check accented and non-Latin text, seeking, rotation, backgrounding and a fresh connected reservation. Close the player and verify the file is absent on replay and on another account. On a TV without a picker, check the message and ordinary playback.

On a phone or tablet, open **Home → Settings → Playback defaults**. Scroll to a language, change both fields, cancel and check the previous choices. Save again and play a video. Set Android caption size and color, then check **Automatic** in the subtitle preview and during playback. Override size alone and check the color. Try a custom style, cancel it and confirm the preview returns to the saved choice when reopened. Check large text on a narrow phone and a landscape tablet. Try **Off** with Android captions enabled, then select subtitles manually in **Tracks**. Rotate the device, try a live stream with changing tracks and verify **Reset → Save** restores Automatic. Check a second account on the same device and verify audible output separately with authorized media.

Use `npm run test:tv -- lifecycle` to exercise real Android stop and start callbacks with a second activity inside the disposable APK. The check verifies that a movie releases its only slot, resumes with a new reservation and saves progress. A second session signs the player out while stopped and again during live HLS after a new pairing. Both cases must clear the stored login, detach the player and display the expiry message.

Use `npm run test:tv -- devices` for the connected device review. It pairs a second synthetic Android session while the review is open, reserves playback and issues a code. The test verifies both survive a stale confirmation and that the server removes both after a fresh confirmation. In `all`, this runs last because it signs out the fixture account that issued the pairing codes.

Use `npm run test:tv -- catalog` to check background replacement with synthetic HLS. The test cancels halfway through a refresh, plays the original favorite, verifies that the same player advances during and after a second refresh, then checks the updated title and stable ID. The standalone run returns one HTTP 503 with a slow chunked body, then accepts the segment retry. Verify playback continues while the error is handled. It also delays two adjacent segments by 5.7 seconds each in rolling 24-second and 10-second windows. Check uninterrupted video on the longer playlist and recovery without repeated stalls on the shorter one. For full-size imports, see the [workstation benchmark](performance.md#android-xtream-catalogs).

Use `npm run test:tv -- radio` to exercise a synthetic mixed category and silent AAC over HLS. The station starts offline. The fixture enables the stream once the retry control has focus. Verify decoding and playback position before and after pause. Check sound, audio focus interruptions and live-edge behavior separately with an authorized station.

Run `npm run test:tv -- catchup` on Android 10 or newer. A synthetic Xtream channel and XMLTV guide exercise past programme selection, explicit replay, HLS decoding, pause, resume and focus after Back. The fixture checks the encoded path, duration and time, and rejects account credentials. On touch devices also verify the replay action is absent for live and expired listings.

Run `npm run test:tv -- artwork` on Android 10 or newer. The test inspects the open dialog, checks a 640 × 360 image and the local 144 × 96 fallback badge, and verifies focus after an image redirect fails. A third, unopened listing must generate no image request. On a phone or tablet, try a slow connection and close the dialog during loading. Check a portrait image, an unsupported format and an offline host.

The harness starts a temporary HTTPS server on loopback with two disposable accounts and generated silent video. It installs a uniquely named test APK, forwards one port with ADB reverse and removes both after the run. Only the test APK trusts the temporary certificate for the loopback address. No changes to the TV trust store or an existing Nuvora installation are required.

The harness requests a fresh pairing code when the connected phase starts, so the standalone checks can run longer than the two-minute pairing window.

The standalone phases supply a synthetic document stream directly to the import handler, keeping device files private. They verify favorites, playback and resume across a process restart with no requests to the fixture account API. A second synthetic source exercises HTTPS import, Keystore-backed refresh after restart, disable and removal while preserving the original favorite and checkpoint. The JVM test simulates Android document selection. Check the physical system picker separately.

In both modes the Android TV suite opens **Recent channels** after repeated plays and a missing HLS stream. It verifies order, list focus, cancelling the confirmation and clearing. On touch devices, try searching a second page, hiding a provider group and restarting. Confirm a hidden visit returns after restoring the group. Clear live history and reload another connected device. Check that favorites and movie resume points remain.

In both modes the Android TV suite opens **Info** by D-pad, checks the channel number, both listings and progress, then verifies that **Back** restores focus while the same player advances. It sends an Info key event on a channel without listings and closes the overlay by D-pad. Separately test a physical Info key, tapping outside the card, large text and a programme boundary on a phone or tablet. Verify that opening the overlay from a future guide window shows the current broadcast.

The numeric tuning check assigns 42 to a test station in each library. It opens **123**, cancels entry with Back and checks that playback and focus survive. Injected digit events submit an unknown number, then select 42. The suite checks decoded video, Last and the connected one-player limit. Separately test a physical number pad and phone touch entry, including correction with **Del**, filtered or hidden numbers and Back during a slow lookup.

The Android TV suite opens **Guide** in both modes, checks a current and upcoming programme, and moves to a station without listings. It checks that playback advances on the same player and Back restores button focus. It then injects the Guide key into the app and selects a station with the D-pad. Check physical remote mapping separately. On a phone or tablet, scroll a long mini guide, page in both directions and close it during a slow lookup. Verify that tapping the playing station returns to the same stream.

In the guide refresh check, open a channel. Verify the guide goes directly to the player without an intermediate page. The centered “Opening stream…” text should disappear when playback starts. Check the same behavior when changing channels. Verify **Pause** has focus and **Up** moves to the card actions. Check the playlist and group above the channel name. Dismiss the card and verify **Up** changes the channel while keeping the card closed.

The live switching check plays two synthetic HLS channels in their saved order. It sends channel up, down and last key events to the app window, checks decoded frames after each change and opens a missing stream. The D-pad must recover to the previous channel. Back must focus that channel in the playlist guide. Connected playback runs with a one-player limit. Separately test physical remote key mapping, touch controls, a held channel key and changing a channel while a provider is buffering.

The Android TV suite uses **Channel logo → Use provider logo → Save** with a generated HTTPS image in both modes. It checks focus and thumbnail persistence after reordering and refreshing. The image host rejects requests carrying account or portal credentials. On touch devices also try a selected file, picker cancellation, a custom URL and an oversized image. Confirm **Remove logo → Save** clears the image on another connected device after reloading the guide.

In both modes the Android TV suite selects **Move channel** with the D-pad, places the first channel after the second and checks focus and saved order after a playlist refresh. On a phone or tablet, try **First page** from the third page of a filtered guide. Check the preview, cancel and repeat with **Save order**. Open a programme search result for the moved channel and check paging in both directions.

The Android TV suite uses the D-pad to hide a standalone provider group and a connected channel. It opens **Hidden channels and groups** from an empty guide, restores the row and checks guide focus, labels, schedule and personal group selection. On touch devices also use **All groups → Hidden**. Hide one channel, then hide its group from another channel. Restore the group and verify the first channel stays hidden until individually restored.

For channel labels, open **Edit channel** from a filtered guide. Enter a new name, try a number already assigned to another station, then choose an unused number. Verify the guide returns to the same channel and programme. Search for both names and the new number, refresh the playlist and check playback. Verify **Reset → Save** restores the latest provider title. The TV harness injects synthetic text into each field and uses the D-pad to navigate and save.

The personal groups check opens the current channel’s **My groups** action in each mode. The harness creates a synthetic group through the model. The D-pad removes and adds the channel. The harness then opens the provider group picker and uses the D-pad to select **My groups** and apply the filter. On touch devices also try a long list, a duplicate name, a group that matches no favorites and a second device editing the same group.

The playlist order check uses the D-pad to move the top playlist down, place it and save. It checks focus on the moved row, reopens the standalone library after process restart and verifies connected order through a separate API read. On a phone, select a middle row, tap an earlier destination, then repeat with a destination below the visible list. Use Back to verify cancellation. In connected mode save a conflicting order on another device before saving the first draft. Verify that the losing device displays the latest order.

The scheduled refresh check opens the visual builder, turns on **Automatic refresh**, selects **Minutes → One value → 05** with the D-pad and verifies that the time and Android job survive a process restart. It then switches to an overdue six-hour interval and asks Android to run the test package’s job. Standalone and connected guide checks run the worker with a simulated due time. They verify publication and cancellation without changing the TV clock.

For a real-time test, enable automatic refresh, leave the app, disconnect the network through the due time and reconnect. Verify the last good playlist stays available and the next successful update advances its revision. Check the same behavior after reboot. Test disabled sources, revoked permissions and conflicting edits on another device. Android controls when network jobs run.

The standalone Xtream check supplies synthetic credentials directly, navigates movie categories with D-pad events, cancels the review, imports via the model, plays a movie, returns to its playlist, refreshes and removes it. The separate HTTPS contract checks rejection, expiration, category paging, an invalid movie extension, live and episode links and season selection. Verify provider compatibility with an authorized account separately. Never include a real account in a test fixture.

The portal test supplies a synthetic device registration directly, verifies live categories, imports one and fetches compressed XMLTV over loopback HTTPS. It checks that both programmes appear and that playback credentials stay out of the media request. The remote sequence opens tomorrow’s guide, jumps back to Now, moves between current and upcoming programmes, finds and assigns a regional ID with a −60 minute offset, verifies the corrected start, selects News, searches for Weather by prefix, jumps to its listing, opens details, plays live HLS and verifies that Back restores focus on the same listing before returning to the playlist.

The reminder test uses the corrected Weather listing in standalone mode and a synthetic Bulletin in connected mode. It saves via D-pad, advances the app scheduler to the alert time, sends the posted notification’s content intent, checks guide focus and cancels via D-pad. The TV clock stays unchanged.

For manual checks, deny notifications on Android 13 or later and verify that no reminder is saved. Grant permission in Android settings, schedule a future listing and check the bell menu. Try leaving Nuvora in the background, rebooting and opening an alert after replacing the guide. Check that the correct programme opens or a change notice appears. Android can delay alarms and TV launchers differ in how they present notifications.

For manual checks, move past 12 live channels and across a three-hour boundary. Move back, select another day and press Now. Verify the pinned channel names and local times, the current-time line, favorites filtering and a channel without listings. On touch screens swipe vertically and horizontally, then tap a selected programme to open its details. Search with and without a group and Favorites. Verify a result from a later channel page opens at the correct time and that moving up reaches the preceding channel. Clear the group and try an empty search result. Confirm the group picker works for channels without a group label.

The Shield check used 640×360 H.264 at 24 fps. Each successful playback assertion requires at least 24 rendered frames. The HLS playlist is finite. The test enters synthetic text directly, sends D-pad events through Android and routes media keys to Nuvora Player. It restarts the process after expiring the access token, then checks session renewal and opens Continue watching. A simulated HTTP 404 during **Play from beginning** must preserve both seconds and revision. The test restores the movie, restarts it successfully, then verifies code issuance, cancellation and logout. Verify the physical remote and on-screen keyboard entry separately.

## Apple

On macOS install Xcode with iOS and tvOS simulator runtimes and XcodeGen. In `apps/apple` run `xcodegen generate` and open `Nuvora.xcodeproj`. Select Nuvora or NuvoraTV. Set `NUVORA_BUNDLE_PREFIX` and a signing team for device builds. Test HTTPS playback and unavailable media. Apple development is deferred. Simulator builds are manual while CI covers Android, the Dashboard and Nuvora Server.

The Apple client currently supports direct addresses only. Neither native app has an offline library yet. Use short-lived URLs without embedded credentials. Never submit playlist secrets in screenshots or diagnostics.

## Android media server checks

Run `npm run test:android` for the HTTPS contracts, including the synthetic Plex link flow. Run `npm run test:tv -- servers` on the [selected test TV](#android-tv-hardware-test). Each provider fixture checks D-pad library and movie selection, direct MP4, a seek, pause and resume, restoring position and focus, HLS playback and denial during playback and on reopen. Both Android modes use a generated clip. The connected case enforces one slot. The fixture serves prepared HLS segments.

For real-server contract tests, use **disposable instances only**. The tests change playback history and sign out test sessions. Create a movie library called **Test** with a single H.264 and AAC MP4 called **NuvoraTest** lasting seven minutes. Grant a temporary viewer named `viewer` access. Enable transcoding. Expose each server at its own HTTPS origin through a test certificate trusted only by the test. In the Gradle process environment set `NUVORA_FIXTURE_CERT` to that certificate and one or more of `NUVORA_TEST_JELLYFIN`, `NUVORA_TEST_EMBY`, `NUVORA_TEST_PLEX` to the corresponding origin. Set each matching variable ending in `_SECRET` to the temporary password or Plex server token. Use local secret injection and keep values out of logs. In `apps/android` run `./gradlew :app:testDebugUnitTest --rerun --tests '*RealServerTest'`. Unconfigured servers skip their two tests.

| Server | Real server with synthetic film | Fixture or follow-up |
| --- | --- | --- |
| Jellyfin 12.4.0 | User sign-in, library, direct MP4, HLS transcoding, progress, logout during playback | Verify LAN broadcast from Android and restricted users on a deployed server |
| Plex Media Server 1.43.6.11212 | Unclaimed local instance, movie section, direct part, HLS decision and transcode, timeline persistence | Link code, account resources, token denial and revocation used fixtures. Verify on a claimed shared server |
| Emby 4.10.3.0 | User sign-in, library, direct MP4, HLS transcoding, progress, logout during playback | Verify LAN broadcast from Android and restricted users on a deployed server |

The real-server Shield runs used a temporary variant of the focused harness with the isolated servers behind loopback TLS and temporary ADB reverse ports. Both modes decoded direct and transcoded video and resumed after seeking. The regular suite above remains self-contained. For a manual run, repeat on each server with a user who sees only one of two libraries. Withdraw that share while browsing and while playing. Verify the player closes and the title cannot reopen. Check a multi-page show library, an unavailable transcoder, relaunch after saving a connection and removal from a second device profile. Physical phones, tablets, remote buttons, audible output and WAN behavior remain unverified.

## Android addon checks

Run `npm run test:android` for the HTTPS contracts. The TV fixture joins an M3U channel and a dated catalog, imports the schedule and resolves each channel independently. The addon tests exercise failed and oversized manifests, unsafe redirects, timeout, configuration identity, filtering, pagination, series IDs, unavailable handlers, fallback, captions and resume. To check a synthetic addon served by the official SDK, install the test dependency in a temporary directory outside the repository.

```sh
sdk_dir=$(mktemp -d)
npm install --prefix "$sdk_dir" --ignore-scripts --no-audit --no-fund stremio-addon-sdk@1.6.10
NODE_PATH="$sdk_dir/node_modules" npm run test:android -- --sdk
```

The SDK run passed the manifest, a catalog with an encoded search and skip, metadata, stream and subtitle lookups. The SDK served local test handlers with synthetic IDs. No public catalog, account or media service was used. The Android JVM suite separately checks encrypted persistence, library isolation, priority, disabling, removal and phone, tablet and TV layouts.

On the [selected test TV](#android-tv-hardware-test), run `npm run test:tv -- addons`. The focused test submits fixture addresses through the model and uses injected D-pad input to install both addons. One returns HTTP 503 for resource requests. Both standalone and connected runs on the Android 11 Shield restored the saved order, opened the working catalog, restored movie focus after holding Select, loaded metadata, selected an English WebVTT track, rendered synthetic H.264 MP4 and delivered the expected cue. Pause, seek, connected reauthorization under a one-slot limit, resume from the source list and Back focus passed. The test removes its own app and forwarding rule.

For manual checks enter a configured URL with a physical remote and on touch devices. Verify masked entry, large text, process restart, an authorized publisher update, unavailable subtitles and removal of a personal installation. Test a managed connection with two profiles, hide it in one and check visibility from a newly created third profile. Delete the login and verify profile data remains. Delete the profile separately and check that its sessions return to the picker. In Offline mode test separate backup folders, deleting a single file and removing an unlocked profile. Production addon variants, physical phones, tablets, remote buttons and audible playback remain unverified.

## Android debrid checks

Run `npm run test:android` for the four-service HTTPS fixture. It covers authorization, expired credentials, Real-Debrid token rotation, HTTP and provider-level rate limits, redirects, stale selections, partial failure, progress and isolation of a paired library from local credentials. The normal Gradle tests cover encryption, reopening, priority, removal, masked entry and focus on simulated phone, tablet and TV layouts.

For an optional network check in `apps/android`, run the following command. It uses the public static demo key in [AllDebrid’s documentation](https://docs.alldebrid.com/) and makes no playback request.

```sh
NUVORA_ALLDEBRID_DEMO=1 ./gradlew :app:testDebugUnitTest --rerun --tests '*DebridTest.allDebridPublicDemo'
```

On the [selected test TV](#android-tv-hardware-test), run `npm run test:tv -- debrid`. The temporary package uses loopback provider fixtures in both libraries. Verify all four adapters play synthetic H.264 MP4, seek, pause, reauthorize in connected mode, resume and restore focus. The server should report no reservations after exit.

| Service | Verified | Remaining |
| --- | --- | --- |
| Real-Debrid | Fixture device code, exchange, refresh, selected files and link generation | Live approval, expiry, provider link behavior |
| AllDebrid | Public demo account, ready library and file listing. Fixture key denial, nested paths and link generation | Personal account, live unlock and playback |
| Premiumize | Fixture customer status, folder and file navigation, link checks | Live account and media links |
| TorBox | Fixture plan, combined download list, torrent, Usenet and web download file and link requests | Live account and media links |

For live verification, use a small authorized file in each personal cloud. Compare the plan and expiration, play and resume in both libraries, check a removed file, then revoke access and retry. Never include API keys, private titles or links in the verification record. Physical phone, tablet and remote input and audible output need separate checks.

## Android media folder checks

Run the standard Gradle tests for document grant handling, drive removal, transaction rollback, scope isolation, paging, WebDAV validation and simulated phone, tablet and TV screens. The two optional network tests use disposable loopback servers only. Never use personal account details or a production share.

- For Samba, set `NUVORA_SAMBA_FIXTURE` to the forwarded loopback TCP port. Serve a read-only signed share named `Films` with username `viewer`, password `fixture9` and one synthetic video at `series/clip.mp4`. Use a seekable 45-second H.264 MP4 for the TV test.
- For WebDAV, serve a read-only collection at `https://127.0.0.1:19443/` with the same test login, Basic authentication and a synthetic file at `Season 1/Été & snow.mp4`. Set `NUVORA_DAV_FIXTURE_CERT` to the public PEM certificate valid for the loopback IP. Only the test client uses that trust anchor.

With both fixtures available, run `./gradlew :app:testDebugUnitTest --rerun --tests '*FolderTest'` in `apps/android`. Samba 4.22.10 and WsgiDAV 4.4.1 passed credential rejection, directory reads and seeking to the final 192 bytes.

From the repository root, run `npm run test:tv -- folders` on an [idle test TV](#android-tv-hardware-test). The isolated APK includes a private document provider with a simulated mount state. It takes an actual persistent read grant from a synthetic picker result. The host supplies an HTTPS WebDAV fixture. Set the optional Samba port above to exercise a real file server as well. The regular APK includes neither the test provider nor the fixture certificate.

On the selected test TV, verify H.264 frames, a seek to 12 seconds, pause, connected reauthorization, rescan, resume, return focus and zero remaining reservations. The document test cancels a held scan, disconnects the test drive and revokes and restores its grant. The WebDAV test drops the connection inside a subfolder. Check that the old index survives and a retry or credential update does not create duplicates.

For physical verification, use a small authorized folder on internal storage and a removable USB drive. Try cancellation in the system picker, restart the device, unplug during scanning, reconnect, revoke access and reselect the same folder. Repeat on a physical phone and tablet. Test a NAS over the LAN, physical remote operation, audible playback, longer scans and other formats separately.

## Android unified library checks

Run `npm run test:android` for the HTTPS contracts. The fixtures cover metadata requests, credential isolation, redirects, addon and cloud resume, and distinct file selections for Jellyfin, Plex and Emby. The Android JVM suite includes episode matches across sources, ambiguity, remakes, separate library scopes, persistence, rollback, stale selections, metadata and artwork after reopening, and layouts for phones, tablets and TV.

Run `npm run test:tv -- unified` on the selected test TV. Both libraries passed with synthetic MP4s on Android 11. The isolated test used injected keys to compare two quality labels and a remake, play the preferred and alternate files, restore focus, correct a match, refresh and resume the original file. Resolution labels test selection independently of the encoded clip size.

Live verification still requires credentials for [the four metadata services](providers.md#android-video-metadata). In each library, use a known movie, an episode and a same-name remake. Verify each licensed response against the expected ID and provider credits. Try an alternate locale, fetch artwork, reopen the title without another provider lookup and reset credentials. Check quota denial and expired access with a test account. On physical phones and tablets, check touch, large text and rotation. On TV repeat with a physical remote and verify audible playback.

## Catalog, playlist and live playback checks

- Use an empty standalone library and a new connected account. Check loading placeholders, Home art, TV focus changes, search after typing, Series, horizontal season and episode selection, unavailable episodes and Back to the active tab. Verify the source picker shows independent progress, usable early results and a timeout with retry. Test a known movie with two versions and a remake. Disconnect one source and confirm that the playable version is still selectable. Test enabled streaming addons and linked cloud accounts separately with authorized credentials.
- Import a named playlist with a content type unchecked. Disable a group, refresh with an extra group and restore the old group. Repeat with All enabled. Check search, guide and playback eligibility. For Xtream verify that an unopened show has no episodes and that the second visit reuses the expanded episodes. Check automatic XMLTV against a manual channel mapping and saved logo. Simulate an initial network error and verify the saved guide retry. Check filtering by a group beyond the first batch. On TV, pause, dismiss the card with Back, resume and switch stations with Up and Down. Check vertical swipes on mobile.
- On an idle authorized TV, `npm run test:tv -- guide-refresh` uses an isolated APK, synthetic catalog and guide, and real video decoding. Check the same path manually on phones and tablets, including rotation, bars, picture-in-picture and touch dismissal. Verify Fit and Crop to fill with different aspect ratios. Check Dolby Vision reporting with a known supported clip and an ordinary HEVC control.

## Android discovery checks

Run the Android JVM suite and `npm run test:android` with the [Android toolchain](#android). Robolectric covers a 375 dp phone, a 320 dp phone at 180% text, a landscape tablet and a TV. The phone workflow searches 30 synthetic titles, scrolls into the next batch, creates a collection, removes the playlist during review and verifies the error, original result, search text and unavailable saved title. Storage tests cover the version 1 upgrade, multiple scopes, indexed terms, paging, recommendations, rematches, collection edits and reopening.

The loopback HTTPS fixture exercises all four [TMDB charts](providers.md#android-discovery) and the movie, show, season and episode request paths. Tests include missing credits, invalid IDs, safe trailer selection and an Android intent for a synthetic YouTube ID. No live YouTube request is part of the test.

Run `npm run test:tv -- unified` on the selected test TV. Both libraries passed on Android 11 with the isolated package and synthetic H.264 MP4. The test focuses selected controls programmatically and injects D-pad input to open Discover, select a second season and play an episode. It adds that episode to the watchlist, checks Back focus through the episode, season, series and Discover, reopens the saved title and removes it. The connected case enforces a single playback slot.

For live verification, configure an authorized TMDB read access token in a test library. Open each chart, save a title without a local match, and verify the unavailable state. Match an authorized local version by ID and refresh. Check artwork, cast, crew, trailer handoff and return focus for a movie, a series, a season and an episode with known metadata. Repeat with partial data, a failed image, an expired token and a device without a YouTube handler. On physical phones and tablets, check the keyboard, rotation, touch scroll restoration and enlarged type. Repeat on TV with a physical remote.

## Android synchronization checks

Use `npm run test:android` for two separately persisted Android client databases and a disposable HTTPS account. Check conflicting edits, reconnect after reopening, saved collections, stale checkpoints, episode progress, provider vault and manual matches. Run `npm run test:tv -- sync` with the [isolated TV setup](#android-tv-hardware-test). The Offline case restores encrypted settings, a synthetic media URL and favorite. The connected case sends a local preference, then changes another value from a second test session. Its reported elapsed time includes the fixture request.

On physical phones and tablets, grant a dedicated backup folder, configure a short retention count and verify later scheduled copies after device restart. Revoke and regrant folder access, verify earlier copies survive failure and rehearse a restore on another device. Test provider unlock only with authorized test accounts. Separate live deployment and wide-area network checks from the disposable fixtures.

## Android customization checks

Run the Android JVM suite for editor Apply, Cancel and Reset on phone, tablet and TV configurations, account isolation, lock precedence, contrast fallback, short and long presses, and merged playlist rows. Run `npm run test:android` for two Android journals on fixture HTTPS. Run `npm run check` for the template API, permissions, revision conflicts, restore and inheritance. Use `npm run e2e` for the Dashboard workflow.

On the selected test TV use the [isolated package](#android-tv-hardware-test).

- `npm run test:tv -- sync` opens default and custom Home rows, sends a mapped red key, holds Back for five seconds to recover, restores encrypted Offline settings and changes sidebar and playback choices through a second connected session.
- `npm run test:tv -- live-focus standalone` compares default and compact guide drawing on a two-channel fixture. Check that the normal player text clears, Up stays on the channel while the card has focus, and Up tunes quietly once it hides.
- Timings are the median of seven software draws after warmup. The Home runs intentionally draw different content. These numbers exclude loading and hardware composition. Use larger, equivalent selections on target devices for release budgets.

Before release, test custom colors and enlarged fonts with a physical remote and touch input. Check image selection, Android 12+ blur, rotation and system animation preferences. Try multiple authorized catalogs, missing providers, revoked access, offline changes during policy updates and a second physical device. Rehearse upgrades and restores on disposable copies first.

## Goal 14 qualification

| Platform | Beta scope | Evidence required |
| --- | --- | --- |
| NVIDIA SHIELD | Required Android TV reference | Check physical remote controls, provider playback, performance, long sessions and hardware output |
| Other Android TV, phones and tablets | Experimental, API 24+ | Use Android Studio for repeatable regressions, layouts, rotation and accessibility. Record physical device coverage separately |
| Dashboard | Family administration | Chrome setup, keyboard access, narrow layouts and two-session tests |
| Nuvora Server | Linux amd64 and arm64 | Startup, generated video relay and decode, revocation and database recovery for each image |
| Browser | Dashboard and profile tools | Playback checks use a test-only page |
| Desktop and Apple | Development only | Outside beta playback qualification |

For the TV checks above, set `ANDROID_SERIAL` as described under [Android TV hardware test](#android-tv-hardware-test). Each suite interrupts foreground playback. Use an authorized idle device. The regular APK and stored library remain separate. Use only a trusted old source tree for the upgrade check because Gradle executes build scripts.

```sh
npm run test:tv -- all
npm run test:tv -- family
NUVORA_TV_BASELINE=/path/to/previous/source npm run test:tv -- upgrade
npm run test:tv -- soak
```

Use `npm run test:tv -- restart` to repeat the offline library, cold start, pairing and movie recovery checks. After a failed full run, fix and repeat the failed suite. To continue from an independent phase with fresh fixtures, use `npm run test:tv -- remaining local-guide-refresh` with the appropriate phase ID. Always include the initial phase for paired restart checks. Keep results for every phase.

Choose physical checks during development according to the change. Use focused suites for individual features, broader regression for cross-cutting changes and the soak for long-running playback or memory risks. Record the results before merging. The [release workflow](release.md) reuses CI and requires no separate hardware run. See the [first beta report](../PROGRESS.md#2026-12-22--beta-1-candidate-report) for earlier results and limitations.

The upgrade check installs an earlier build under a new random test ID, imports a generated movie, saves a favorite and position, then installs the new test APK in place and resumes playback. The soak alternates generated HLS live and MP4 playback through the guide and library for at least two hours. Each 10-second interval must advance by more than 120 rendered frames. It records process PSS, allocated native heap and open file descriptors every five cycles. On Android 11 SHIELD devices it also verifies that successive players use the same live playback thread. Review memory trends separately from the playback result. See the [release audit](release-audit.md) for the remaining hardware findings. Check uninterrupted long streams, live providers, HDR and audible output separately.
