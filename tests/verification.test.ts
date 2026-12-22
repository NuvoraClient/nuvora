import assert from "node:assert/strict";
import { test } from "node:test";
import { checkEnvironments, requireVerification } from "../infrastructure/check-verification.ts";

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

test("manual release waits for the exact push without starting a new verification", async () => {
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
    { path: ".github/workflows/release.yml" },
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

test("signing is automatic and publication requires an independent environment gate on main", async () => {
  const review = { type: "required_reviewers", reviewers: [{ type: "User" }] };
  const branch = { name: "main", type: "branch" };
  const settings = { deployment_branch_policy: { custom_branch_policies: true } };
  const signing = { ...settings, protection_rules: [] };
  const publishing = { ...settings, protection_rules: [review] };
  const policy = { total_count: 1, branch_policies: [branch] };
  const defaults: Record<string, unknown> = {
    "beta-signing": signing,
    "beta-signing/deployment-branch-policies": policy,
    "beta-publication": publishing,
    "beta-publication/deployment-branch-policies": policy,
  };
  const check = (overrides: Record<string, unknown>) => {
    const responses = { ...defaults, ...overrides };
    return checkEnvironments(candidate.repository, async (url) => {
      const key = url.pathname.replace(`/repos/${candidate.repository}/environments/`, "");
      assert.ok(Object.hasOwn(defaults, key));
      return responses[key] ? Response.json(responses[key]) : new Response(null, { status: 403 });
    });
  };
  await check({});
  await assert.rejects(check({ "beta-signing": publishing }), /Remove required reviewers/);
  await assert.rejects(check({ "beta-publication": signing }), /required reviewer/);
  for (const name of Object.keys(defaults))
    await assert.rejects(check({ [name]: null }), /HTTP 403/);
  for (const name of ["beta-signing", "beta-publication"]) {
    for (const rule of [
      { ...branch, type: "tag" },
      { ...branch, name: "*" },
      { ...branch, name: "dev" },
    ]) {
      await assert.rejects(
        check({ [`${name}/deployment-branch-policies`]: { ...policy, branch_policies: [rule] } }),
        /main branch/,
      );
    }
    await assert.rejects(
      check({ [`${name}/deployment-branch-policies`]: { ...policy, total_count: 2 } }),
      /main branch/,
    );
  }
});
