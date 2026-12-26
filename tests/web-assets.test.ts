import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { brotliCompressSync, gzipSync } from "node:zlib";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { token } from "../server/security.ts";

test("static content negotiates encodings and caches only hashed assets", async (t) => {
  const web = await mkdtemp(join(tmpdir(), "nuvora-assets-"));
  t.after(() => rm(web, { recursive: true, force: true }));
  await mkdir(join(web, "assets"));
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
  const app = await createApp(await connect(), { key: token(), web });
  t.after(() => app.close());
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
