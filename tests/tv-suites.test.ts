import assert from "node:assert/strict";
import { test } from "node:test";
import { tvPhases } from "./tv-suites.ts";

test("TV checks require an explicit selection and reject invalid combinations", () => {
  assert.deepEqual(tvPhases([]), []);
  assert.deepEqual(tvPhases(["list"], "connected"), []);
  for (const args of [
    ["typo"],
    ["live", "typo"],
    ["live", "all", "extra"],
    ["priority", "connected"],
    ["pages-hd", "connected"],
    ["guide", "connected"],
    ["live-focus", "connected"],
    ["devices", "standalone"],
    ["direct", "standalone"],
    ["lifecycle", "standalone"],
  ])
    assert.throws(() => tvPhases(args), /Usage/);
});

test("focused TV checks skip unrelated setup, playback and restart phases", () => {
  assert.deepEqual(tvPhases(["recording"]), [
    "local-recording",
    "local-recording-restore",
    "connected-recording",
    "connected-recording-restore",
  ]);
  assert.deepEqual(tvPhases(["restart", "standalone"]), ["local", "local-restore"]);
  assert.deepEqual(tvPhases(["restart", "connected"]), ["pair", "unavailable", "restore"]);
  assert.deepEqual(tvPhases(["navigation"]), ["local-navigation"]);
  assert.deepEqual(tvPhases(["channels"]), ["local-channels", "connected-channels"]);
  assert.deepEqual(tvPhases(["priority"]), ["local-priority"]);
  assert.deepEqual(tvPhases(["mixed"]), ["local-mixed"]);
  assert.deepEqual(tvPhases(["pages-hd"]), Array<string>(3).fill("local-pages-hd"));
  const performance = tvPhases(["performance"]);
  assert.equal(performance.filter((phase) => phase === "local-startup").length, 10);
  assert.equal(performance.filter((phase) => phase === "local-pages").length, 3);
  assert.deepEqual(performance.slice(-3), ["local-browsing", "local-output", "connected-output"]);
  assert.deepEqual(tvPhases(["soak"]), ["local-soak"]);
  assert.deepEqual(tvPhases(["browsing"]), ["local-browsing"]);
  assert.deepEqual(tvPhases(["upgrade"]), ["local-upgrade", "local-upgrade-restore"]);
  assert.deepEqual(tvPhases(["live-focus"]), ["local-live-focus"]);
  assert.deepEqual(tvPhases(["sync"]), ["local-sync", "connected-sync"]);
  assert.deepEqual(tvPhases(["family", "standalone"]), ["local-sync"]);
  assert.deepEqual(tvPhases(["family"]), ["local-sync", ...tvPhases(["family", "connected"])]);
  assert.deepEqual(tvPhases(["family", "connected"]), [
    "connected-family-sync",
    "connected-family-return",
    "connected-direct",
    "connected-lifecycle",
    "connected-devices",
  ]);
  assert.deepEqual(tvPhases(["direct"]), ["connected-direct"]);
  assert.deepEqual(tvPhases(["servers"]), ["local-servers", "connected-servers"]);
  assert.deepEqual(tvPhases(["unified"]), ["local-unified", "connected-unified"]);
  assert.deepEqual(tvPhases(["folders"]), ["local-folders", "connected-folders"]);
  assert.deepEqual(tvPhases(["debrid"]), ["local-debrid", "connected-debrid"]);
  assert.deepEqual(tvPhases(["addons"]), ["local-addons", "connected-addons"]);
  assert.deepEqual(tvPhases(["output"]), ["local-output", "connected-output"]);
  assert.deepEqual(tvPhases(["advanced"]), ["local-advanced", "connected-advanced"]);
  assert.deepEqual(tvPhases(["series"]), ["local-series", "connected-series"]);
  assert.deepEqual(tvPhases(["controls"]), [
    "local-controls",
    "local-controls-restore",
    "connected-controls",
    "connected-controls-restore",
  ]);
  assert.deepEqual(tvPhases(["seek"]), [
    "local-seek-defaults",
    "local-seek",
    "connected-seek-defaults",
    "connected-seek",
  ]);
  assert.deepEqual(tvPhases(["seek", "connected"]), ["connected-seek-defaults", "connected-seek"]);
  assert.deepEqual(tvPhases(["speed"]), ["local-speed", "connected-speed"]);
  assert.deepEqual(tvPhases(["speed", "connected"]), ["connected-speed"]);
  assert.deepEqual(tvPhases(["tracks"]), [
    "local-track-defaults",
    "local-tracks",
    "connected-track-defaults",
    "connected-tracks",
  ]);
  assert.deepEqual(tvPhases(["tracks", "connected"]), [
    "connected-track-defaults",
    "connected-tracks",
  ]);
  assert.deepEqual(tvPhases(["lifecycle"]), ["connected-lifecycle"]);
  assert.deepEqual(tvPhases(["devices"]), ["connected-devices"]);
  assert.deepEqual(tvPhases(["catalog"]), ["local-catalog", "connected-catalog"]);
  assert.deepEqual(tvPhases(["catalog", "connected"]), ["connected-catalog"]);
  assert.deepEqual(tvPhases(["radio"]), ["local-radio", "connected-radio"]);
  assert.deepEqual(tvPhases(["radio", "standalone"]), ["local-radio"]);
  assert.deepEqual(tvPhases(["catchup"]), ["local-catchup", "connected-catchup"]);
  assert.deepEqual(tvPhases(["catchup", "connected"]), ["connected-catchup"]);
  assert.deepEqual(tvPhases(["artwork"]), ["local-artwork", "connected-artwork"]);
  assert.deepEqual(tvPhases(["guide-refresh"]), ["local-guide-refresh", "connected-guide-refresh"]);
  assert.deepEqual(tvPhases(["guide-refresh", "connected"]), ["connected-guide-refresh"]);
  assert.deepEqual(tvPhases(["live"], "standalone"), ["local-live"]);
  assert.deepEqual(tvPhases(["guide"]), ["local-guide"]);
  assert.deepEqual(tvPhases(["xtream"]), ["local-xtream"]);
});

test("explicit regression runs preserve playback checkpoint dependencies in each mode", () => {
  const local = [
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
  ];
  const connected = [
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
  ];
  assert.deepEqual(tvPhases([], "standalone"), local);
  assert.deepEqual(tvPhases(["all", "connected"]), connected);
  assert.deepEqual(tvPhases(["all"]), [...local, ...connected]);
  assert.deepEqual(tvPhases(["remaining", "connected-guide-refresh"]), connected);
  for (const phase of [
    "unknown",
    "restore",
    "unavailable",
    "local-restore",
    "connected-tracks",
    "local-seek",
  ])
    assert.throws(() => tvPhases(["remaining", phase]), /Usage/);
});
