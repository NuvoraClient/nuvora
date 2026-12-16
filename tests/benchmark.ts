import assert from "node:assert/strict";
import { parsePlaylist } from "../packages/iptv/m3u.ts";

async function* library() {
  for (const [type, total] of [
    ["live", 100000],
    ["movie", 500000],
    ["series", 2000000],
  ] as const) {
    for (let start = 0; start < total; start += 100) {
      let text = "";
      for (let n = start; n < start + 100; n++)
        text +=
          '#EXTINF:-1 tvg-id="' +
          n +
          '",' +
          type +
          " " +
          n +
          "\nhttps://example.invalid/" +
          type +
          "/" +
          n +
          "\n";
      yield Buffer.from(text);
    }
  }
}
const start = performance.now();
let count = 0;
for await (const _entry of parsePlaylist(library())) count++;
assert.equal(count, 2600000);
console.log({
  count,
  elapsedMs: Math.round(performance.now() - start),
  peakRssKiB: process.resourceUsage().maxRSS,
});
