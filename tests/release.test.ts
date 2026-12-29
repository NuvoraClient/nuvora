import assert from "node:assert/strict";
import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";

const version = JSON.parse(readFileSync("package.json", "utf8")).version;

test("only manual releases from the verified main checkout may reserve an unused version", (t) => {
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
  git("remote", "add", "origin", dir);
  const tag = `server-v${version}`;
  const candidate = {
    GITHUB_REPOSITORY: "NuvoraClient/nuvora",
    GITHUB_REF: "refs/heads/main",
    GITHUB_SHA: sha,
    GITHUB_EVENT_NAME: "workflow_dispatch",
  };
  const android = execFileSync("bash", [script, "check", "android"], { encoding: "utf8" }).trim();
  function passes(changes: Partial<typeof candidate>, component = "server") {
    return (
      spawnSync("bash", [script, "release", component], {
        env: { ...env, GIT_DIR: join(dir, ".git"), ...candidate, ...changes },
      }).status === 0
    );
  }
  assert.ok(passes({}));
  for (const change of [
    { GITHUB_REF: "refs/heads/feature" },
    { GITHUB_REPOSITORY: "other/nuvora" },
    { GITHUB_REF: `refs/tags/${tag}` },
    { GITHUB_EVENT_NAME: "push" },
    { GITHUB_EVENT_NAME: "pull_request" },
    { GITHUB_SHA: "0".repeat(40) },
  ])
    assert.equal(passes(change), false, JSON.stringify(change));
  git("tag", tag);
  assert.equal(passes({}), false);
  assert.ok(passes({}, "android"));
  git("tag", "android-v" + android);
  assert.equal(passes({}, "android"), false);
  git("remote", "remove", "origin");
  assert.equal(passes({}), false);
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
  load*|rm*) exit 0 ;;
  create*) echo fixture ;;
  cp*THIRD_PARTY*) printf 'notices' > "$3" ;;
  cp*rust-sbom*) printf '{}' > "$3" ;;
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
  assert.notEqual(verify(), 0);
  for (const arch of ["amd64", "arm64"]) writeFileSync(join(dir, `server-${arch}.cdx.json`), "{}");
  assert.equal(verify(), 0);
  writeFileSync(join(dir, "server-arm64.cdx.json"), "wrong");
  assert.notEqual(verify(), 0);
  writeFileSync(join(dir, "server-arm64.cdx.json"), "{}");
  writeFileSync(join(dir, "notices-amd64.txt"), "wrong");
  assert.notEqual(verify(), 0);
  writeFileSync(join(dir, "notices-amd64.txt"), "notices");
  assert.notEqual(verify("wrong"), 0);
  assert.notEqual(verify("revision", "amd64"), 0);
});

