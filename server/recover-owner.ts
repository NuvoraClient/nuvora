import { existsSync } from "node:fs";
import { resolve } from "node:path";
import { createInterface } from "node:readline/promises";
import { Writable } from "node:stream";
import { credentials } from "../packages/api/contracts.ts";
import { connect } from "../packages/database/index.ts";
import { hash } from "./security.ts";

class InputError extends Error {}

async function readPasswords() {
  if (!process.stdin.isTTY) {
    const chunks: Buffer[] = [];
    let size = 0;
    for await (const chunk of process.stdin) {
      size += chunk.length;
      if (size > 4096) throw new InputError("Password input is too long.");
      chunks.push(chunk);
    }
    const lines = Buffer.concat(chunks)
      .toString("utf8")
      .replace(/\r?\n$/, "")
      .split(/\r?\n/);
    if (lines.length !== 2)
      throw new InputError("Supply the new password twice on separate lines.");
    return lines;
  }
  // Suppress readline's terminal echo. Prompts go directly to stderr.
  const silent = new Writable({
    write(_chunk, _encoding, done) {
      done();
    },
  });
  const reader = createInterface({
    input: process.stdin,
    output: silent,
    terminal: true,
    historySize: 0,
  });
  reader.on("SIGINT", () => reader.close());
  try {
    process.stderr.write("New owner password (12–256 characters): ");
    const password = await reader.question("");
    process.stderr.write("\nRepeat password: ");
    return [password, await reader.question("")];
  } finally {
    reader.close();
    process.stderr.write("\n");
  }
}

async function recover() {
  const [, , name, ...extra] = process.argv;
  if (!name || extra.length || !credentials.shape.username.safeParse(name).success)
    throw new InputError("Usage: node dist/server/recover-owner.js OWNER_USERNAME");
  const url = process.env.NUVORA_DATABASE_URL;
  const path = resolve(process.env.NUVORA_HOME || ".nuvora", "database");
  if (!url && !existsSync(resolve(path, "PG_VERSION")))
    throw new InputError("Existing database required. Check NUVORA_HOME and NUVORA_DATABASE_URL.");
  const [password, repeat] = await readPasswords();
  if (!password || password !== repeat || !credentials.shape.password.safeParse(password).success)
    throw new InputError("Enter matching passwords of 12–256 characters.");
  const secret = await hash(password);
  const db = await connect(path, url, "existing");
  try {
    await db.transaction(async (q) => {
      const [owner] = await q<{ id: number }>(
        "UPDATE accounts SET password=$1 WHERE admin AND username=$2 AND NOT disabled RETURNING id",
        [secret, name.toLowerCase()],
      );
      if (!owner) throw new InputError("No matching active owner. No accounts changed.");
      await q("DELETE FROM sessions WHERE account=$1", [owner.id]);
      await q("INSERT INTO audit(actor,action,subject) VALUES(NULL,'owner_recovery',$1)", [
        owner.id,
      ]);
    });
  } finally {
    await db.close();
  }
  console.log("Owner password reset. All owner devices signed out.");
}

try {
  await recover();
} catch (error) {
  console.error(
    error instanceof InputError
      ? error.message
      : "Recovery failed. Verify the database and application version.",
  );
  process.exitCode = 1;
}
