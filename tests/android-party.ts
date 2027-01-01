// Two Android Studio emulators use their built-in host alias. Keep this
// isolated from installed applications, the library service and its database.
import assert from "node:assert/strict";
import { execFile, execFileSync } from "node:child_process";
import { once } from "node:events";
import { cp, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { promisify } from "node:util";
import { token } from "./fixture-crypto.ts";
import { disposable, rustProcess } from "./rust-process.ts";

disposable();
const run = promisify(execFile);
const pkg = `dev.nuvora.partytest.t${token().slice(0, 12)}`;
async function adb(device: string, ...args: string[]) {
  try {
    return (await run("adb", ["-s", device, ...args], { timeout: 165000 })).stdout.trim();
  } catch {
    throw Error("Emulator command failed or timed out");
  }
}
const phone = process.env.NUVORA_PHONE_AVD;
const tv = process.env.NUVORA_TV_AVD;
const devices =
  phone || tv
    ? [phone ?? "", tv ?? ""]
    : (await run("adb", ["devices"])).stdout
        .split("\n")
        .filter((line) => /^emulator-\d+\s+device\s*$/.test(line))
        .map((line) => line.split(/\s/)[0] ?? "");
assert.ok(
  devices.length === 2 && new Set(devices).size === 2,
  "Start one Android Studio phone and one TV or set NUVORA_PHONE_AVD and NUVORA_TV_AVD",
);
const televisions = new Set<string>();
for (const device of devices) {
  assert.ok(/^emulator-\d+$/.test(device), "Use Android Studio emulator serials only");
  assert.equal(await adb(device, "shell", "getprop", "ro.kernel.qemu"), "1");
  assert.equal(await adb(device, "shell", "getprop", "sys.boot_completed"), "1");
  const features = await adb(device, "shell", "pm", "list", "features");
  if (features.includes("feature:android.software.leanback")) televisions.add(device);
  else
    assert.ok(features.includes("feature:android.hardware.touchscreen"), "Expected a touch device");
}
assert.ok(
  televisions.size === 1 && (!tv || televisions.has(tv)),
  "Expected one Android TV emulator",
);
const dir = await mkdtemp(join(tmpdir(), "nuvora-party-test-"));
async function build() {
  for (const file of [
    "gradlew",
    "gradle",
    "settings.gradle.kts",
    "gradle.properties",
    "app/build.gradle.kts",
    "app/src/main",
  ]) {
    await cp(join("apps/android", file), join(dir, file), { recursive: true });
  }
  const main = join(dir, "app/src/main");
  const java = join(main, "java/dev/nuvora/player");
  for (const source of ["core/kotlin", "packages/metadata/kotlin"]) {
    await cp(source, java, { recursive: true });
  }
  await cp("tests/PartySmoke.kt", join(java, "PartySmoke.kt"));
  const manifest = join(main, "AndroidManifest.xml");
  await writeFile(
    manifest,
    (await readFile(manifest, "utf8"))
      .replace("<application ", '<application android:testOnly="true" ')
      .replace('android:exported="true"', 'android:exported="false"')
      .replace(
        "</manifest>",
        `<instrumentation android:name="dev.nuvora.player.PartySmoke" android:targetPackage="${pkg}"/></manifest>`,
      ),
  );
  const catalog = join(java, "Cinemeta.kt");
  const contents = (await readFile(catalog, "utf8")).replace(
    'const val origin="https://v3-cinemeta.strem.io"',
    "val origin get()=PartySmoke.fixture",
  );
  assert.ok(!contents.includes("v3-cinemeta.strem.io"));
  await writeFile(catalog, contents);
  execFileSync(
    "./gradlew",
    [
      "--no-daemon",
      "--max-workers=4",
      ...(process.env.NUVORA_GRADLE_OFFLINE ? ["--offline"] : []),
      `-PnuvoraId=${pkg}`,
      ":app:assembleDebug",
    ],
    { cwd: dir, stdio: "inherit" },
  );
}

async function clip(name: string, seconds: number, width: number) {
  const path = join(dir, `${name}.mp4`);
  await run("ffmpeg", [
    "-v",
    "error",
    "-f",
    "lavfi",
    "-i",
    `testsrc2=size=${width}x${(width * 9) / 16}:rate=24`,
    "-f",
    "lavfi",
    "-i",
    "anullsrc=r=48000:cl=stereo",
    "-t",
    String(seconds),
    "-c:v",
    "libx264",
    "-threads",
    "2",
    "-preset",
    "ultrafast",
    "-crf",
    "30",
    "-g",
    "24",
    "-c:a",
    "aac",
    "-movflags",
    "+faststart",
    path,
  ]);
  return readFile(path);
}

async function listen(server: ReturnType<typeof createServer>) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const addr = server.address();
  assert.ok(addr && typeof addr !== "string");
  return addr.port;
}

