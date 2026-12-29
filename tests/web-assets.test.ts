import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { brotliCompressSync, gzipSync } from "node:zlib";
import { testApp } from "./rust-installation.ts";

test("static content negotiates encodings and caches only hashed assets", async (t) => {
  const cwd = await mkdtemp(join(tmpdir(), "nuvora-assets-"));
  const web = join(cwd, "dist/web");
  t.after(() => rm(cwd, { recursive: true, force: true }));
  await mkdir(join(web, "assets"), { recursive: true });
  const file = "assets/index-xyz_12-A.js";
  const data = Buffer.from("let fixture = 1;");
  const br = brotliCompressSync(data);
  const gz = gzipSync(data);
  for (const [name, bytes] of [
    [file, data],
    [file + ".br", br],
    [file + ".gz", gz],
    ["index.html", data],
    ["assets/app.js", data],
  ] as const) {
    await writeFile(join(web, name), bytes);
  }
  const { app } = await testApp(t, { cwd });
  for (const [accept, encoding, bytes] of [
    ["br, gzip", "br", br],
    ["br;q=0, gzip", "gzip", gz],
    ["identity", undefined, data],
  ] as const) {
    const response = await app.inject({ url: "/" + file, headers: { "accept-encoding": accept } });
    assert.equal(response.statusCode, 200);
    assert.deepEqual(response.rawPayload, bytes);
    assert.equal(response.headers["content-encoding"], encoding);
    assert.match(String(response.headers.vary), /accept-encoding/i);
    assert.match(String(response.headers["content-type"]), /javascript/);
    assert.match(String(response.headers["cache-control"]), /immutable/);
  }
  for (const url of ["/", "/assets/app.js", "/api/status"]) {
    const response = await app.inject({ url, headers: { "accept-encoding": "br,gzip" } });
    assert.equal(response.statusCode, 200);
    assert.doesNotMatch(String(response.headers["cache-control"]), /immutable/);
    if (url.startsWith("/api/")) assert.equal(response.headers["cache-control"], "no-store");
  }
});
