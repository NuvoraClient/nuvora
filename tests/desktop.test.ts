import { strict as assert } from "node:assert";
import { execFileSync, spawnSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";

const installed = ["mpv", "ffmpeg"].every(
  (name) => spawnSync(name, [name === "mpv" ? "--version" : "-version"]).status === 0,
);
test("standalone playback decodes a generated clip and persists recent files", {
  skip: !installed,
}, () => {
  const dir = mkdtempSync(join(tmpdir(), "nuvora-"));
  try {
    const clip = join(dir, "test.webm");
    execFileSync("ffmpeg", [
      "-loglevel",
      "error",
      "-f",
      "lavfi",
      "-i",
      "testsrc2=size=160x90:duration=0.5",
      "-c:v",
      "libvpx",
      clip,
    ]);
    execFileSync(process.execPath, ["apps/desktop/main.ts", clip], {
      env: { ...process.env, NUVORA_HOME: dir, NUVORA_HEADLESS: "1" },
      timeout: 15000,
    });
    const db = new DatabaseSync(join(dir, "standalone.sqlite"));
    assert.equal(db.prepare("SELECT path FROM recent").get()?.path, clip);
    db.close();
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
