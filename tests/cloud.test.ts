import assert from "node:assert/strict";
import { test } from "node:test";
import { cloud, readCloudAddress } from "../packages/providers/cloud.ts";

test("cloud listing yields before fetching subfolders and stops on cancellation", async () => {
  const calls: string[] = [];
  const controller = new AbortController();
  const provider = cloud(
    { kind: "premiumize", lan: false, endpoint: { url: "https://example.invalid" } },
    async (_, path) => {
      calls.push(path);
      return {
        status: "success",
        content: [
          { type: "folder", id: "next" },
          { type: "file", name: "Movie.mkv", size: 5, id: "1" },
          { type: "file", name: "Extra.mp4", size: 8, id: "2" },
        ],
      };
    },
    controller.signal,
  );
  const items = provider.list();
  const first = await items.next();
  assert.ok(!first.done);
  assert.equal(readCloudAddress(first.value.url).name, "Movie.mkv");
  assert.deepEqual(calls, ["/api/folder/list"]);
  controller.abort();
  await assert.rejects(items.next(), { name: "AbortError" });
  assert.equal(calls.length, 1);
});
