import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";

export const samples = 24;
// cgroup v2 on a local Linux engine. Omit these counters on remote engines.
function cgroup() {
  try {
    const id = process.env.NUVORA_TEST_PG_CONTAINER ?? "";
    assert.match(id, /^[a-f0-9]{64}$/);
    const engine = process.env.CONTAINER_ENGINE === "podman" ? "podman" : "docker";
    const pid = execFileSync(engine, ["inspect", "--format", "{{.State.Pid}}", id], {
      encoding: "utf8",
    }).trim();
    assert.match(pid, /^[0-9]+$/);
    const path = readFileSync(`/proc/${pid}/cgroup`, "utf8").match(/^0::(.+)$/m)?.[1];
    assert.ok(path?.includes(id) && !path.includes(".."));
    return `/sys/fs/cgroup${path}`;
  } catch {
    return undefined;
  }
}
const group = cgroup();
function stats() {
  if (!group) return undefined;
  const read = (file: string) => readFileSync(`${group}/${file}`, "utf8");
  const memory = Object.fromEntries(
    read("memory.stat")
      .trim()
      .split("\n")
      .map((line) => line.split(" ")),
  );
  const events = read("memory.events");
  let pressure = "";
  try {
    pressure = read("memory.pressure");
  } catch {
    // Some cgroup v2 hosts run without pressure stall accounting.
  }
  const mib = (s: string) => Math.round(Number(s) / 1048576);
  return {
    cpu: Number(read("cpu.stat").match(/^usage_usec (\d+)/m)?.[1]) / 1000,
    oom: Number(events.match(/^oom (\d+)/m)?.[1]),
    kills: Number(events.match(/^oom_kill (\d+)/m)?.[1]),
    some: Number(pressure.match(/^some .*total=(\d+)/m)?.[1]),
    full: Number(pressure.match(/^full .*total=(\d+)/m)?.[1]),
    anon: mib(memory.anon),
    file: mib(memory.file),
    shmem: mib(memory.shmem),
    total: mib(read("memory.current")),
  };
}
export const ms = (n: number) => Number(n.toFixed(2));
export async function measure(
  label: string,
  fn: (i: number) => Promise<unknown>,
  parallel = 1,
  n = samples,
  intervalMs = 0,
  finished?: () => boolean,
) {
  const before = stats();
  let peak = before;
  const sample = () => {
    const value = stats();
    if (peak && value)
      peak = {
        ...value,
        anon: Math.max(peak.anon, value.anon),
        file: Math.max(peak.file, value.file),
        shmem: Math.max(peak.shmem, value.shmem),
        total: Math.max(peak.total, value.total),
      };
    return value;
  };
  const timer = setInterval(sample, 20);
  const times: number[] = [];
  const start = performance.now();
  try {
    for (let offset = 0; offset < n; offset += parallel) {
      if (intervalMs) await new Promise((resolve) => setTimeout(resolve, intervalMs));
      if (times.length && finished?.()) break;
      await Promise.all(
        Array.from({ length: Math.min(parallel, n - offset) }, async (_, j) => {
          const begin = performance.now();
          await fn(offset + j);
          times.push(performance.now() - begin);
        }),
      );
    }
  } finally {
    clearInterval(timer);
  }
  const end = sample();
  times.sort((a, b) => a - b);
  const percentile = (p: number) => {
    const value = times[Math.ceil(times.length * p) - 1];
    assert.ok(value !== undefined, "Expected a timing sample");
    return ms(value);
  };
  console.log(
    JSON.stringify({
      label,
      n: times.length,
      parallel,
      wallMs: ms(performance.now() - start),
      medianMs: percentile(0.5),
      p95Ms: percentile(0.95),
      maxMs: percentile(1),
      ...(before && end && peak
        ? {
            pgCpuMs: ms(end.cpu - before.cpu),
            oom: end.oom - before.oom,
            oomKills: end.kills - before.kills,
            pressureMs: {
              some: ms((end.some - before.some) / 1000),
              full: ms((end.full - before.full) / 1000),
            },
            memoryMiB: {
              initial: before.total,
              peak: peak.total,
              anon: peak.anon,
              file: peak.file,
              shmem: peak.shmem,
            },
          }
        : {}),
    }),
  );
}
