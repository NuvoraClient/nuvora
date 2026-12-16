import assert from "node:assert/strict";
import test from "node:test";
import { type Position, progressQueue } from "../packages/sync/progress.ts";

test("rapid progress events coalesce and always use acknowledged revisions", async () => {
  const writes: Position[] = [];
  const save = progressQueue(
    { revision: 2, seconds: 0 },
    async (pos) => {
      writes.push(pos);
      return { ...pos, revision: pos.revision + 1 };
    },
    (error) => {
      throw error;
    },
  );
  await Promise.all([save(5), save(10), save(20)]);
  assert.deepEqual(writes, [
    { seconds: 5, revision: 2 },
    { seconds: 20, revision: 3 },
  ]);
});
test("conflicts stop automatic writes until the user reloads", async () => {
  let failed = 0;
  const save = progressQueue(
    { revision: 0, seconds: 0 },
    async () => {
      throw new Error("conflict");
    },
    () => {
      failed++;
    },
  );
  await save(1);
  await save(2);
  assert.equal(failed, 1);
});
