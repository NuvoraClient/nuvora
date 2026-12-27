import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import { readFileSync } from "node:fs";
import test from "node:test";
import {
  readCatalog,
  sealCatalog,
  updateCatalog,
  validateCandidate,
} from "../infrastructure/update-catalog.ts";

test("catalog promotion verifies a separate publisher key and rejects damaged data and incompatible builds", () => {
  const keys = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const secret = keys.privateKey.export({ format: "der", type: "pkcs8" }).toString("base64");
  const key = keys.publicKey.export({ format: "der", type: "spki" }).toString("base64");
  const catalog = { schema: 1 as const, revision: 1, releases: [] };
  const signed = JSON.parse(sealCatalog(catalog, secret, key));
  assert.deepEqual(readCatalog(signed, key), catalog);
  assert.throws(() => readCatalog({ ...signed, payload: "e30=" }, key), /signature/);
  validateCandidate(catalog, "0.2.0-beta.4", 5, 4);
  assert.throws(() => validateCandidate(catalog, "0.2.0-beta.4", 4, 4));
  assert.throws(() => validateCandidate(catalog, "0.2.0-beta.4", 5, 5));
});

test("publication signs the downloaded APK metadata and protects concurrent catalog updates", async () => {
  const keys = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const secret = keys.privateKey.export({ format: "der", type: "pkcs8" }).toString("base64");
  const key = keys.publicKey.export({ format: "der", type: "spki" }).toString("base64");
  const gradle = readFileSync("apps/android/app/build.gradle.kts", "utf8");
  const version = /versionName = "([^"]+)"/.exec(gradle)?.[1];
  assert.ok(version);
  const env = {
    NUVORA_CATALOG_PUBLIC_KEY: key,
    CATALOG_PRIVATE_KEY: secret,
    GH_TOKEN: "fixture",
    VERSION: version,
  };
  const empty = sealCatalog({ schema: 1, revision: 1, releases: [] }, secret, key);
  let submitted = "";
  let conflict = false;
  const request: typeof fetch = async (url, options) => {
    assert.equal(options?.redirect, "error");
    const path = "https://api.github.com/repos/NuvoraClient/nuvora/contents/android.json";
    if (options?.method !== "PUT") {
      assert.equal(url, path + "?ref=updates");
      return Response.json({ sha: "expected", content: Buffer.from(empty).toString("base64") });
    }
    assert.equal(url, path);
    const body = JSON.parse(String(options.body));
    assert.equal(body.sha, "expected");
    assert.equal(body.branch, "updates");
    submitted = Buffer.from(body.content, "base64").toString();
    return new Response(null, { status: conflict ? 409 : 200 });
  };
  const run = (mode: string) =>
    updateCatalog(mode, env, request, (path) => {
      assert.equal(path, `downloads-android/Nuvora-${version}.apk`);
      return Buffer.from("abc");
    });
  await run("check");
  assert.equal(submitted, "");
  await run("publish");
  const result = readCatalog(JSON.parse(submitted), key);
  assert.equal(result.revision, 2);
  const release = result.releases[0]!;
  assert.equal(release.version, version);
  assert.equal(release.size, 3);
  assert.equal(release.sha256, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  assert.equal(
    release.url,
    `https://github.com/NuvoraClient/nuvora/releases/download/android-v${version}/Nuvora-${version}.apk`,
  );
  assert.throws(() =>
    validateCandidate(result, version, release.build + 1, release.requiredProtocol),
  );
  assert.throws(() => validateCandidate(result, "9.0.0", release.build, release.requiredProtocol));
  conflict = true;
  await assert.rejects(run("publish"), /promotion failed/);
});
