# Watch together on Android

Use a phone, tablet or Android TV with a Nuvora Server that supports watch parties. Each viewer signs in to the same server and unlocks a **different profile**. Two viewers can share an account if it has enough profiles and playback slots. Remote viewers need their own [working connection to the server](deployment.md#remote-access).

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

Run `npm run test:android:party` on [paired Android Studio virtual devices](platforms.md#android-studio-virtual-devices). The phone hosts a movie and the TV hosts a series. The test checks code entry, readiness, selection of separate addon streams, rejection of a longer cut, guest buffering and recovery, host controls, Play next and room closure. It samples each Media3 playback position 40 times over five seconds per scenario. This measures player position differences. Display and audio output latency require separate measurements.

Repeat on virtual phone, tablet and TV with authorized providers and a remote viewer. Include a late join, exhausted stream limit, host interruption, code rotation, removal and independent resume points. Repeat with WebSocket upgrades disabled. Check the D-pad, touch controls and dismissal paths. Use the SHIELD only for behavior that needs physical hardware.

For the eight-viewer, two-hour device run, measure steady playback drift at the 95th percentile against a 500 ms target. Check that control updates arrive within one second and a recovered guest catches up within three seconds. Measure command delivery separately from the scheduled 1.5 second start delay. Report only aggregate timings, counts and status. Keep codes, names and connection details out of captures.
