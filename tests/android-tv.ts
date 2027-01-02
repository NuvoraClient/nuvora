import assert from "node:assert/strict";
import { execFile, execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:https";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { promisify } from "node:util";
import { gzipSync } from "node:zlib";
import { connect } from "../packages/database/index.ts";
import { addonFixture } from "./addon-fixture.ts";
import { androidTLS } from "./android-tls.ts";
import { debridFixture } from "./debrid-fixture.ts";
import { token } from "./fixture-crypto.ts";
import { mediaServerFixture } from "./media-server-fixture.ts";
import { portalFixture } from "./portal-fixture.ts";
import { rustHTTP } from "./rust-http.ts";
import { disposable } from "./rust-process.ts";
import { tvHelp, tvPhases } from "./tv-suites.ts";
import { catalogFixture } from "./xtream-benchmark.ts";
import { xtreamFixture } from "./xtream-fixture.ts";

const phases = tvPhases(process.argv.slice(2), process.env.NUVORA_TV_SUITE);
const upgrade = phases.includes("local-upgrade");
const baseline = process.env.NUVORA_TV_BASELINE;
if (upgrade) assert.ok(baseline, "Set NUVORA_TV_BASELINE to a trusted earlier source tree");
const direct = phases.includes("connected-direct");
let offline = false;
let deniedRenewals = 0;
if (!phases.length) {
  console.log(tvHelp);
  process.exit(0);
}
console.log(`TV phases: ${phases.join(", ")}`);

const serial = process.env.ANDROID_SERIAL;
assert.ok(serial, "Set ANDROID_SERIAL to the authorized test TV");
const run = promisify(execFile);
const adb = async (...args: string[]) =>
  (
    await run("adb", ["-s", serial, ...args], {
      timeout:
        args.includes("local-soak") || args.includes("local-mixed")
          ? 7500000
          : args.includes("local-restore") || args.includes("pair")
            ? 480000
            : args.includes("instrument")
              ? 180000
              : 120000,
    })
  ).stdout.trim();
assert.equal(await adb("get-state"), "device");
assert.match(await adb("shell", "pm", "list", "features"), /android.software.leanback/);
const pkg = `dev.nuvora.tvtest.t${randomBytes(8).toString("hex")}`;
const dir = await mkdtemp(join(tmpdir(), "nuvora-tv-"));
const web = join(dir, "dist/web");
const db = await connect(undefined, disposable());

// Keep the instrumentation and fixture trust anchor out of all normal APKs.
async function build(cert: string, dir: string, sourceTree = ".") {
  for (const file of [
    "gradlew",
    "gradle",
    "settings.gradle.kts",
    "gradle.properties",
    "app/build.gradle.kts",
    "app/src/main",
  ])
    await cp(join(sourceTree, "apps/android", file), join(dir, file), { recursive: true });
  const main = join(dir, "app/src/main");
  for (const source of ["core/kotlin", "packages/metadata/kotlin"])
    await cp(join(sourceTree, source), join(main, "java/dev/nuvora/player"), { recursive: true });
  const manifest = join(main, "AndroidManifest.xml");
  await writeFile(
    manifest,
    (await readFile(manifest, "utf8"))
      .replace(
        "<application ",
        '<application android:testOnly="true" android:networkSecurityConfig="@xml/fixture" ',
      )
      .replace('android:exported="true"', 'android:exported="false"')
      .replace(
        "</application>",
        `<provider android:name="dev.nuvora.player.TvDrive" android:authorities="${pkg}.drive" android:grantUriPermissions="true" android:exported="false"/><activity android:name="dev.nuvora.player.TvCover" android:exported="false"/></application>`,
      )
      .replace(
        "</manifest>",
        `<instrumentation android:name="dev.nuvora.player.TvSmoke" android:targetPackage="${pkg}"/></manifest>`,
      ),
  );
  await mkdir(join(main, "res/raw"), { recursive: true });
  await cp(cert, join(main, "res/raw/fixture.crt"));
  await writeFile(
    join(main, "res/xml/fixture.xml"),
    `<network-security-config>
    <domain-config cleartextTrafficPermitted="false"><domain>127.0.0.1</domain>
    <trust-anchors><certificates src="@raw/fixture"/></trust-anchors></domain-config>
  </network-security-config>`,
  );
  // Point only the disposable build at the loopback provider contracts.
  const catalog = join(main, "java/dev/nuvora/player/Cinemeta.kt");
  const original = await readFile(catalog, "utf8");
  const local = original
    .replace('const val origin="https://v3-cinemeta.strem.io"', "val origin=TvSmoke.fixtureOrigin")
    .replace("private val hosts=setOf(", "private val hosts=setOf(URI(origin).rawAuthority,");
  assert.ok(!local.includes("v3-cinemeta.strem.io"));
  await writeFile(catalog, local);
  const model = join(main, "java/dev/nuvora/player/LibraryModel.kt");
  const source = await readFile(model, "utf8");
  const endpoint = "cloudEndpoint: (DebridService) -> String = { it.origin }";
  assert.ok(source.includes(endpoint));
  await writeFile(
    model,
    source.replace(endpoint, endpoint.replace("it.origin", "TvSmoke.fixtureOrigin")),
  );
  await cp("tests/TvDrive.kt", join(main, "java/dev/nuvora/player/TvDrive.kt"));
  await cp("tests/TvSmoke.kt", join(main, "java/dev/nuvora/player/TvSmoke.kt"));
  execFileSync(
    "./gradlew",
    ["--no-daemon", "--max-workers=4", `-PnuvoraId=${pkg}`, ":app:assembleDebug"],
    { cwd: dir, stdio: "inherit" },
  );
}

let recovering = false;
let stallSegment = false;
let testingCatalog = false;
let pageRun = 0;
let cancelledArt = 0;
let preferredRequests = 0;
let streamingHome = false;
let releaseShelf: (() => void) | undefined;
let previewChannels = false;
let davOffline = false;
let mediaUnavailable = false;
let apiRequests = 0;
const restoreStatuses: number[] = [];
let measureRestore = false;
let replays = 0;
let radioRequests = 0;
let radioReady = false;
let denied = 0;
const artworkRequests: string[] = [];

async function test(port: number, issueCode: () => Promise<string>) {
  const samba = phases.some((p) => p.endsWith("-folders"))
    ? process.env.NUVORA_SAMBA_FIXTURE
    : undefined;
  if (samba) assert.ok(/^\d{4,5}$/.test(samba) && Number(samba) <= 65535);
  const socket = `tcp:${port}`;
  const component = `${pkg}/dev.nuvora.player.TvSmoke`;
  await adb("reverse", "--no-rebind", socket, socket);
  let forwarded = false;
  try {
    if (samba) {
      await adb("reverse", "--no-rebind", `tcp:${samba}`, `tcp:${samba}`);
      forwarded = true;
    }
    const apk = "app/build/outputs/apk/debug/app-debug.apk";
    const original = join(dir, upgrade ? "baseline" : ".", apk);
    assert.match(await adb("install", "-t", original), /Success/);
    try {
      if (Number(await adb("shell", "getprop", "ro.build.version.sdk")) >= 33)
        await adb("shell", "pm", "grant", pkg, "android.permission.POST_NOTIFICATIONS");
      type Checkpoint = { seconds: number; revision: number };
      let saved: Checkpoint | undefined;
      for (const phase of phases) {
        console.log(`Running ${phase}`);
        if (phase === "local-upgrade-restore") {
          assert.match(await adb("install", "-r", "-t", join(dir, apk)), /Success/);
        }
        // The restart test intentionally saves a library and caches the
        // empty catalog response. Guide refresh needs a fresh Offline profile
        // with the populated catalog. Clear only this run's random test app.
        if (phase === "local-guide-refresh" && phases.includes("local-restore")) {
          assert.equal(await adb("shell", "pm", "clear", pkg), "Success");
        }
        artworkRequests.length = 0;
        cancelledArt = 0;
        replays = 0;
        radioRequests = 0;
        pageRun = phase === "local-pages" || phase === "local-pages-hd" ? pageRun + 1 : 0;
        testingCatalog = phase.endsWith("-catalog");
        previewChannels = phase.endsWith("-channels");
        streamingHome =
          phase === "local-priority" || phase.endsWith("-guide-refresh") || phase.endsWith("-sync");
        radioReady = false;
        recovering = false;
        stallSegment = true;
        if (phase.startsWith("connected-")) {
          await db.query("UPDATE accounts SET playback_limit=$1 WHERE NOT admin", [
            phase === "connected-advanced" ? 2 : 1,
          ]);
        }
        denied = 0;
        const focusedAccount = phase.startsWith("connected-");
        const returning = phase === "connected-family-return";
        const before =
          phase === "connected-devices" || phase === "connected-lifecycle"
            ? (await db.query<Checkpoint>("SELECT seconds,revision FROM media WHERE kind='vod'"))[0]
            : undefined;
        mediaUnavailable = phase === "unavailable";
        measureRestore = mediaUnavailable || phase === "restore";
        restoreStatuses.length = 0;
        const output = await adb(
          "shell",
          "am",
          "instrument",
          "-w",
          "-r",
          "-e",
          "phase",
          phase,
          "-e",
          "port",
          String(port),
          ...(pageRun ? ["-e", "profile", pageRun === 2 ? "low" : "auto"] : []),
          ...(samba ? ["-e", "samba", samba] : []),
          ...(phase === "pair" || (focusedAccount && !returning)
            ? ["-e", "code", await issueCode()]
            : []),
          component,
        );
        console.log(output);
        assert.match(output, /INSTRUMENTATION_CODE: -1/);
        if (phase === "connected-sync" || phase === "connected-channels" || returning)
          await db.query("DELETE FROM profiles WHERE name='TV guest'");
        if (phase === "connected-direct") {
          assert.ok(!offline && deniedRenewals > 0);
          assert.equal(
            (await db.query("SELECT ref FROM direct_activity WHERE favorite")).length,
            1,
          );
        }
        if (phase === "unavailable" || phase === "restore") {
          assert.equal(measureRestore, false, "restored Home should load");
          // The pair phase expires the access token before the first restart.
          assert.deepEqual(
            restoreStatuses,
            mediaUnavailable ? [401, 200] : [200],
            "restore should verify the account once after any required renewal",
          );
        }
        if (pageRun) {
          assert.ok(!artworkRequests.includes("unexpected credentials"));
          console.log(
            "Home image requests",
            artworkRequests.length,
            "cancelled before response",
            cancelledArt,
          );
          if (phase === "local-pages-hd") {
            const requests = artworkRequests.filter((key) => key.startsWith("tt"));
            console.log(
              "HD requests (posters, backgrounds, logos):",
              ["p", "b", "l"].map((type) => requests.filter((key) => key.endsWith(type)).length),
              "unique",
              new Set(requests).size,
            );
          }
        }
        if (phase === "local-priority") assert.equal(preferredRequests, 6);
        if (phase.endsWith("-radio")) {
          assert.ok(denied > 0);
          assert.ok(radioRequests >= (focusedAccount ? 2 : 1));
          assert.deepEqual(
            await db.query("SELECT id FROM media WHERE live_watched IS NOT NULL"),
            [],
          );
        }
        if (testingCatalog)
          assert.deepEqual(await db.query("SELECT 1 FROM playlist_uploads LIMIT 1"), []);
        if (phase.endsWith("-catchup")) assert.ok(replays > 0);
        if (phase.endsWith("-artwork"))
          assert.deepEqual([...new Set(artworkRequests)], ["poster", "redirect"]);
        const [progress] = await db.query<Checkpoint>(
          "SELECT seconds,revision FROM media WHERE kind='vod'",
        );
        assert.deepEqual(await db.query("SELECT id FROM playbacks"), []);
        if (phase === "connected-family-sync") {
          assert.equal(
            (
              await db.query(
                "SELECT s.id FROM sessions s JOIN profiles p ON s.profile=p.id WHERE p.name='TV guest'",
              )
            ).length,
            1,
          );
          continue;
        }
        if (phase.endsWith("-recording")) continue;
        if (phase.startsWith("local") || focusedAccount) {
          if (!focusedAccount)
            assert.equal(apiRequests, 0, "Standalone contacted the account server");
          if (phase === "connected-lifecycle") {
            assert.ok(
              before && progress && progress.seconds > 0 && progress.revision > before.revision,
            );
          } else assert.deepEqual(progress, before ?? { seconds: 0, revision: 0 });
          if (phase === "connected-devices") {
            assert.deepEqual(await db.query("SELECT issuer FROM pairing"), []);
            assert.deepEqual(
              await db.query(
                "SELECT id FROM sessions WHERE account IN (SELECT id FROM accounts WHERE NOT admin)",
              ),
              [],
            );
          }
          assert.deepEqual(
            await db.query("SELECT id FROM sessions WHERE device LIKE 'Nuvora Android%'"),
            [],
          );
          assert.equal((await db.query("SELECT id FROM media")).length, 2);
          continue;
        }
        assert.ok(progress && progress.seconds > 0, "No playback checkpoint");
        if (phase === "pair") {
          saved = progress;
          const expired = await db.query(
            "UPDATE sessions SET access_expires=now() WHERE device LIKE 'Nuvora Android%' RETURNING id",
          );
          assert.equal(expired.length, 1);
        } else if (mediaUnavailable) {
          assert.deepEqual(progress, saved, "A failed restart changed the checkpoint");
        } else {
          assert.ok(saved && progress.revision > saved.revision);
          assert.deepEqual(
            await db.query("SELECT id FROM sessions WHERE device LIKE 'Nuvora Android%'"),
            [],
          );
        }
      }
    } finally {
      assert.match(await adb("uninstall", pkg), /Success/);
    }
  } finally {
    await adb("reverse", "--remove", socket);
    if (forwarded) await adb("reverse", "--remove", `tcp:${samba}`);
  }
}

try {
  const { cert, key } = androidTLS(dir);
  if (upgrade) await build(cert, join(dir, "baseline"), baseline);
  await build(cert, dir);
  await mkdir(web, { recursive: true });
  execFileSync("ffmpeg", [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=640x360:rate=24:duration=" + (direct ? 75 : 45),
    "-c:v",
    "libx264",
    "-preset",
    "ultrafast",
    "-g",
    "48",
    "-movflags",
    "+faststart",
    join(web, "movie.mp4"),
  ]);
  execFileSync("ffmpeg", [
    "-loglevel",
    "error",
    "-i",
    join(web, "movie.mp4"),
    ...(phases.some(
      (phase) =>
        phase === "local" || phase.endsWith("-advanced") || phase.endsWith("-guide-refresh"),
    )
      ? [
          "-f",
          "lavfi",
          "-i",
          phases.some((p) => p.endsWith("-advanced"))
            ? "sine=frequency=440:sample_rate=48000,volume=0.1"
            : "anullsrc=r=48000:cl=stereo",
          "-shortest",
          "-c:v",
          "copy",
          "-c:a",
          "aac",
        ]
      : ["-c", "copy"]),
    "-f",
    "hls",
    "-hls_time",
    "2",
    "-hls_list_size",
    "0",
    join(web, "live.m3u8"),
  ]);
  if (
    phases.some(
      (phase) =>
        phase.endsWith("-unified") ||
        phase.endsWith("-tracks") ||
        phase.endsWith("-speed") ||
        phase.endsWith("-seek") ||
        phase.endsWith("-series") ||
        phase.includes("-controls"),
    )
  ) {
    const time = (second: number) => `00:00:${String(second).padStart(2, "0")},000`;
    const cues = Array.from(
      { length: 45 },
      (_, i) => `${i + 1}\n${time(i)} --> ${time(i + 1)}\nTest caption ${i + 1}\n`,
    );
    const subtitles = join(dir, "captions.srt");
    await writeFile(subtitles, cues.join("\n"));
    // Both language tracks are silent. Different channel layouts let the device
    // verify the decoder switch independently of the selected menu item.
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-i",
      join(web, "movie.mp4"),
      "-f",
      "lavfi",
      "-i",
      "anullsrc=r=48000:cl=mono",
      "-f",
      "lavfi",
      "-i",
      "anullsrc=r=48000:cl=stereo",
      "-i",
      subtitles,
      "-t",
      "45",
      "-map",
      "0:v",
      "-map",
      "1:a",
      "-map",
      "2:a",
      "-map",
      "3:s",
      "-c:v",
      "copy",
      "-c:a",
      "aac",
      "-c:s",
      "mov_text",
      "-metadata:s:a:0",
      "language=eng",
      "-metadata:s:a:1",
      "language=deu",
      "-metadata:s:s:0",
      "language=eng",
      "-disposition:s:0",
      "0",
      "-movflags",
      "+faststart",
      join(web, "tracks.mp4"),
    ]);
    async function chapterVideo(name: string, markers: [number, number, string][]) {
      const file = join(dir, `${name}.txt`);
      const metadata = markers.map(
        ([start, end, title]) =>
          `[CHAPTER]\nTIMEBASE=1/1000\nSTART=${start}\nEND=${end}\ntitle=${title}\n`,
      );
      await writeFile(file, `;FFMETADATA1\n${metadata.join("")}`);
      execFileSync("ffmpeg", [
        "-loglevel",
        "error",
        "-i",
        join(web, "tracks.mp4"),
        "-i",
        file,
        "-map",
        "0",
        "-map_chapters",
        "1",
        "-c",
        "copy",
        "-movflags",
        "+faststart",
        join(web, `${name}.mp4`),
      ]);
    }
    if (phases.some((phase) => phase.includes("-controls"))) {
      await chapterVideo("chapters", [
        [0, 18000, "Opening"],
        [18000, 45000, "Second act"],
      ]);
    }
    if (phases.some((phase) => phase.endsWith("-series"))) {
      await chapterVideo("episode", [
        [0, 10000, "Intro"],
        [10000, 38000, "Story"],
        [38000, 45000, "End credits"],
      ]);
    }
    // Matroska preserves both subtitle dispositions. The normal track is the
    // stream default, so a forced-only selection must actively exclude it.
    const forced = join(dir, "forced.srt");
    await writeFile(forced, cues.join("\n").replaceAll("Test caption", "Forced caption"));
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-i",
      join(web, "tracks.mp4"),
      "-i",
      subtitles,
      "-i",
      forced,
      "-map",
      "0:v",
      "-map",
      "0:a:0",
      "-map",
      "1:s",
      "-map",
      "2:s",
      "-c",
      "copy",
      "-metadata:s:s:0",
      "language=eng",
      "-metadata:s:s:1",
      "language=eng",
      "-disposition:s:0",
      "default",
      "-disposition:s:1",
      "forced",
      join(web, "forced.mkv"),
    ]);
  }
  let south = "";
  if (phases.some((p) => p.endsWith("-advanced"))) {
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-i",
      join(web, "movie.mp4"),
      "-f",
      "lavfi",
      "-i",
      "sine=frequency=880:sample_rate=48000,volume=0.1",
      "-shortest",
      "-c:v",
      "copy",
      "-c:a",
      "ac3",
      "-ac",
      "6",
      "-f",
      "hls",
      "-hls_time",
      "2",
      "-hls_list_size",
      "0",
      join(web, "south.m3u8"),
    ]);
    south = (await readFile(join(web, "south.m3u8"), "utf8")).replace(/^south\d+\.ts/gm, "/$&");
  }
  const archive = (await readFile(join(web, "live.m3u8"), "utf8")).replace(/^live\d+\.ts/gm, "/$&");
  const startup = phases.some((phase) => phase.endsWith("-output"))
    ? await readFile(join(web, "movie.mp4"))
    : null;
  if (startup) {
    // Synthetic ST 2094-40 Profile A (one window, nine percentiles, no curve)
    // before the first IDR. Exercise input detection even on HDR10-only output.
    const hevc = execFileSync(
      "ffmpeg",
      [
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        "testsrc2=size=640x360:rate=24:duration=12",
        "-vf",
        "lut=y=val*0.45",
        "-pix_fmt",
        "yuv420p10le",
        "-c:v",
        "libx265",
        "-preset",
        "ultrafast",
        "-x265-params",
        "pools=2:log-level=error:bframes=0:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc",
        "-f",
        "hevc",
        "-",
      ],
      { maxBuffer: 8 * 1024 * 1024 },
    );
    const idr =
      hevc.findIndex(
        (v, i) =>
          (v === 0x28 || v === 0x26) && hevc[i - 1] === 1 && hevc[i - 2] === 0 && hevc[i - 3] === 0,
      ) - 3;
    assert.ok(idr > 0);
    const sei = Buffer.from(
      "0000014e010431b5003c0001040140000003003d041ea00f4704e7640802002804b05007fcc8227590499a5854eed06d62f8762f1879e0000080",
      "hex",
    );
    execFileSync(
      "ffmpeg",
      [
        "-loglevel",
        "error",
        "-f",
        "hevc",
        "-r",
        "24",
        "-i",
        "-",
        "-f",
        "lavfi",
        "-i",
        "anullsrc=r=48000:cl=stereo",
        "-shortest",
        "-c:v",
        "copy",
        "-c:a",
        "aac",
        "-tag:v",
        "hvc1",
        join(web, "hdr-plus.mp4"),
      ],
      { input: Buffer.concat([hevc.subarray(0, idr), sei, hevc.subarray(idr)]) },
    );
    // All audio is synthetic silence. Use exact 24 fps and 25 fps to check
    // resolution matching and refresh-only fallback on a 59.94 Hz display.
    for (const [file, video, audio, size, rate] of [
      ["hevc.mp4", "libx265", "ac3", "1920x1080", "24"],
      ["vp9.mkv", "libvpx-vp9", "eac3", "640x360", "25"],
      ["av1.mp4", "libaom-av1", "aac", "320x180", "24"],
      ["ac3.mp4", "libx264", "ac3", "640x360", "24"],
      ["eac3.mp4", "libx264", "eac3", "640x360", "24"],
      ["route.mp4", "libx264", "ac3", "640x360", "24"],
      ["dts.mkv", "libx264", "dca", "640x360", "24"],
      ["truehd.mkv", "libx264", "truehd", "640x360", "24"],
      ["pcm.mp4", "libx264", "ac3", "640x360", "24"],
    ] as const) {
      const flags = {
        libx265: [
          "-preset",
          "ultrafast",
          "-x265-params",
          "pools=2:log-level=error",
          "-tag:v",
          "hvc1",
        ],
        "libvpx-vp9": ["-deadline", "realtime", "-cpu-used", "8"],
        "libaom-av1": ["-cpu-used", "8", "-crf", "40"],
        libx264: ["-preset", "ultrafast"],
      };
      execFileSync("ffmpeg", [
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        `testsrc=size=${size}:rate=${rate}`,
        "-f",
        "lavfi",
        "-i",
        "anullsrc=r=48000:cl=5.1",
        "-t",
        file === "route.mp4" ? "20" : "12",
        "-pix_fmt",
        "yuv420p",
        "-c:v",
        video,
        ...flags[video],
        "-c:a",
        audio,
        ...(["pcm.mp4", "hevc.mp4", "vp9.mkv"].includes(file)
          ? ["-map", "0:v", "-map", "1:a", "-map", "1:a", "-c:a:1", "aac"]
          : []),
        "-strict",
        "experimental",
        join(web, file),
      ]);
    }
  }
  const still = (color: string) =>
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-f",
      "lavfi",
      "-i",
      `color=${color}:size=640x360`,
      "-frames:v",
      "1",
      "-c:v",
      "png",
      "-f",
      "image2pipe",
      "pipe:1",
    ]);
  const episodeImages = new Map<string, Buffer>();
  if (phases.some((phase) => phase.endsWith("-channels") || phase.endsWith("-priority"))) {
    episodeImages.set("still-one", still("0x10D090"));
    episodeImages.set("still-two", still("0xEF6020"));
  }
  const logo = execFileSync("ffmpeg", [
    "-loglevel",
    "error",
    "-i",
    join(web, "movie.mp4"),
    "-frames:v",
    "1",
    "-c:v",
    "png",
    "-f",
    "image2pipe",
    "pipe:1",
  ]);
  // Give the HD suite four distinct rows for vertical navigation. Keep the
  // original 640×360 run and horizontal D-pad cadence unchanged.
  const hdArt = new Map<string, Buffer>();
  if (phases.includes("local-pages-hd")) {
    for (const [suffix, size] of Object.entries({ b: "1920x1080", p: "600x900", l: "1024x256" })) {
      const image = execFileSync("ffmpeg", [
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        `testsrc2=size=${size}:rate=1:duration=1`,
        "-vf",
        "eq=saturation=0.36:brightness=-0.16",
        "-frames:v",
        "1",
        "-c:v",
        "mjpeg",
        "-q:v",
        "2",
        "-f",
        "image2pipe",
        "pipe:1",
      ]);
      hdArt.set(suffix, image);
    }
  }
  const testXtream = phases.some((phase) => phase === "local" || phase.endsWith("-xtream"));
  if (testXtream) {
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-i",
      join(web, "movie.mp4"),
      "-c",
      "copy",
      "-seg_duration",
      "2",
      "-f",
      "dash",
      join(web, "channel.mpd"),
    ]);
  }
  if (phases.some((phase) => phase.endsWith("-recording"))) {
    const source = [
      "-loglevel",
      "error",
      "-i",
      join(web, "movie.mp4"),
      "-f",
      "lavfi",
      "-i",
      "sine=frequency=440:sample_rate=48000",
      "-t",
      "8",
      "-c:v",
      "copy",
      "-c:a",
      "aac",
    ];
    execFileSync("ffmpeg", [...source, "-f", "mpegts", join(web, "transport.ts")]);
    execFileSync("ffmpeg", [
      ...source,
      "-f",
      "hls",
      "-hls_time",
      "2",
      "-hls_segment_type",
      "fmp4",
      join(web, "fragmented.m3u8"),
    ]);
    execFileSync("ffmpeg", [...source, "-f", "dash", "-seg_duration", "2", join(web, "split.mpd")]);
  }
  // Keep the transfer open while statistics are sampled, as on a continuous TV feed.
  const continuous = testXtream
    ? Buffer.concat(
        await Promise.all(Array.from({ length: 10 }, (_, i) => readFile(join(web, `live${i}.ts`)))),
      )
    : null;
  let station = "";
  if (phases.some((phase) => phase.endsWith("-radio"))) {
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-f",
      "lavfi",
      "-i",
      "anullsrc=r=48000:cl=stereo",
      "-t",
      "45",
      "-c:a",
      "aac",
      "-f",
      "hls",
      "-hls_time",
      "2",
      "-hls_list_size",
      "0",
      join(web, "station.m3u8"),
    ]);
    station = (await readFile(join(web, "station.m3u8"), "utf8")).replace(
      /^station\d+\.ts/gm,
      "/$&",
    );
  }
  const app = await rustHTTP(db, { NUVORA_ORIGIN: "https://127.0.0.1" }, dir);
  const started = new Map<string, number>();
  const personal = mediaServerFixture();
  let otherDevice: () => Promise<void>;
  let removeGrant: (() => Promise<void>) | undefined;
  const server = createServer(
    { cert: await readFile(cert), key: await readFile(key) },
    (req, res) => {
      if (direct && req.url === "/fixture/direct.m3u") {
        assert.ok(!req.headers.cookie && !req.headers.authorization && !req.headers["x-nuvora"]);
        const base = "https://" + req.headers.host;
        res
          .writeHead(200)
          .end(
            `#EXTM3U\n#EXTINF:75,Direct movie\n${base}/movie.mp4\n#EXTINF:-1,Direct live\n${base}/live.m3u8`,
          );
        return;
      }
      if (
        direct &&
        req.method === "POST" &&
        (req.url === "/fixture/offline" || req.url === "/fixture/online")
      ) {
        offline = req.url === "/fixture/offline";
        res.writeHead(204).end();
        return;
      }
      if (offline && req.url?.startsWith("/api/")) {
        if (req.method === "PUT" && req.url.startsWith("/api/playback/")) deniedRenewals++;
        res.writeHead(503).end();
        return;
      }
      if (req.url === "/fixture/remove-grant" && removeGrant && req.method === "POST") {
        void removeGrant()
          .then(() => res.writeHead(204).end())
          .catch(() => res.writeHead(500).end());
        return;
      }
      if (req.url === "/fixture/synchronize") {
        void otherDevice()
          .then(() => res.writeHead(204).end())
          .catch(() => res.writeHead(500).end());
        return;
      }
      if (req.url === "/fixture/release-shelf") {
        const respond = releaseShelf;
        releaseShelf = undefined;
        respond?.();
        res.writeHead(respond ? 204 : 409).end();
        return;
      }
      if (req.url?.startsWith("/catalog/") || req.url?.startsWith("/meta/")) {
        assert.ok(!req.headers.cookie && !req.headers["x-nuvora"] && !req.headers.authorization);
        const image = `https://${req.headers.host}/logo.png`;
        if (
          req.url === "/catalog/movie/top/search=Harbour.json" ||
          req.url === "/catalog/movie/top/search=Lights.json"
        ) {
          const metas = [
            {
              id: "tt1000350",
              name: "Harbour lights",
              type: "movie",
              poster: image,
              background: image,
            },
          ];
          const send = () => {
            if (!res.destroyed)
              res
                .writeHead(200, { "content-type": "application/json" })
                .end(JSON.stringify({ metas }));
          };
          if (req.url.endsWith("Lights.json")) {
            // TvSmoke releases the response while the user is viewing details.
            releaseShelf = send;
            res.on("close", () => {
              if (releaseShelf === send) releaseShelf = undefined;
            });
          } else setTimeout(send, 2200);
          return;
        }
        if (
          pageRun &&
          (req.url.startsWith("/catalog/movie/top") ||
            (hdArt.size > 0 && req.url.startsWith("/catalog/")))
        ) {
          const seriesPage = req.url.startsWith("/catalog/series/");
          const row = (seriesPage ? 1 : 0) + (req.url.includes("/year/") ? 2 : 0);
          const offset = Number(/skip=(\d+)/.exec(req.url)?.[1] ?? 0);
          const metas = Array.from({ length: offset < 200 ? 50 : 0 }, (_, i) => {
            const id = "tt" + (1000000 + row * 1000 + offset + i);
            const art = `https://${req.headers.host}/art/${id}`;
            return {
              id,
              name: "Film " + id,
              type: seriesPage ? "series" : "movie",
              description: "A synthetic navigation fixture for " + id,
              poster: art + "p",
              background: art + "b",
              logo: art + "l",
            };
          });
          res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ metas }));
          return;
        }
        const series = {
          type: "series",
          name: "Westward",
          id: "tt1234567",
          releaseInfo: "2019",
          poster: image,
          background: image,
          videos: [
            {
              season: 2,
              episode: 1,
              title: "Home again",
              thumbnail: episodeImages.size
                ? `https://${req.headers.host}/art/still-one`
                : undefined,
            },
            ...(previewChannels
              ? [
                  {
                    season: 2,
                    episode: 2,
                    title: "Open water",
                    thumbnail: `https://${req.headers.host}/art/still-two`,
                  },
                ]
              : []),
          ],
        };
        const response = req.url.startsWith("/meta/")
          ? {
              meta:
                previewChannels && req.url.startsWith("/meta/series/tt1234568.")
                  ? { ...series, name: "Quayside", id: "tt1234568" }
                  : series,
            }
          : { metas: streamingHome && req.url.startsWith("/catalog/series/top") ? [series] : [] };
        res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(response));
        return;
      }
      if (req.url === "/fixture/dav-offline" || req.url === "/fixture/dav-online") {
        davOffline = req.url.endsWith("-offline");
        res.writeHead(204).end();
        return;
      }
      if (req.url?.startsWith("/dav/")) {
        assert.ok(!req.headers.cookie && !req.headers["x-nuvora"]);
        if (
          req.headers.authorization !== `Basic ${Buffer.from("viewer:fixture9").toString("base64")}`
        ) {
          res.writeHead(401).end();
          return;
        }
        if (req.method === "PROPFIND") {
          assert.equal(req.headers.depth, "1");
          if (davOffline && req.url === "/dav/Series/") {
            res.destroy();
            return;
          }
          const row = (link: string, dir: boolean) =>
            `<response><href>${link}</href><propstat><prop><resourcetype>${dir ? "<collection/>" : ""}</resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>`;
          const child =
            req.url === "/dav/" ? row("/dav/Series/", true) : row("/dav/Series/clip.mp4", false);
          res
            .writeHead(207, { "content-type": "application/xml" })
            .end(`<multistatus xmlns="DAV:">${row(req.url, true)}${child}</multistatus>`);
          return;
        }
        assert.equal(req.url, "/dav/Series/clip.mp4");
        delete req.headers.authorization;
        req.url = "/movie.mp4";
      }
      if (req.url?.startsWith("/priority/")) {
        assert.ok(!req.headers.cookie && !req.headers.authorization && !req.headers["x-nuvora"]);
        const preferred = req.url.startsWith("/priority/preferred/");
        const file = preferred ? "preferred.mp4" : "movie.mp4";
        assert.ok(decodeURIComponent(req.url).endsWith("/stream/series/tt1234567:2:1.json"));
        // First Play rewards waiting briefly. Resume and manual takeover
        // both have to work while the preferred source is still pending.
        const wait = preferred
          ? ++preferredRequests === 1
            ? 900
            : preferredRequests > 4
              ? 350
              : 6000
          : 0;
        setTimeout(() => {
          if (res.destroyed) return;
          const streams = [
            {
              name: file,
              title: preferred ? "720p H.264" : "1080p HEVC",
              url: `https://${req.headers.host}/${file}`,
            },
          ];
          res
            .writeHead(200, { "content-type": "application/json" })
            .end(JSON.stringify({ streams }));
        }, wait);
        return;
      }
      if (req.url === "/preferred.mp4") req.url = "/movie.mp4";
      if (addonFixture(req, res, true)) return;
      if (debridFixture(req, res)) return;
      if (personal(req, res)) return;
      // An error may have a chunked body that keeps the socket busy. A retry
      // can retrieve the segment immediately after the failed request.
      if (req.url === "/rolling/error12.ts") {
        if (!started.has(req.url)) {
          started.set(req.url, Date.now());
          res.writeHead(503, { "content-type": "text/plain" });
          res.write("busy");
          const timer = setInterval(() => res.write("."), 250);
          const stop = setTimeout(() => res.end(), 18000);
          res.on("close", () => {
            clearInterval(timer);
            clearTimeout(stop);
          });
          return;
        }
        req.url = "/live12.ts";
      }
      // Two late segments in a rolling live window. The connection stays open
      // and the remainder arrives quickly, so average throughput is sufficient.
      if (req.url && /^\/rolling\/late\d+\.ts$/.test(req.url)) {
        req.url = req.url.replace("/rolling/late", "/live");
        setTimeout(() => app.routing(req, res), 5700);
        return;
      }
      if (req.url?.startsWith("/rolling/")) {
        assert.ok(!req.headers.cookie && !req.headers.authorization && !req.headers["x-nuvora"]);
        if (!started.has(req.url)) started.set(req.url, Date.now());
        const jitter = req.url === "/rolling/jitter.m3u8" || req.url === "/rolling/recovery.m3u8";
        const failing = req.url === "/rolling/error.m3u8";
        const size = req.url === "/rolling/jitter.m3u8" || failing ? 12 : 5;
        const end = Math.min(
          22,
          size + Math.floor((Date.now() - (started.get(req.url) ?? 0)) / 2000),
        );
        const first = end - size;
        let body = `#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${first}\n`;
        for (let i = first; i < end; i++) {
          const prefix =
            failing && i === size
              ? "/rolling/error"
              : jitter && (i === size || i === size + 1)
                ? "/rolling/late"
                : "/live";
          body += `#EXTINF:2,\n${prefix}${i}.ts\n`;
        }
        res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(body);
        return;
      }
      if (req.url === "/recover") {
        recovering = true;
        res.writeHead(200).end();
        return;
      }
      if (startup && req.url?.startsWith("/startup/")) {
        assert.ok(!req.headers.cookie && !req.headers.authorization && !req.headers["x-nuvora"]);
        // Deliver identical fast-start files at twice their average media rate.
        res.writeHead(200, { "content-type": "video/mp4", "content-length": startup.length });
        const chunk = Math.ceil(startup.length / (45 * 20));
        let offset = 0;
        const timer = setInterval(() => {
          res.write(startup.subarray(offset, offset + chunk));
          offset += chunk;
          if (offset >= startup.length) {
            clearInterval(timer);
            res.end();
          }
        }, 25);
        res.on("close", () => clearInterval(timer));
        return;
      }
      if (req.url === "/multi/stalled.ts") {
        // Leave the socket open while delivering too little data to finish a single packet.
        res.writeHead(200, { "content-type": "video/mp2t" });
        const timer = setInterval(() => res.write("x"), 500);
        res.on("close", () => clearInterval(timer));
        return;
      }
      if (req.url?.startsWith("/multi/")) {
        if (req.headers.cookie || req.headers.authorization) return res.writeHead(403).end();
        if (req.url === "/multi/South.m3u8" && south)
          return res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(south);
        if (req.url === "/multi/Offline.m3u8") return res.writeHead(404).end();
        if (req.url === "/multi/North.m3u8" && !recovering) return res.destroy();
        if (req.url === "/multi/North.m3u8" && stallSegment) {
          stallSegment = false;
          res
            .writeHead(200, { "content-type": "application/vnd.apple.mpegurl" })
            .end(archive.replace("/live3.ts", "/multi/stalled.ts"));
          return;
        }
        res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(archive);
        return;
      }
      if (testingCatalog && catalogFixture(req, res, 10000)) return;
      if (testingCatalog && req.url === "/live/test%20user/sample%2Bpass%26key/1.m3u8") {
        if (req.headers.cookie || req.headers.authorization || req.headers["x-nuvora"])
          res.writeHead(403).end();
        else res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(archive);
        return;
      }
      if (req.url === "/live/test%20user/sample%2Bpass%26key/20.mpd") req.url = "/channel.mpd";
      if (
        req.url?.startsWith("/live/test%20user/sample%2Bpass%26key/") &&
        /^((init|chunk)-stream0[-0-9]*\.m4s)$/.test(req.url.split("/").at(-1) ?? "")
      ) {
        req.url = "/" + req.url.split("/").at(-1);
      }
      if (continuous && req.url === "/live/test%20user/sample%2Bpass%26key/20.ts") {
        res.writeHead(200, { "content-type": "video/mp2t" });
        res.write(continuous);
        return;
      }
      if (req.url === "/live/test%20user/sample%2Bpass%26key/21.ts") {
        res.writeHead(503).end();
        return;
      }
      if (
        req.url === "/live/test%20user/sample%2Bpass%26key/20.m3u8" ||
        req.url === "/live/test%20user/sample%2Bpass%26key/21.m3u8"
      ) {
        res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(archive);
        return;
      }
      if (portalFixture(req, res) || xtreamFixture(req, res)) return;
      if (req.url === "/radio-ready" && station) {
        radioReady = true;
        res.writeHead(200).end();
        return;
      }
      if (req.url === "/live/test%20user/sample%2Bpass%26key/81.m3u8" && station) {
        if (req.headers.cookie || req.headers.authorization || req.headers["x-nuvora"])
          res.writeHead(403).end();
        else if (!radioReady) {
          denied++;
          res.writeHead(404).end();
        } else {
          radioRequests++;
          res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(station);
        }
        return;
      }
      if (req.url?.startsWith("/timeshift/")) {
        const match =
          /^\/timeshift\/test%20user\/sample%2Bpass%26key\/30\/(\d{4}-\d\d-\d\d):(\d\d)-(\d\d)\/20\.m3u8$/.exec(
            req.url,
          );
        const start = match ? Date.parse(`${match[1]}T${match[2]}:${match[3]}:00Z`) : NaN;
        if (
          !(Math.abs(Date.now() - start - 40 * 60000) < 180000) ||
          req.headers.cookie ||
          req.headers.authorization ||
          req.headers["x-nuvora"]
        )
          res.writeHead(403).end();
        else {
          replays++;
          res.writeHead(200, { "content-type": "application/vnd.apple.mpegurl" }).end(archive);
        }
        return;
      }
      if (req.url === "/archive.mp4") req.url = "/tracks.mp4";
      if (req.url === "/series/first.mp4") req.url = "/episode.mp4";
      if (req.url === "/series/episode.mp4") req.url = "/tracks.mp4";
      if (req.url === "/movie/test%20user/sample%2Bpass%26key/42.mp4") req.url = "/movie.mp4";
      if (req.url?.startsWith("/api/")) apiRequests++;
      if (measureRestore && req.url === "/api/me")
        res.once("finish", () => restoreStatuses.push(res.statusCode));
      if (req.url === "/api/home") measureRestore = false;
      if (
        req.url?.startsWith("/live.m3u8?lease=") &&
        (req.headers.cookie || req.headers.authorization)
      ) {
        res.writeHead(403).end();
        return;
      }
      if (req.url?.startsWith("/art/")) {
        const path = req.url.slice(5);
        const leaked = req.headers.cookie || req.headers["x-nuvora"] || req.headers.authorization;
        artworkRequests.push(leaked ? "unexpected credentials" : path);
        if (leaked) res.writeHead(403).end();
        else if (pageRun && path.startsWith("tt")) {
          const hd = hdArt.get(path.slice(-1));
          const timer = setTimeout(
            () =>
              res
                .writeHead(200, { "content-type": hd ? "image/jpeg" : "image/png" })
                .end(hd ?? logo),
            120,
          );
          res.once("close", () => {
            clearTimeout(timer);
            if (!res.writableEnded) cancelledArt++;
          });
        } else if (path === "redirect") res.writeHead(302, { location: "/art/unexpected" }).end();
        else
          res.writeHead(200, { "content-type": "image/png" }).end(episodeImages.get(path) ?? logo);
        return;
      }
      if (req.url === "/logo.png") {
        if (req.headers.cookie || req.headers["x-nuvora"] || req.headers.authorization)
          res.writeHead(403).end();
        else res.writeHead(200, { "Content-Type": "image/png" }).end(logo);
        return;
      }
      if (req.url === "/guide.xml.gz") {
        if (req.headers.cookie || req.headers["x-nuvora"]) res.writeHead(403).end();
        else {
          const now = Date.now();
          const time = (minutes: number) =>
            new Date(now + minutes * 60000).toISOString().slice(0, 19).replace(/[-T:]/g, "");
          res.writeHead(200).end(
            gzipSync(`<tv>
          <programme channel="demo" start="${time(-30)} +0000" stop="${time(30)} +0000"><title>Evening news</title></programme>
          <programme channel="demo" start="${time(30)} +0000" stop="${time(60)} +0000"><title>Weather</title></programme>
          <programme channel="regional" start="${time(30)} +0000" stop="${time(90)} +0000"><title>Regional news</title></programme>
          <programme channel="regional" start="${time(90)} +0000" stop="${time(120)} +0000"><title>Weather</title></programme></tv>`),
          );
        }
        return;
      }
      if (req.url === "/source.m3u?token=fixture") {
        if (req.headers.cookie || req.headers["x-nuvora"]) res.writeHead(403).end();
        else
          res
            .writeHead(200)
            .end(`#EXTM3U\n#EXTINF:45,Shared film\nhttps://${req.headers.host}/movie.mp4`);
        return;
      }
      if (mediaUnavailable && req.url === "/movie.mp4") res.writeHead(404).end();
      else app.routing(req, res);
    },
  );
  server.on("upgrade", app.upgrade);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  try {
    const address = server.address();
    assert.ok(address && typeof address !== "string");
    const origin = `https://127.0.0.1:${address.port}`;
    const owner = { username: "owner", password: token() };
    const member = { username: "viewer", password: token() };
    async function post(path: string, payload?: object | string, cookie = "") {
      const result = await app.inject({
        url: `/api/${path}`,
        method: "POST",
        headers: {
          cookie,
          "x-nuvora": "1",
          ...(typeof payload === "string" ? { "content-type": "text/plain" } : {}),
        },
        payload,
      });
      assert.ok(result.statusCode < 300, path);
      return result;
    }
    await post("setup", owner);
    const admin = `nuvora=${(await post("login", owner)).cookies[0]?.value}`;
    const user = (await post("users", { ...member, newProfile: {} }, admin)).json();
    const limit = await app.inject({
      method: "PUT",
      url: `/api/users/${user.id}/playback-limit`,
      headers: { cookie: admin, "x-nuvora": "1" },
      payload: { playbackLimit: 1 },
    });
    assert.equal(limit.statusCode, 200);
    const viewer = `nuvora=${(await post("login", member)).cookies[0]?.value}`;
    if (direct)
      await post(
        "admin/connections",
        {
          label: "Direct fixture",
          kind: "m3u",
          mode: "direct",
          expose: true,
          parts: 3,
          hours: 0,
          endpoint: { url: origin + "/fixture/direct.m3u" },
          profiles: [user.id],
        },
        admin,
      );
    otherDevice = async () => {
      const snapshot = (
        await app.inject({ url: "/api/sync/snapshot", headers: { cookie: viewer } })
      ).json();
      assert.equal(
        snapshot.records.find((row: { name: string }) => row.name === "forward")?.value,
        30,
      );
      assert.equal(
        snapshot.records.find((row: { name: string }) => row.name === "hero")?.value,
        false,
      );
      const profile = (
        await post("admin/profiles", { name: "TV guest", pin: "1492" }, admin)
      ).json();
      const access = await app.inject({
        method: "PUT",
        url: "/api/admin/profiles/" + profile.id + "/access",
        headers: { cookie: admin, "x-nuvora": "1" },
        payload: { account: user.id, revision: 1, watch: true, settings: false, sources: false },
      });
      assert.equal(access.statusCode, 200);
      removeGrant = async () => {
        const revoked = await app.inject({
          method: "PUT",
          url: "/api/admin/profiles/" + profile.id + "/access",
          headers: { cookie: admin, "x-nuvora": "1" },
          payload: { account: user.id, revision: 2, watch: false, settings: false, sources: false },
        });
        assert.equal(revoked.statusCode, 200);
      };
      await post(
        "sync/push",
        {
          epoch: snapshot.epoch,
          edits: [
            { name: "rewind", id: crypto.randomUUID(), base: 0, value: 60 },
            { name: "side", id: crypto.randomUUID(), base: 0, value: "Right" },
          ],
        },
        viewer,
      );
    };
    await post(
      "playlist",
      `#EXTM3U\n#EXTINF:-1 tvg-id="demo",Station\n${origin}/live.m3u8\n#EXTINF:45,Movie\n${origin}/movie.mp4`,
      viewer,
    );
    const start = Math.floor(Date.now() / 1000) + 1800;
    await db.query(
      `INSERT INTO programmes(playlist,channel,starts,ends,title,description)
       SELECT playlist,provider,$1,$2,'Bulletin','' FROM playlist_items WHERE provider='demo'`,
      [start, start + 1800],
    );
    // The standalone checks can outlast the two-minute pairing window.
    await test(address.port, async () => {
      const { code } = (await post("pairing", undefined, viewer)).json();
      assert.match(code, /^[A-F0-9]{12}$/);
      return code;
    });
    console.log(`TV checks passed (${phases.join(", ")}).`);
  } finally {
    server.close();
    await app.close();
  }
} finally {
  await rm(dir, { recursive: true, force: true });
}
