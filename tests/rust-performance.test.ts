import assert from "node:assert/strict";
import test from "node:test";
import { performanceFailures } from "./rust-performance.ts";

test("performance gate accepts either memory win and rejects regressions on any workload", () => {
  const equal = { node: 100, rust: 100 };
  const win = { node: 100, rust: 75 };
  const sample = {
    idleKiB: win,
    peakKiB: equal,
    importMs: { node: 100, rust: 110 },
    cpuMs: equal,
    searchP95Ms: { node: 1, rust: 3 },
    broadSearchP95Ms: equal,
  };
  assert.deepEqual(performanceFailures(sample), []);
  assert.deepEqual(performanceFailures({ ...sample, idleKiB: equal, peakKiB: win }), []);
  assert.deepEqual(performanceFailures({ ...sample, idleKiB: { node: 100, rust: 75.01 } }), [
    "Insufficient memory reduction",
  ]);
  assert.deepEqual(
    performanceFailures({
      ...sample,
      broadSearchP95Ms: { node: 2, rust: 8 },
      restoreMs: { node: 1000, rust: 1101 },
      heartbeat16P95Ms: { node: 1, rust: 3.1 },
    }),
    ["Regression in broadSearchP95Ms", "Regression in restoreMs", "Regression in heartbeat16P95Ms"],
  );
  assert.ok(performanceFailures({}).length);
  assert.ok(performanceFailures({ ...sample, syncMs: { node: 100, rust: Number.NaN } }).length);
});
