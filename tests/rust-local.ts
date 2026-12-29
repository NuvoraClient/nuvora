import assert from "node:assert/strict";
import { spawn, execFileSync } from "node:child_process";
import { existsSync } from "node:fs";
import { once } from "node:events";
import { mkdtemp, readFile, rm, mkdir, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { connect } from "../packages/database/index.ts";
import { hash, token } from "../server/security.ts";

const root = await mkdtemp(join(tmpdir(), "nuvora-local-test-"));
const npm = process.argv.includes("--npm");
const engine =
  process.env.CONTAINER_ENGINE ??
  (npm && !process.env.PATH?.split(":").some((p) => existsSync(join(p, "docker")))
    ? "podman"
    : "docker");
const owner = { username: "admin", password: token() };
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
      ...(npm ? ["run", "local:rust", "--"] : ["infrastructure/rust-local.sh"]),
      ...(fromCopy ? ["--from-pglite", source] : []),
    ],
    { detached: npm, env: { ...process.env, NUVORA_RUST_HOME: home, NUVORA_PORT: "0" } },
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
try {
  for (const mode of ["new", "transfer"]) {
    const home = join(root, mode);
    try {
      for (const first of [true, false]) {
        const app = await launch(home, first && mode === "transfer");
        try {
          const setup = first && mode === "new";
          assert.equal((await (await fetch(app.base + "/api/status")).json()).setupRequired, setup);
          if (mode === "transfer")
            assert.equal(await readFile(join(home, "backups", "marker"), "utf8"), "synthetic");
          const res = await fetch(app.base + "/api/" + (setup ? "setup" : "login"), {
            method: "POST",
            headers: { "x-nuvora": "1", "content-type": "application/json" },
            body: JSON.stringify(owner),
          });
          assert.equal(res.status, setup ? 201 : 200);
          await res.arrayBuffer();
        } finally {
          await app.close();
        }
      }
      console.log("Local candidate restart passed", mode);
    } finally {
      const id = await readFile(join(home, "instance"), "utf8").catch(() => "");
      if (/^[a-f0-9]{24}$/.test(id.trim()))
        execFileSync(engine, ["volume", "rm", "nuvora-local-" + id.trim()]);
    }
  }
} finally {
  await rm(root, { recursive: true, force: true });
}
