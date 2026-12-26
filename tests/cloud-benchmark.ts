import assert from "node:assert/strict";
import { cloud } from "../packages/providers/cloud.ts";

// Ten synthetic folders at the per-page limit. Include no storage or network.
const provider = cloud(
  { kind: "premiumize", lan: false, endpoint: { url: "https://example.invalid" } },
  async (_, path) => {
    const folder = new URL(path, "https://example.invalid").searchParams.get("id");
    const content = folder
      ? Array.from({ length: 10000 }, (_, i) => ({
          type: "file",
          name: `Movie ${folder} ${i}.mkv`,
          id: `${folder}_${i}`,
          size: 102400,
        }))
      : Array.from({ length: 10 }, (_, i) => ({ type: "folder", id: String(i + 1) }));
    return { status: "success", content };
  },
  new AbortController().signal,
);
const start = performance.now();
let firstMs = 0;
let count = 0;
for await (const item of await provider.list()) {
  if (!count) firstMs = performance.now() - start;
  assert.equal(item.kind, "vod");
  count++;
}
assert.equal(count, 100000);
console.log({
  count,
  firstMs,
  totalMs: performance.now() - start,
  peakKiB: process.resourceUsage().maxRSS,
});
