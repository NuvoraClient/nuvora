import assert from "node:assert/strict";
import { Readable } from "node:stream";
import test from "node:test";
import { inspectCatalog, manifest, supports } from "../packages/addons/manifest.ts";
import { parsePlaylist } from "../packages/iptv/m3u.ts";
import { classify, identity } from "../packages/metadata/classify.ts";

const addon = manifest.parse({
  id: "test.nuvora",
  version: "1.2.3",
  name: "Test",
  types: ["movie", "series"],
  resources: ["catalog", "meta", { name: "stream", types: ["movie"], idPrefixes: ["tt"] }],
  catalogs: [{ type: "movie", id: "featured" }],
});
test("manifest resources respect type and identifier restrictions", () => {
  assert.ok(supports(addon, "stream", "movie", "tt1234567"));
  assert.ok(!supports(addon, "stream", "series", "tt1234567"));
  assert.ok(!supports(addon, "stream", "movie", "local"));
  assert.ok(supports(addon, "catalog", "movie", "featured"));
  assert.ok(!supports(addon, "catalog", "movie", "other"));
  assert.ok(!manifest.safeParse({ ...addon, id: "invalid", resources: [{}] }).success);
});
test("malformed metadata is isolated and provider IDs remain scoped", () => {
  const title = { type: "movie", id: "tt1234567", name: "Demo" };
  const local = { ...title, id: "local" };
  assert.equal(identity("one", title), identity("two", title));
  assert.notEqual(identity("one", local), identity("two", local));
  assert.deepEqual(
    inspectCatalog(addon, { metas: [title, title, local, null, { ...title, type: "unknown" }] }),
    { accepted: 2, duplicates: 1, rejected: 2 },
  );
});
test("provider credentials cannot override the media route", () => {
  assert.equal(classify("/movie/live/series/42.mp4"), "vod");
  assert.equal(classify("/live/series/movie/20.ts"), "live");
  assert.equal(classify("/series/movie/live/71.mp4"), "episode");
});
test("invalid metadata cannot poison valid neighbors in an import batch", async () => {
  const data = Buffer.from(
    '#EXTINF:-1,invalid\0field\nhttps://media.test/1\n#EXTINF:-1 radio="true",Station\nhttps://media.test/2\nhttps://media.test/live/3.mp4\nhttps://media.test/series/4',
  );
  const items = await Array.fromAsync(parsePlaylist(Readable.from([data])));
  assert.deepEqual(
    items.map((i) => i.kind),
    ["radio", "live", "episode"],
  );
});

test("long resource declarations have independent prefixes and SDK catalogs can be implicit", () => {
  const mixed = manifest.parse({
    ...addon,
    idPrefixes: ["tt"],
    resources: ["stream", { name: "meta", types: ["movie"] }],
  });
  assert.equal(supports(mixed, "meta", "movie", "custom:1"), true);
  assert.equal(supports(mixed, "stream", "movie", "custom:1"), false);
  assert.equal(supports(mixed, "catalog", "movie", "featured"), true);
  assert.equal(manifest.safeParse({ ...addon, resources: [], catalogs: [] }).success, false);
});
