import assert from "node:assert/strict";
import { test } from "node:test";
import { requireVerification } from "../infrastructure/check-verification.ts";

const candidate = { repository: "example/nuvora", branch: "test/android", sha: "a".repeat(40) };
const run = {
  id: 123,
  path: ".github/workflows/check.yml",
  event: "push",
  head_branch: candidate.branch,
  head_sha: candidate.sha,
  repository: { full_name: candidate.repository },
  head_repository: { full_name: candidate.repository },
  status: "completed",
  conclusion: "success",
};
const runs = (...results: unknown[]) => Response.json({ workflow_runs: results });

test("manual beta waits for the exact push without starting a new verification", async () => {
  let waits = 0;
  const link = await requireVerification(
    candidate,
    async (url) => {
      assert.equal(url.pathname, "/repos/example/nuvora/actions/workflows/check.yml/runs");
      assert.deepEqual(Object.fromEntries(url.searchParams), {
        branch: candidate.branch,
        head_sha: candidate.sha,
        event: "push",
        per_page: "1",
      });
      if (waits === 0) return runs({ ...run, status: "queued", conclusion: null });
      if (waits === 1) return runs({ ...run, status: "in_progress", conclusion: null });
      return runs(run);
    },
    async () => {
      waits++;
    },
  );
  assert.equal(waits, 2);
  assert.equal(link, "https://github.com/example/nuvora/actions/runs/123");
});

test("a missing or unsuccessful verification cannot be replaced with an older success", async () => {
  await assert.rejects(
    requireVerification(candidate, async () => runs()),
    /No Verify Nuvora push run/,
  );
  await assert.rejects(
    requireVerification(candidate, async () => new Response(null, { status: 403 })),
    /HTTP 403/,
  );
  for (const conclusion of ["cancelled", "failure", "timed_out", "skipped", "neutral", null]) {
    await assert.rejects(
      requireVerification(candidate, async () => runs({ ...run, conclusion }, run)),
      /ended with/,
    );
  }
  await assert.rejects(
    requireVerification(
      candidate,
      async () => runs({ ...run, status: "queued", conclusion: null }),
      async () => {},
    ),
    /Still waiting/,
  );
});

test("a green result from another workflow, commit, event, branch or repository cannot qualify", async () => {
  for (const mismatch of [
    { path: ".github/workflows/beta.yml" },
    { head_sha: "b".repeat(40) },
    { event: "pull_request" },
    { head_branch: "main" },
    { repository: { full_name: "other/nuvora" } },
    { head_repository: { full_name: "fork/nuvora" } },
  ]) {
    await assert.rejects(
      requireVerification(candidate, async () => runs({ ...run, ...mismatch })),
      /does not match/,
    );
  }
});
