import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { once } from "node:events";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { connect } from "../packages/database/index.ts";
import { hash, token } from "./fixture-crypto.ts";

const root = await mkdtemp(join(tmpdir(), "nuvora-local-test-"));
const npm = process.argv.includes("--npm");
const engine =
  process.env.CONTAINER_ENGINE ??
  (npm && !process.env.PATH?.split(":").some((p) => existsSync(join(p, "docker")))
    ? "podman"
    : "docker");
const owner = { username: "admin", password: token() };
const setupCode = token();
const source = join(root, "copy");
await mkdir(source);
await writeFile(join(source, "media.key"), token());
await mkdir(join(source, "backups"));
await writeFile(join(source, "backups", "marker"), "synthetic");
const db = await connect(join(source, "database"));
await db.query("INSERT INTO accounts(username,password,admin) VALUES('admin',$1,true)", [
  await hash(owner.password),
]);
await db.query("INSERT INTO profiles(id,name,created_for) VALUES(1,'admin',1)");
await db.query("INSERT INTO profile_access VALUES(1,1,true,true)");
await db.close();
async function launch(home: string, fromCopy: boolean) {
  const child = spawn(
    npm ? "npm" : "bash",
    [
      ...(npm ? ["run", "dev", "--"] : ["infrastructure/rust-local.sh"]),
      ...(fromCopy ? ["--from-pglite", source] : []),
    ],
    {
      detached: npm,
      env: {
        ...process.env,
        NUVORA_RUST_HOME: home,
        NUVORA_SETUP_CODE: setupCode,
        NUVORA_PORT: "0",
      },
    },
  );
  const exit = once(child, "close");
  const stop = () =>
    npm && child.pid ? process.kill(-child.pid, "SIGTERM") : child.kill("SIGTERM");
  child.stderr.pipe(process.stderr);
  const timer = setTimeout(stop, npm ? 600000 : 120000);
  try {
    for await (const line of createInterface({ input: child.stdout })) {
      if (!line.startsWith("{")) continue;
      const row = JSON.parse(line);
      if (row.service === "nuvora-server") {
        child.stdout.resume();
        return {
          base: row.address as string,
          close: async () => {
            stop();
            const [code, signal] = await exit;
            assert.ok(code === 0 || (npm && signal === "SIGTERM"));
          },
        };
      }
    }
    throw Error("Local launcher did not start");
  } finally {
    clearTimeout(timer);
  }
}
function recover(home: string, password: string) {
  return execFileSync(
    npm ? "npm" : "bash",
    [
      ...(npm ? ["run", "dev", "--"] : ["infrastructure/rust-local.sh"]),
      "recover-owner",
      owner.username,
    ],
    {
      env: { ...process.env, NUVORA_RUST_HOME: home, NUVORA_PORT: "0" },
      encoding: "utf8",
      timeout: 120000,
      input: password + "\n" + password + "\n",
      stdio: "pipe",
    },
  );
}
try {
  const empty = join(root, "missing");
  assert.throws(() => recover(empty, token()), /existing local installation/);
  assert.ok(!existsSync(empty));
  for (const mode of ["new", "transfer"]) {
    const home = join(root, mode);
    try {
      const next = token();
      for (const first of [true, false]) {
        const app = await launch(home, first && mode === "transfer");
        try {
          const setup = first && mode === "new";
          const status = await (await fetch(app.base + "/api/status")).json();
          assert.equal(status.setupRequired, setup);
          assert.equal(status.codeRequired, true);
          if (setup) {
            const missing = await fetch(app.base + "/api/setup", {
              method: "POST",
              headers: { "x-nuvora": "1", "content-type": "application/json" },
              body: JSON.stringify(owner),
            });
            assert.equal(missing.status, 403);
            await missing.arrayBuffer();
          }
          if (mode === "transfer")
            assert.equal(await readFile(join(home, "backups", "marker"), "utf8"), "synthetic");
          const res = await fetch(app.base + "/api/" + (setup ? "setup" : "login"), {
            method: "POST",
            headers: { "x-nuvora": "1", "content-type": "application/json" },
            body: JSON.stringify(
              setup
                ? { ...owner, code: setupCode }
                : first
                  ? owner
                  : { username: owner.username, password: next },
            ),
          });
          assert.equal(res.status, setup ? 201 : 200);
          await res.arrayBuffer();
        } finally {
          await app.close();
        }
        if (first) {
          const output = recover(home, next);
          assert.match(output, /Owner password reset/);
          assert.ok(!output.includes(next));
        }
      }
      console.log("Local server restart passed", mode);
    } finally {
      const id = await readFile(join(home, "instance"), "utf8").catch(() => "");
      if (/^[a-f0-9]{24}$/.test(id.trim()))
        execFileSync(engine, ["volume", "rm", "nuvora-local-" + id.trim()]);
    }
  }
} finally {
  await rm(root, { recursive: true, force: true });
}
