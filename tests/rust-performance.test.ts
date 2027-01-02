import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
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

type RecordedMetric = {
  node: number;
  rust: number;
  deltaPercent: number;
  nodeSamples: number[];
  rustSamples: number[];
};

test("the recorded beta 5 cutover results reproduce the measured medians and pass both gates", async () => {
  await verifyReport(new URL("../docs/rust-benchmarks.json", import.meta.url), [
    ["mixed", 2600000, 7],
    ["extended", 100000, 41],
  ]);
});

test("the schema 65 audit reproduces all three comparisons and the endurance workload", async () => {
  await verifyReport(new URL("../docs/rust-benchmarks-65.json", import.meta.url), [
    ["channels", 100000, 7],
    ["mixed", 2600000, 7],
    ["extended", 100000, 41],
  ]);
});

async function verifyReport(file: URL, workloads: [string, number, number][]) {
  const report = JSON.parse(await readFile(file, "utf8"));
  assert.equal(report.cpuLimit, 2);
  assert.equal(report.memoryLimitBytes, 1024 ** 3);
  assert.equal(report.postgres, 18);
  for (const [workload, count, metrics] of workloads) {
    const run = report[workload];
    assert.equal(run.count, count);
    assert.equal(run.batch, 100000);
    assert.equal(run.suite, workload === "extended");
    assert.equal(run.repetitions, 5);
    const medians: Record<string, RecordedMetric> = run.medians;
    assert.equal(Object.keys(medians).length, metrics);
    for (const [key, m] of Object.entries(medians)) {
      for (const runtime of ["node", "rust"] as const) {
        const samples = m[`${runtime}Samples`];
        assert.equal(samples.length, run.repetitions, key);
        assert.ok(
          samples.every((v) => Number.isFinite(v) && v > 0),
          key,
        );
        assert.equal(m[runtime], samples.toSorted((a, b) => a - b)[2], key);
      }
      assert.equal(m.deltaPercent, Number(((m.rust / m.node - 1) * 100).toFixed(2)), key);
    }
    assert.deepEqual(run.failures, []);
    assert.deepEqual(performanceFailures(medians), []);
  }
  const { soak } = report;
  assert.equal(soak.soakSeconds, 8 * 60 * 60);
  assert.deepEqual(soak.viewers, [1, 4, 8, 16]);
  assert.ok(Number.isSafeInteger(soak.rounds) && soak.rounds >= 4);
  let playbacks = 0;
  for (let round = 0; round < soak.rounds; round++) playbacks += soak.viewers[round % 4];
  assert.equal(soak.playbacks, playbacks);
}
