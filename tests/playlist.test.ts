import assert from "node:assert/strict";
import { Readable } from "node:stream";
import test from "node:test";
import { PlaylistError, parsePlaylist } from "../packages/iptv/m3u.ts";

test("preserves UTF-8 across chunks, quoted commas, metadata and partial successes", async () => {
  const input = Buffer.from(
    '\uFEFF#EXTM3U\r\n#EXTINF:-1 tvg-id="c" group-title="A, B",München, TV\r\nhttps://media.test/1\n#EXTINF:bad\nhttps://bad.test\nfile:///etc\nhttps://x:y@media.test\nhttps://media.test/movie/2',
  );
  const stats = { skipped: 0 };
  assert.deepEqual(
    await Array.fromAsync(parsePlaylist(Readable.from([...input].map((b) => Buffer.of(b))), stats)),
    [
      {
        title: "München, TV",
        providerId: "c",
        group: "A, B",
        url: "https://media.test/1",
        kind: "live",
      },
      {
        title: "media.test",
        providerId: "",
        group: "",
        url: "https://media.test/movie/2",
        kind: "vod",
      },
    ],
  );
  assert.equal(stats.skipped, 3);
});
test("retains direct HTTPS logos for live channels and movies and ignores malformed artwork", async () => {
  const links = [
    "https://images.invalid/a.png?x=1,2",
    "file:///tmp/icon",
    "http://images.invalid/icon",
    "https://user@images.invalid/icon",
    "https://images.invalid/icon#part",
    "https://images.invalid/movie.png",
  ];
  const input = links
    .map(
      (link, i) =>
        `#EXTINF:-1 tvg-logo="${link}",Item ${i}\nhttps://media.invalid/${i === 5 ? "movie" : "live"}/${i}`,
    )
    .join("\n");
  const items = await Array.fromAsync(parsePlaylist(Readable.from([Buffer.from(input)])));
  assert.deepEqual(
    items.map((item) => item.logo),
    [links[0], undefined, undefined, undefined, undefined, links[5]],
  );
});

test("rejects oversized lines and HLS segment lists", async () => {
  for (const bad of ["a".repeat(20000), "#EXTM3U\n#EXT-X-TARGETDURATION:5"]) {
    await assert.rejects(
      Array.fromAsync(parsePlaylist(Readable.from([Buffer.from(bad)]))),
      PlaylistError,
    );
  }
});
test("stopping after one channel cancels upstream reads", async () => {
  let closed = false;
  async function* source() {
    try {
      yield Buffer.from("https://media.test\n");
      throw Error("overread");
    } finally {
      closed = true;
    }
  }
  for await (const entry of parsePlaylist(source())) {
    assert.equal(entry.kind, "live");
    break;
  }
  assert.ok(closed);
});

test("runtime is bounded to whole seconds and applies only to movies and episodes", async () => {
  const input = ["30.75", "0", "-1", "bad", "300oops", "31536001", "Infinity", "999", "90"]
    .map(
      (value, index) =>
        `#EXTINF:${value},Item ${index}\nhttps://media.test/${index === 7 ? "live" : index === 8 ? "series" : "movie"}/${index}`,
    )
    .join("\n");
  const items = await Array.fromAsync(parsePlaylist(Readable.from([Buffer.from(input)])));
  assert.deepEqual(
    items.map((item) => item.duration),
    [30, undefined, undefined, undefined, undefined, undefined, undefined, undefined, 90],
  );
});

test("stream alternatives stay on the original HTTPS provider and hints apply to one entry", async () => {
  const input = `#EXTINF:-1 nuvora-mpd="https://media.test/primary.mpd",First
https://media.test/primary.ts
#EXTINF:-1 nuvora-ts="https://different.test/live.ts",Foreign
https://media.test/foreign.mpd
#EXTINF:-1 nuvora-ts="http://media.test/channel.ts",Insecure
https://media.test/insecure.mpd
#EXTINF:-1,Second
#KODIPROP:mimetype=application/dash+xml
https://media.test/channel
#EXTINF:-1,Third
https://media.test/plain.m3u8`;
  const stats = { skipped: 0 };
  const rows = await Array.fromAsync(parsePlaylist(Readable.from([Buffer.from(input)]), stats));
  assert.equal(stats.skipped, 2);
  assert.deepEqual(
    rows.map((row) => row.formats),
    [{ dash: false, mpd: "https://media.test/primary.mpd" }, { dash: true }, undefined],
  );
});
