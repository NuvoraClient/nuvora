import { setTimeout as sleep } from "node:timers/promises";

type Candidate = { repository: string; branch: string; sha: string };

export async function requireVerification(
  { repository, branch, sha }: Candidate,
  request: (url: URL) => Promise<Response>,
  wait: () => Promise<void> = () => sleep(30_000),
) {
  const url = new URL(
    `https://api.github.com/repos/${repository}/actions/workflows/check.yml/runs`,
  );
  // Check the newest matching push, including failures and runs still in progress.
  url.search = new URLSearchParams({
    event: "push",
    branch,
    head_sha: sha,
    per_page: "1",
  }).toString();
  for (let poll = 0; poll <= 60; poll++) {
    const response = await request(url);
    if (!response.ok) throw Error(`Cannot check Verify Nuvora (GitHub HTTP ${response.status}).`);
    const run = (await response.json()).workflow_runs?.[0];
    if (!run)
      throw Error(
        `No Verify Nuvora push run for ${branch} at ${sha}. Push the branch before requesting a release.`,
      );
    if (
      run.path !== ".github/workflows/check.yml" ||
      run.event !== "push" ||
      run.head_sha !== sha ||
      run.head_branch !== branch ||
      run.repository?.full_name !== repository ||
      run.head_repository?.full_name !== repository
    ) {
      throw Error("Verification does not match the requested branch and commit.");
    }
    const link = `https://github.com/${repository}/actions/runs/${run.id}`;
    if (run.status === "completed") {
      if (run.conclusion !== "success")
        throw Error(`Verify Nuvora ended with ${run.conclusion}. Review ${link}`);
      return link;
    }
    if (poll === 60) throw Error(`Still waiting after 30 minutes. Check ${link} before retrying.`);
    if (poll === 0) console.log(`Waiting for Verify Nuvora at ${link}`);
    await wait();
  }
}

export async function checkEnvironments(
  repository: string,
  request: (url: URL) => Promise<Response>,
) {
  for (const name of ["beta-signing", "beta-publication"]) {
    const endpoint = new URL(`https://api.github.com/repos/${repository}/environments/${name}`);
    const response = await request(endpoint);
    if (!response.ok) throw Error(`Cannot check ${name} (GitHub HTTP ${response.status}).`);
    const environment = await response.json();
    const reviewers = environment.protection_rules?.find(
      (rule: { type: string }) => rule.type === "required_reviewers",
    );
    if (name === "beta-signing" && reviewers)
      throw Error(
        "Remove required reviewers from beta-signing. Keep approval on beta-publication.",
      );
    if (name === "beta-publication" && !reviewers?.reviewers?.length)
      throw Error("Configure a required reviewer on beta-publication before releasing.");
    const policies = await request(new URL(endpoint.href + "/deployment-branch-policies"));
    if (!policies.ok)
      throw Error(`Cannot check deployment branches for ${name} (GitHub HTTP ${policies.status}).`);
    const { total_count, branch_policies } = await policies.json();
    const policy = branch_policies?.[0];
    if (
      !environment.deployment_branch_policy?.custom_branch_policies ||
      total_count !== 1 ||
      policy?.name !== "main" ||
      policy?.type !== "branch"
    )
      throw Error(`Restrict ${name} to the main branch alone. See docs/release.md.`);
  }
}

if (import.meta.main) {
  const {
    GITHUB_REPOSITORY: repository,
    GITHUB_REF_NAME: branch,
    GITHUB_SHA: sha,
    GITHUB_TOKEN: token,
    GITHUB_REF_TYPE,
  } = process.env;
  if (
    repository !== "NuvoraClient/nuvora" ||
    branch !== "main" ||
    !sha ||
    !token ||
    GITHUB_REF_TYPE !== "branch"
  )
    throw Error("Run Release on the main branch of NuvoraClient/nuvora.");
  const request = (url: URL) =>
    fetch(url, {
      headers: { Accept: "application/vnd.github+json", Authorization: `Bearer ${token}` },
      redirect: "error",
      signal: AbortSignal.timeout(15000),
    });
  await checkEnvironments(repository, request);
  const link = await requireVerification({ repository, branch, sha }, request);
  console.log(`Using successful verification of ${sha}: ${link}`);
}