async function exercise() {
  const [standard, alternate, long] = await Promise.all([
    clip("standard", 40, 480),
    clip("alternate", 40, 320),
    clip("long", 48, 320),
  ]);
  const shared = new Map<string, string>();
  let releasedAt = 0;
  let catchUpMs = 0;
  const fixture = createServer(async (req, res) => {
    const path = decodeURIComponent(req.url || "/");
    const series = path.includes("/series/");
    const work = {
      type: series ? "series" : "movie",
      id: series ? "tt1234567" : "tt7654321",
      name: series ? "Test series" : "Test movie",
      videos: series
        ? [1, 2].map((episode) => ({ season: 1, episode, title: `Part ${episode}` }))
        : [],
    };
    if (path.startsWith("/sync/")) {
      if (req.method === "POST") {
        let value = "";
        for await (const chunk of req) value += chunk;
        shared.set(path, value);
        if (path === "/sync/movie/release") releasedAt = performance.now();
        if (path === "/sync/movie/caught-up")
          catchUpMs = Math.round(performance.now() - releasedAt);
      }
      res.end(
        path.endsWith("/time")
          ? Math.round(performance.now()).toString()
          : path.endsWith("/work")
            ? JSON.stringify(work)
            : (shared.get(path) ?? ""),
      );
      return;
    }
    if (path.endsWith(".mp4")) {
      const bytes =
        path === "/long.mp4" ? long : path.endsWith("/guest.mp4") ? alternate : standard;
      const range = req.headers.range?.match(/^bytes=(\d+)-(\d*)$/);
      const start = Number(range?.[1] ?? 0),
        end = Math.min(Number(range?.[2] || bytes.length - 1), bytes.length - 1);
      if (start > end) {
        res.writeHead(416).end();
        return;
      }
      res.writeHead(range ? 206 : 200, {
        "Content-Type": "video/mp4",
        "Accept-Ranges": "bytes",
        "Content-Length": end - start + 1,
        ...(range ? { "Content-Range": `bytes ${start}-${end}/${bytes.length}` } : {}),
      });
      // Feed enough for the first measurement. Then trickle bytes to keep
      // HTTP alive while Media3 exhausts the guest's buffer.
      let sent = start;
      if (path === "/movie/guest.mp4" && !releasedAt) {
        sent = Math.max(start, Math.min(end + 1, Math.floor(bytes.length * 0.28)));
        res.write(bytes.subarray(start, sent));
        while (!releasedAt && sent <= end && !res.destroyed) {
          const next = Math.min(sent + 64, end + 1);
          res.write(bytes.subarray(sent, next));
          sent = next;
          await delay(100);
        }
      }
      res.end(bytes.subarray(sent, end + 1));
      return;
    }
    res.setHeader("Content-Type", "application/json");
    if (path.includes("/stream/")) {
      const guest = path.startsWith("/guest/");
      const origin = `http://10.0.2.2:${port}`;
      const streams = [
        {
          name: "Standard",
          url: origin + (series ? "/series" : "/movie") + (guest ? "/guest.mp4" : "/host.mp4"),
          ...(series && !guest ? { behaviorHints: { bingeGroup: "test-edition" } } : {}),
        },
      ];
      if (guest && !series) streams.push({ name: "Long cut", url: `${origin}/long.mp4` });
      res.end(JSON.stringify({ streams }));
    } else if (path.startsWith("/meta/")) res.end(JSON.stringify({ meta: work }));
    else res.end(JSON.stringify({ metas: [work] }));
  });
  const port = await listen(fixture);
  // A failed server startup must not leave the fixture keeping Node alive.
  fixture.unref();
  // Advertise the emulator's host alias for WebSocket origin checks. Keep the
  // actual listeners on loopback so no LAN or ADB forwarding is needed.
  const placeholder = createServer();
  const apiPort = await listen(placeholder);
  await new Promise<void>((resolve) => placeholder.close(() => resolve()));
  const server = await rustProcess(
    process.cwd(),
    { NUVORA_PORT: String(apiPort), NUVORA_ORIGIN: `http://10.0.2.2:${apiPort}` },
    false,
    () => {},
  );
  try {
    async function post(path: string, data: object, cookie = "") {
      const res = await fetch(`${server.base}/api/${path}`, {
        method: "POST",
        headers: { cookie, "X-Nuvora": "1", "Content-Type": "application/json" },
        body: JSON.stringify(data),
      });
      assert.ok(res.ok, `${path} returned ${res.status}`);
      return res;
    }
    const owner = { username: "Owner", password: token() };
    await post("setup", owner);
    async function login(user: typeof owner) {
      const cookie = (await post("login", user)).headers.getSetCookie()[0]?.split(";")[0];
      assert.ok(cookie);
      return cookie;
    }
    const admin = await login(owner);
    for (const work of ["movie", "series"]) {
      const results = await Promise.all(
        devices.map(async (device, i) => {
          const isTV = televisions.has(device);
          const role = isTV === (work === "series") ? "host" : "guest";
          const user = { username: `viewer${work}${i}`, password: token() };
          await post("users", { ...user, newProfile: {} }, admin);
          const { code } = (await (await post("pairing", {}, await login(user))).json()) as {
            code: string;
          };
          assert.match(code, /^[A-F0-9]{12}$/);
          const out = await adb(
            device,
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "role",
            role,
            "-e",
            "work",
            work,
            "-e",
            "pair",
            code,
            "-e",
            "server",
            String(apiPort),
            "-e",
            "port",
            String(port),
            `${pkg}/dev.nuvora.player.PartySmoke`,
          );
          const passed = out.includes("INSTRUMENTATION_CODE: -1");
          console.log(
            isTV ? "TV" : "Phone",
            work,
            role,
            passed
              ? "passed"
              : (out.match(/Party test failed at [^\n]*/)?.[0] ?? "instrumentation failed"),
          );
          return passed;
        }),
      );
      assert.ok(results.every(Boolean), "Watch party test failed");
      function read(name: string) {
        const value = shared.get(`/sync/${work}/${name}`);
        assert.ok(value);
        return value.split(",").map(Number);
      }
      const host = read("host"),
        guest = read("guest");
      assert.equal(host.length, 40);
      assert.equal(guest.length, 40);
      const drift = host.map((pos, i) => Math.abs(pos - Number(guest[i]))).sort((a, b) => a - b);
      const p95 = Number(drift[37]);
      const stopped = Math.abs(Number(read("paused-host")[0]) - Number(read("paused-guest")[0]));
      console.log(work, {
        samples: drift.length,
        p95Ms: p95,
        maxMs: drift.at(-1),
        pauseDifferenceMs: stopped,
        ...(work === "movie" ? { catchUpMs } : {}),
      });
      assert.ok(p95 <= 500 && stopped <= 500);
      if (work === "movie") assert.ok(releasedAt > 0 && catchUpMs > 0 && catchUpMs <= 3000);
      // Fresh test package data only. Each run has a random, isolated application ID.
      if (work === "movie")
        for (const device of devices)
          assert.equal(await adb(device, "shell", "pm", "clear", pkg), "Success");
    }
  } finally {
    fixture.close();
    await server.close();
  }
}
try {
  await build();
  for (const device of devices) {
    await adb(device, "shell", "input", "keyevent", "KEYCODE_WAKEUP");
    assert.match(
      await adb(device, "install", "-t", join(dir, "app/build/outputs/apk/debug/app-debug.apk")),
      /Success/,
    );
  }
  await exercise();
} finally {
  for (const device of devices) await adb(device, "uninstall", pkg).catch(() => {});
  await rm(dir, { force: true, recursive: true });
}
