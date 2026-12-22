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
        `No Verify Nuvora push run for ${branch} at ${sha}. Push the branch before preparing a beta.`,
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

if (import.meta.main) {
  const {
    GITHUB_REPOSITORY: repository,
    GITHUB_REF_NAME: branch,
    GITHUB_SHA: sha,
    GITHUB_TOKEN: token,
    GITHUB_REF_TYPE,
  } = process.env;
  if (!repository || !branch || !sha || !token || GITHUB_REF_TYPE !== "branch")
    throw Error("Run Prepare public beta on a verified branch.");
  const link = await requireVerification({ repository, branch, sha }, (url) =>
    fetch(url, {
      headers: { Accept: "application/vnd.github+json", Authorization: `Bearer ${token}` },
      redirect: "error",
      signal: AbortSignal.timeout(15000),
    }),
  );
  console.log(`Using successful verification of ${sha}: ${link}`);
}
