# Watch together on Android

Use a phone, tablet or Android TV with a Nuvora Server that supports watch parties. Each viewer signs in to the same server and unlocks a **different profile**. Two viewers can share an account if it has enough profiles and playback slots.

## Watching from another network

A **remote viewer** reaches your Nuvora Server from outside its local network, for example from another home or over cellular data. A phone on home Wi-Fi and a SHIELD on the same home network are both local, even if the video comes from an internet provider.

The invitation code identifies the room. Each viewer still needs a [working route to the server](deployment.md#remote-access) and access to a playable copy. When everyone is on the same home network, no remote setup is needed.

## Host a party

1. Find a movie or episode in the Android catalog. Open its actions menu and choose **Start watch party**. On a remote, you can hold Select to open the title or episode actions.
2. Choose **Play from beginning** or **Resume** when available. Pick a source as you would for normal playback. The video prepares paused.
3. Share the eight digits in **Watch party** privately. The code works for ten minutes. **New invitation code** replaces it without interrupting anyone already in the room.
4. Check the names and readiness indicators. Choose **Start watching** when you want to begin. Anyone still choosing a source will catch up when ready.

Open **Watch party** in the player to see participants again. Up to eight viewers can take part, including the host. The host can remove a viewer, which also changes the code. **End watch party** closes the room for everyone.

## Join a party

1. Choose **Join party** on Home. On smaller screens, look beside Search for the screen and viewers icon.
2. Enter the code, including any leading zeroes. Choose **Check code**, confirm the host and title, then **Join and choose source**.
3. Pick your own playable copy. You can use a different provider or addon. Each viewer needs access to the title through their own profile. Provider and account limits still apply.

Your profile name and playback status are visible to the room. The party does not distribute video, source links or credentials. Your audio, subtitle and picture choices stay local. Progress is saved for your own profile once playback starts.

## During playback

- The host controls play, pause and seeking. Guests can select **Resync**, change their own source or leave. Speed controls, automatic skips and automatic episode changes are disabled during a party.
- When a guest buffers, everyone else keeps watching. The player catches up automatically when ready. If the host buffers, the room waits for the host.
- At the end of an episode, the room stays open. Only the host can choose **Play next** when the catalog has a released next episode. Each player checks its previous source again or asks for a selection. The new episode waits for the host to start it.
- Keep the player open. Leaving playback or stopping the app leaves the party and ends it if you host. A brief network interruption allows reconnection. After about eight seconds without the host the room pauses. After about 30 seconds it closes. Restarting the server also closes all rooms.

## Troubleshooting

| What you see | What to check |
| --- | --- |
| Party actions are missing | Use a connected profile on a supported server. Starting a room requires a catalog movie or series with an IMDb identifier. Offline mode, live TV, recordings and titles known only by a provider-specific ID are outside this release. |
| The code fails | Check the server, all eight digits, the profile and whether the host replaced the code. Wait a minute after too many attempts. |
| No playable source | Check your own assignments, provider access and available stream slots. The host cannot grant access through an invitation. |
| A different version is required | Choose seekable video with a known runtime within five seconds of the host’s copy. Different edits, intros and ads can still shift the picture even when runtimes match. |
| Playback falls behind | Try **Resync** or a more reliable version. For a remote server, check that the proxy forwards WebSocket upgrades. The app also polls when the socket is unavailable. |

## Verification before release

Run `npm run check` with the isolated database runner and `npm run test:android` with the Android SDK. The latter uses disposable HTTPS sessions and simulated players. The Android unit suite also advances eight simulated device clocks through two hours.

**Automated synchronization.** Run `npm run test:android:party` on [paired Android Studio virtual devices](platforms.md#android-studio-virtual-devices). Both players sign in to a disposable Rust server with temporary accounts and play generated clips from test addons. The phone hosts a movie and the TV hosts a series. The test checks code entry, readiness, rejection of a longer cut, guest buffering and recovery, host controls, Play next and room closure. It samples each Media3 playback position 40 times over five seconds per scenario. Display and audio output latency require separate measurements.

**Eight-player endurance.** On the same two virtual devices, run `npm run test:android:party -- --probe` for a one-minute setup check, then `npm run test:android:party -- --soak` for two hours. Each emulator runs the normal player and three additional Media3 players with their own sessions, profiles and party clients. The probe expires all eight access tokens a quarter second before the second seek and checks that every session renews. The full run uses normal session lifetimes. The host seeks every 20 seconds. The test requires eight participants throughout, checks all 360 seek acknowledgements within one second and compares 22,680 guest positions to the host. Guest drift at p95 must stay within 500 ms. Keep the workstation awake. This measures eight simultaneous players on two emulator instances. It does not cover eight independent devices, remote networks, audio output or display latency.

**Polling fallback.** Run `npm run test:android:party -- --polling` to repeat both scenarios behind a local test proxy that refuses WebSocket upgrades. The fixture checks that party upgrades were actually refused. This leaves the live service untouched.

**Provider playback on the LAN.** Use the SHIELD and a phone emulator with the [existing accounts on the persistent Rust server](local-library.md#accounts-and-private-data).

1. Verify the running server advertises `watchPartyVersion` in [the signed-in session](api.md#watch-parties). A successful library login or search alone cannot confirm party support.
2. Unlock distinct existing profiles. Verify each has access to the title and an available stream slot. If support or access is missing, record the blocker and leave the service and accounts unchanged.
3. Host a movie on the phone and a series on the SHIELD. Select authorized provider streams on both clients and include an addon. Check matching sources first, then try two different providers. Confirm both videos advance, follow host controls and recover from buffering. Check physical remote and touch controls, dismissal and Play next. Repeat the touch flow on a tablet emulator.
4. End the party and verify that both stream slots are free. Reopen each profile in a fresh session to confirm that the server saved progress independently. See the [LAN test results](../PROGRESS.md#2027-01-01--watch-parties-with-real-providers).

**Off-network playback.** Repeat with a viewer outside the server’s LAN using an existing remote connection. Confirm sign-in, joining, provider playback, host controls and reconnection after an interruption. Two emulators on the same PC exercise local networking.

Use the isolated setup for forced failures and permission changes. Include a late join, exhausted stream limit, host interruption, code rotation, removal and a run with WebSocket upgrades disabled.

For the eight-viewer, two-hour device run, measure steady playback drift at the 95th percentile against a 500 ms target. Check that control updates arrive within one second and a recovered guest catches up within three seconds. Measure command delivery separately from the scheduled 1.5 second start delay. Report only aggregate timings, counts and status. Keep codes, names and connection details out of captures.
