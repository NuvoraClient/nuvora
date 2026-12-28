# Nuvora Android 0.2.0-beta.4

Continue watching and Next up now open details. Hold a card to resume, pick a source or hide it without losing progress. Browse with smoother artwork transitions, add rows to Android TV Home and choose how Nuvora picks a stream. This build enables future in-app updates.

**Upgrading from beta 3?** Install the signed APK over your existing app once. For family libraries, upgrade Server first. [Check the download and installation steps](https://github.com/NuvoraClient/nuvora/blob/android-v0.2.0-beta.4/docs/beta-4.md#upgrade-from-beta-3).

## What changed on Home

| Beta 3 · Playback controls in the header | Beta 4 · Preview above the selected card |
| --- | --- |
| ![Beta 3 preview with Resume, Sources and a heart button](https://raw.githubusercontent.com/NuvoraClient/nuvora/v0.2.0-beta.3/docs/images/android-continue.png) | ![The same Westward episode with a larger backdrop and progress on the card](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-continue.png) |

- **Press Select** on Continue watching or Next up to open details with the right episode selected. In beta 3, this started playback immediately. Select the episode to play it.
- **Hold Select or long-press** a title or episode to resume, choose a source, edit My list and Collections, or change watched status. **Hide from Continue watching** removes it from the row and keeps your saved position.
- **Series details** put focus on the episode. Hold it for episode and season actions. Jellyfin, Plex and Emby users can pick a specific edition with **Choose source**.

| Hold a title | Hold an episode |
| --- | --- |
| ![Title actions including View details and Resume](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-title-actions.png) | ![Episode actions including season watched status and Hide from Continue watching](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-episode-actions.png) |

## Smoother browsing and search

| TV sidebar | Series filters |
| --- | --- |
| ![Focus spans the Home icon and label](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-sidebar.png) | ![A single Filters button above the series preview](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-grid-tv.png) |

- **Startup and artwork.** Home prepares the first visible cards, gives artwork up to two seconds and loads nearby rows in the background. A per-profile encrypted cache reuses artwork across launches. Backdrops, title logos and text fade together. Saved titles can appear while the catalog loads.
- **Search.** Matches appear as each provider responds. Down takes you into the results, Up from the first row returns to the query and late arrivals leave your selection in place.
- **TV navigation.** Sidebar icons stay put when the labels collapse. Left from Settings returns to your category and Right restores its last control. Movies and Series group catalog, genre, year and sort under **Filters**.
- **Phones and tablets.** See the new [bottom tabs](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-home-phone.png) and [tablet grid](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-grid-tablet.png). Android gets a new launcher icon and TV gets a wide Nuvora banner.

In our [SHIELD test with simulated providers](https://github.com/NuvoraClient/nuvora/blob/android-v0.2.0-beta.4/docs/performance.md#search-with-a-slow-catalog), the first series appeared in **229–378 ms** while the movie provider took over two seconds. Results depend on the provider and device.

## Choose what plays

Open **Settings → Playback → Automatic source selection**. Provider first stays the default. For example, suppose you prefer 4K and two providers return eligible copies of the same movie within your wait time.

| Mode | First provider offers 1080p, second offers 4K |
| --- | --- |
| Provider first | Plays the 1080p copy from your preferred provider. |
| Best match | Picks the 4K copy from the second provider. |
| Always ask | Opens the picker so you can compare both. |

Set resolution, HDR, audio language, codec, maximum file size, provider order and wait time per profile or device. Automatic limits leave other copies available to pick manually.

| Source preferences | Android TV Home rows |
| --- | --- |
| ![Automatic selection with profile and device settings](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-source-settings.png) | ![Four optional Android TV channels, all off by default](https://raw.githubusercontent.com/NuvoraClient/nuvora/android-v0.2.0-beta.4/docs/images/android-tv-channels.png) |

## Bring Nuvora to Android TV Home

In **Settings → Home & navigation → Android TV channels**, enable Continue watching, Next up, Combined or Watchlist separately. Combined lists a series once. The first three rows use 16:9 artwork with episode badges and episode stills when available. Watchlist keeps posters.

Sharing starts off. **Everyone using the TV can see shared titles and artwork.** Opening protected details still requires the profile PIN. [Check launcher support and privacy settings](https://github.com/NuvoraClient/nuvora/blob/android-v0.2.0-beta.4/docs/family.md#android-tv-home-screen).

## Future updates

After this one-time manual install, **Settings → System → Updates** checks for compatible signed releases. Choose **Update now** and confirm in Android, or choose **Later** to defer the offer. If a server no longer supports your build, you can retry, change servers or use the separate Offline library.
