import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { resolve } from "node:path";
import { createInterface } from "node:readline";
export function disposable() {
  const url = process.env.NUVORA_TEST_DATABASE_URL;
  if (
    !url ||
    url !== process.env.NUVORA_DATABASE_URL ||
    new URL(url).hostname !== "127.0.0.1" ||
    new URL(url).pathname !== "/nuvora_test"
  )
    throw Error("Use rust-postgres.sh");
  return url;
}
export function serverBinary(override?: string) {
  return resolve(override ?? process.env.NUVORA_RUST_BINARY ?? "target/debug/nuvora-server");
}
export async function rustProcess(
  cwd: string,
  env: Record<string, string>,
  reference = false,
  onLog?: (chunk: Buffer) => void,
) {
  disposable();
  const server = spawn(
    reference ? process.execPath : serverBinary(env.NUVORA_RUST_BINARY),
    reference ? [resolve("dist/beta4/dist/server/main.js")] : [],
    { cwd, env: { ...process.env, NUVORA_PORT: "0", ...env } },
  );
  if (onLog) {
    server.stdout.on("data", onLog);
    server.stderr.on("data", onLog);
  }
  const exit = once(server, "exit");
  if (!onLog) server.stderr.pipe(process.stderr);
  try {
    for await (const line of createInterface({ input: server.stdout })) {
      const message = JSON.parse(line);
      if (message.service === "nuvora-server") {
        server.stdout.resume();
        return {
          pid: server.pid,
          base: message.address as string,
          async close() {
            server.kill("SIGTERM");
            assert.equal((await exit)[0], 0);
          },
        };
      }
    }
    throw Error("Server failed to start");
  } catch (e) {
    server.kill("SIGTERM");
    throw e;
  }
}
