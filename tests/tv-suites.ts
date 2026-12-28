export const tvHelp = `Usage: npm run test:tv -- <suite> [standalone|connected]
  restart        Library, guide, pairing and resume through cold starts
  upgrade        Retain local favorites and resume across a test APK update (standalone)
  performance    Repeated activity starts, paged Home, recycling and playback (both modes)
  channels       Private Android TV rows, PIN checks and profile cleanup
  navigation     Settings category focus and D-pad return targets (standalone)
  pages          Paged Home with delayed artwork in two memory profiles (standalone)
  pages-hd       Focus, frames and actual decode sizes with full-HD backdrops (standalone)
  mixed          Thirty minutes of alternating live and movie playback (standalone)
  priority       Ranked catalog Play, Resume, deadline and Show sources (standalone)
  browsing       Repeated Home rail scrolling, focus, memory and frame times (standalone)
  soak           Two-hour live and movie playback loop with guide navigation (standalone)
  family         Offline restore, profile sync, cold-start PIN, grants, Direct and device revocation
  direct         Direct playlist recording, offline edits and playback expiry (connected)
  sync           Offline backup restore, connected edits and immediate account sync
  unified        Version matching, playback, Discover seasons, watchlist and Back focus
  folders        WebDAV and optional Samba playback and rescan
  debrid         Cloud accounts, source resolution, playback and resume
  addons         Addon installation, partial failure, subtitle playback and resume
  servers        Personal Jellyfin, Plex and Emby playback and revocation
  output         Startup, display modes, video decoders and audio output
  recording      Timeshift, MPEG-TS, HLS, DASH recording and local replay
  advanced       Live multiview, playlist selection, audio, reconnection and fallback
  series         Season picker, episode order, countdown, watched status and intro and credit skips
  controls       Picture, delays, chapters, playback statistics, restart and reset
  seek           Save jump intervals, restart, seek and resume movies and episodes
  speed          Movie and episode speed, pause, reauthorization and reset
  tracks         Playback defaults, restart, forced subtitles and manual track selection
  lifecycle      Release, resume and revoke playback across app switches (connected)
  devices        Review, cancel and confirm sign-out of other devices (connected)
  catalog        Xtream cancellation, favorites and playback during refresh
  radio          Xtream radio import, audio playback, retry and refresh
  catchup        Replay an archived Xtream programme and return to the guide
  artwork        Programme images, fallback and guide focus
  guide-refresh  Page through live updates and return from playback
  live-focus     Live card focus and playback after a failed history write (standalone)
  live           Channel order, logos, switching, overlays and history
  guide          Portal, XMLTV, filters and reminders (standalone)
  xtream         Provider import, refresh and movie playback (standalone)
  all            Full regression including process restarts
  remaining ID   Run from an independent phase of all in a fresh test application
  list           Show this help without contacting a TV`;

export function tvPhases(args: string[], legacyMode?: string): string[] {
  if (args[0] === "remaining" && args.length === 2) {
    const phases = tvPhases(["all"]);
    const start = phases.indexOf(args[1] ?? "");
    const phase = phases[start];
    if (
      !phase ||
      phase === "restore" ||
      phase === "unavailable" ||
      phase.endsWith("-restore") ||
      /-(seek|tracks)$/.test(phase)
    )
      throw new Error(tvHelp);
    return phases.slice(start);
  }
  const [suite = legacyMode ? "all" : "list", mode = legacyMode ?? "all"] = args;
  if (args.length > 2 || !["all", "standalone", "connected"].includes(mode))
    throw new Error(tvHelp);
  const local = mode !== "connected";
  const connected = mode !== "standalone";
  switch (suite) {
    case "list":
      return [];
    case "family":
      return [
        ...(local ? ["local-sync"] : []),
        ...(connected
          ? [
              "connected-family-sync",
              "connected-family-return",
              "connected-direct",
              "connected-lifecycle",
              "connected-devices",
            ]
          : []),
      ];
    case "direct":
    case "devices":
    case "lifecycle":
      if (!connected) throw new Error(tvHelp);
      return [`connected-${suite}`];
    case "restart":
      return [
        ...(local ? ["local", "local-restore"] : []),
        ...(connected ? ["pair", "unavailable", "restore"] : []),
      ];
    case "upgrade":
      if (!local) throw new Error(tvHelp);
      return ["local-upgrade", "local-upgrade-restore"];
    case "performance":
      if (!local || !connected) throw new Error(tvHelp);
      return [
        ...Array<string>(10).fill("local-startup"),
        ...tvPhases(["pages"]),
        "local-browsing",
        "local-output",
        "connected-output",
      ];
    case "pages":
    case "pages-hd":
      if (!local) throw new Error(tvHelp);
      return Array<string>(3).fill(`local-${suite}`);
    case "navigation":
    case "mixed":
    case "priority":
    case "browsing":
    case "soak":
    case "live-focus":
    case "guide":
    case "xtream":
      if (!local) throw new Error(tvHelp);
      return [`local-${suite}`];
    case "controls":
      return [
        ...(local ? ["local-controls", "local-controls-restore"] : []),
        ...(connected ? ["connected-controls", "connected-controls-restore"] : []),
      ];
    case "seek":
      return [
        ...(local ? ["local-seek-defaults", "local-seek"] : []),
        ...(connected ? ["connected-seek-defaults", "connected-seek"] : []),
      ];
    case "tracks":
      return [
        ...(local ? ["local-track-defaults", "local-tracks"] : []),
        ...(connected ? ["connected-track-defaults", "connected-tracks"] : []),
      ];
    case "recording":
      return [
        ...(local ? ["local-recording", "local-recording-restore"] : []),
        ...(connected ? ["connected-recording", "connected-recording-restore"] : []),
      ];
    case "channels":
    case "sync":
    case "unified":
    case "folders":
    case "debrid":
    case "addons":
    case "servers":
    case "output":
    case "advanced":
    case "series":
    case "speed":
    case "catalog":
    case "radio":
    case "catchup":
    case "artwork":
    case "guide-refresh":
    case "live":
      return [...(local ? [`local-${suite}`] : []), ...(connected ? [`connected-${suite}`] : [])];
    case "all":
      return [
        ...(local
          ? [
              "local",
              "local-restore",
              "local-guide-refresh",
              "local-artwork",
              "local-catchup",
              "local-radio",
              "local-catalog",
              "local-controls",
              "local-controls-restore",
              "local-servers",
              "local-addons",
              "local-unified",
              "local-folders",
              "local-debrid",
              "local-output",
              "local-recording",
              "local-recording-restore",
              "local-advanced",
              "local-series",
              "local-speed",
              "local-seek-defaults",
              "local-seek",
              "local-track-defaults",
              "local-tracks",
            ]
          : []),
        ...(connected
          ? [
              "connected-guide-refresh",
              "connected-artwork",
              "connected-catchup",
              "connected-radio",
              "connected-catalog",
              "connected-controls",
              "connected-controls-restore",
              "connected-servers",
              "connected-addons",
              "connected-unified",
              "connected-folders",
              "connected-debrid",
              "connected-output",
              "connected-recording",
              "connected-recording-restore",
              "connected-advanced",
              "connected-series",
              "connected-speed",
              "connected-seek-defaults",
              "connected-seek",
              "connected-track-defaults",
              "connected-tracks",
              "pair",
              "unavailable",
              "restore",
              "connected-lifecycle",
              "connected-devices",
            ]
          : []),
      ];
    default:
      throw new Error(tvHelp);
  }
}
