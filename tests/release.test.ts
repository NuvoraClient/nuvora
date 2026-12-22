import assert from "node:assert/strict";
import { execFileSync, spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";

const version = JSON.parse(readFileSync("package.json", "utf8")).version;

test("beta rehearsal checks versions without a tag and publication requires a tested, protected commit", (t) => {
  const script = "infrastructure/check-version.sh";
  assert.equal(execFileSync("bash", [script], { encoding: "utf8" }).trim(), version);
  const dir = mkdtempSync(join(tmpdir(), "nuvora-tag-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const env = { PATH: process.env.PATH, GIT_CONFIG_GLOBAL: "/dev/null", GIT_CONFIG_NOSYSTEM: "1" };
  const git = (...args: string[]) =>
    execFileSync(
      "git",
      ["-c", "user.name=Test", "-c", "user.email=test@example.invalid", ...args],
      { cwd: dir, env, encoding: "utf8" },
    ).trim();
  git("init", "-q", "-b", "main");
  git("commit", "-qm", "fixture", "--allow-empty");
  const sha = git("rev-parse", "HEAD");
  const tag = `v${version}`;
  const candidate = {
    GITHUB_REPOSITORY: "NuvoraClient/nuvora",
    GITHUB_REF: `refs/tags/v${version}`,
    GITHUB_SHA: sha,
    GITHUB_REF_PROTECTED: "true",
  };
  function passes(changes: Partial<typeof candidate>) {
    return (
      spawnSync("bash", [script, "publish"], {
        env: { ...env, GIT_DIR: join(dir, ".git"), ...candidate, ...changes },
      }).status === 0
    );
  }
  git("tag", tag);
  assert.equal(passes({}), false);
  git("tag", "-fa", tag, "-m", `SHIELD-Commit: ${sha.slice(0, 8)}`);
  assert.equal(passes({}), false);
  git("tag", "-fa", tag, "-m", `SHIELD-Commit: ${sha}`);
  assert.ok(passes({}));
  for (const change of [
    { GITHUB_REF: "refs/heads/main" },
    { GITHUB_REPOSITORY: "other/nuvora" },
    { GITHUB_REF: "refs/tags/v0.0.0-beta.0" },
    { GITHUB_REF_PROTECTED: "false" },
    { GITHUB_SHA: "0".repeat(40) },
  ])
    assert.equal(passes(change), false, JSON.stringify(change));
});

test("packaged Compose pins the release image and contains only the example configuration", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "nuvora-release-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const pkg = join(dir, "deploy");
  const script = "infrastructure/package-compose.sh";
  execFileSync("bash", [script, pkg]);
  const compose = readFileSync(join(pkg, "compose.yaml"), "utf8");
  assert.ok(compose.includes(`    image: ghcr.io/nuvoraclient/nuvora-server:${version}\n`));
  assert.doesNotMatch(compose, /build:|nuvora-server:local/);
  assert.deepEqual(readFileSync(join(pkg, "env.example")), readFileSync(".env.example"));
  assert.notEqual(spawnSync("bash", [script, pkg]).status, 0);
});

test("publication rejects missing inventories and images from the wrong CPU or commit before pushing", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "nuvora-inventory-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(
    join(dir, "docker"),
    `#!/bin/bash
case "$*" in
  load*) exit 0 ;;
  *Architecture*) echo "linux/\${ARCH_OVERRIDE:-\${3#*:}}" ;;
  *revision*) echo "revision" ;;
  *) exit 1 ;;
esac
`,
    { mode: 0o700 },
  );
  const script = resolve("infrastructure/verify-images.sh");
  const verify = (sha = "revision", arch = "") =>
    spawnSync("bash", [script], {
      cwd: dir,
      env: { PATH: `${dir}:${process.env.PATH}`, GITHUB_SHA: sha, ARCH_OVERRIDE: arch },
    }).status;
  assert.notEqual(verify(), 0);
  for (const arch of ["amd64", "arm64"]) {
    writeFileSync(join(dir, `notices-${arch}.txt`), "notices");
    writeFileSync(join(dir, `server-${arch}.spdx.json`), "{}");
  }
  assert.equal(verify(), 0);
  assert.notEqual(verify("wrong"), 0);
  assert.notEqual(verify("revision", "amd64"), 0);
});