test("publication creates the exact tag once and promotes only verified public downloads", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "nuvora-publish-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(join(dir, "infrastructure"));
  mkdirSync(join(dir, "docs/releases"), { recursive: true });
  mkdirSync(join(dir, "assets"));
  for (const file of [
    "docs/third-party.md",
    "docs/releases/server.md",
    "docs/releases/android.md",
    "assets/compose.yaml",
    "assets/env.example",
    "certificate.txt",
    "LICENSE",
    "server-amd64.spdx.json",
    "server-amd64.cdx.json",
    "notices-amd64.txt",
    `Nuvora-${version}.apk`,
  ])
    writeFileSync(join(dir, file), file);
  const fake = (name: string, src: string) =>
    writeFileSync(
      join(dir, name),
      `#!/bin/bash
set -eu
echo "${name} $*" >> calls
${src}
`,
      { mode: 0o700 },
    );
  fake("infrastructure/check-version.sh", `echo "${version}"`);
  fake("sleep", "exit 0");
  fake(
    "gh",
    `case "$*" in
    *visibility) echo public ;;
    *POST*) test "$SCENARIO" != duplicate ;;
    *object.sha*) if [ "$SCENARIO" = mismatch ]; then echo wrong; else echo "$GITHUB_SHA"; fi ;;
    "release create "*) ;;
    *) exit 1 ;;
  esac`,
  );
  fake(
    "docker",
    `case "$*" in
    login*) cat >/dev/null ;;
    "buildx imagetools inspect $IMAGE:$VERSION")
      if [ ! -f created ]; then
        if [ "$SCENARIO" = existing ]; then exit 0; fi
        if [ "$SCENARIO" = denied ]; then echo "access denied"; exit 1; fi
        echo "manifest unknown"; exit 1
      fi
      echo ok ;;
    "push "*-amd64)
      echo "layer: Pushed"
      if [ "$SCENARIO" = push-denied ]; then echo "denied" >&2; exit 1; fi
      if [ "$SCENARIO" = missing ] || { [ "$SCENARIO" = retry ] && [ ! -f pushed ]; }; then
        touch pushed
        echo "unknown blob" >&2
        exit 1
      fi ;;
    "buildx imagetools create "*)
      if [ "$SCENARIO" = retry ] && [ ! -f created ]; then
        touch created
        echo "unknown: blob unknown to registry"
        exit 1
      fi
      touch created ;;
    "pull --platform linux/arm64 "*) test "$SCENARIO" != private ;;
    *--raw) echo manifests ;;
    *) ;;
  esac`,
  );
  fake("jq", "grep -q manifests");
  fake(
    "curl",
    `[[ "$*" == *"https://github.com/$GITHUB_REPOSITORY/releases/download/$COMPONENT-v$VERSION/"* ]]
  dest="\${!#}"
  cp "$ARTIFACTS/\${dest##*/}" "$dest"
  if [[ "$SCENARIO" = corrupt && "$dest" == *LICENSE ]]; then echo corrupt >> "$dest"; fi`,
  );
  const sha = "a".repeat(40);
  const run = (scenario: string, component = "server") => {
    writeFileSync(join(dir, "calls"), "");
    for (const name of [
      "created",
      "pushed",
      "downloads-server",
      "downloads-android",
      "android-assets",
      "assets/SHA256SUMS",
    ])
      rmSync(join(dir, name), { recursive: true, force: true });
    const result = spawnSync("bash", [resolve("infrastructure/publish.sh")], {
      cwd: dir,
      encoding: "utf8",
      env: {
        PATH: `${dir}:${process.env.PATH}`,
        VERSION: version,
        COMPONENT: component,
        ARTIFACTS: component === "server" ? "assets" : "android-assets",
        GH_TOKEN: "test",
        GITHUB_REPOSITORY: "NuvoraClient/nuvora",
        GITHUB_SHA: sha,
        GITHUB_ACTOR: "test",
        IMAGE: "ghcr.io/nuvoraclient/nuvora-server",
        SCENARIO: scenario,
      },
    });
    const calls = readFileSync(join(dir, "calls"), "utf8");
    assert.equal(
      result.status === 0,
      ["success", "retry"].includes(scenario),
      scenario + result.stderr,
    );
    return calls;
  };
  for (const scenario of ["existing", "denied", "duplicate", "mismatch"]) {
    const calls = run(scenario);
    assert.doesNotMatch(calls, /gh release create|imagetools create/);
    if (["existing", "denied"].includes(scenario)) assert.doesNotMatch(calls, /docker push|POST/);
  }
  assert.doesNotMatch(run("corrupt"), /:beta /);
  assert.doesNotMatch(run("private"), /gh release create|:beta /);
  const denied = run("push-denied");
  assert.equal(denied.match(/^docker push /gm)?.length, 1);
  assert.doesNotMatch(denied, /sleep |POST|gh release create/);
  const missing = run("missing");
  assert.equal(missing.match(/^docker push /gm)?.length, 4);
  assert.deepEqual(missing.match(/^sleep .+$/gm), ["sleep 5", "sleep 10", "sleep 20"]);
  assert.doesNotMatch(missing, /POST|gh release create|imagetools create/);
  const retry = run("retry");
  assert.equal(retry.match(/^docker push .*amd64$/gm)?.length, 2);
  assert.equal(retry.match(/^docker push .*arm64$/gm)?.length, 1);
  assert.equal(retry.match(/^docker buildx imagetools create /gm)?.length, 3);
  assert.equal(retry.match(/POST repos/g)?.length, 1);
  assert.equal(retry.match(/gh release create/g)?.length, 1);
  const calls = run("success");
  for (const arch of ["amd64", "arm64"])
    assert.ok(
      calls.includes(
        `docker pull --platform linux/${arch} ghcr.io/nuvoraclient/nuvora-server:${version}`,
      ),
    );
  assert.ok(
    calls.includes(
      `POST repos/NuvoraClient/nuvora/git/refs -f ref=refs/tags/server-v${version} -f sha=${sha}`,
    ),
  );
  assert.ok(calls.includes(`gh release create server-v${version} --verify-tag --prerelease`));
  assert.ok(calls.includes(`/download/server-v${version}/compose.yaml`));
  assert.ok(calls.includes(`/download/server-v${version}/server-amd64.cdx.json`));
  assert.doesNotMatch(calls, /Nuvora-.*apk/);
  const android = run("success", "android");
  assert.ok(android.includes(`/download/android-v${version}/Nuvora-${version}.apk`));
  assert.doesNotMatch(android, /docker |compose.yaml/);
  run("corrupt", "android");
  assert.ok(calls.indexOf(":beta ") > calls.lastIndexOf("curl "));
});
