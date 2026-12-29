type Comparison = { node: number; rust: number };
export function performanceFailures(metrics: Record<string, Comparison>) {
  const failures: string[] = [];
  for (const required of [
    "idleKiB",
    "peakKiB",
    "importMs",
    "cpuMs",
    "searchP95Ms",
    "broadSearchP95Ms",
  ]) {
    if (!Object.hasOwn(metrics, required)) failures.push("Missing " + required);
  }
  const improves = (m: Comparison | undefined) => m && m.rust <= 0.75 * m.node;
  if (!improves(metrics.idleKiB) && !improves(metrics.peakKiB))
    failures.push("Insufficient memory reduction");
  for (const [key, { node, rust }] of Object.entries(metrics)) {
    if (![node, rust].every((n) => Number.isFinite(n) && n > 0)) failures.push("Invalid " + key);
    else if (rust > 1.1 * node && (!key.endsWith("Ms") || rust - node > 2))
      failures.push("Regression in " + key);
  }
  return failures;
}
