import { existsSync } from "node:fs";
import { resolve } from "node:path";
import { createInterface } from "node:readline/promises";
import { Writable } from "node:stream";
import { credentials } from "../packages/api/contracts.ts";
import { connect } from "../packages/database/index.ts";

export class InputError extends Error {}

async function readPasswords(transfer: boolean) {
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
    if (lines.length !== (transfer ? 3 : 2))
      throw new InputError("Incorrect number of password entries.");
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
    const current: string[] = [];
    if (transfer) {
      process.stderr.write("Current owner password: ");
      current.push(await reader.question(""));
      process.stderr.write("\n");
    }
    process.stderr.write("New owner password (12–256 characters): ");
    const password = await reader.question("");
    process.stderr.write("\nRepeat password: ");
    return [...current, password, await reader.question("")];
  } finally {
    reader.close();
    process.stderr.write("\n");
  }
}

export async function ownerCommand(
  action: "recover" | "transfer",
  run: (
    db: Awaited<ReturnType<typeof connect>>,
    current: string,
    target: string,
    password: string,
    confirmation: string,
  ) => Promise<void>,
) {
  try {
    const transfer = action === "transfer";
    const names = process.argv.slice(2).map((name) => name.toLowerCase());
    const [current, target] = names;
    if (
      !current ||
      names.length !== (transfer ? 2 : 1) ||
      names.some((name) => !credentials.shape.username.safeParse(name).success) ||
      target === current
    )
      throw new InputError(
        `Usage: node dist/server/${action}-owner.js OWNER_USERNAME${transfer ? " MEMBER_USERNAME" : ""}`,
      );
    const url = process.env.NUVORA_DATABASE_URL;
    const path = resolve(process.env.NUVORA_HOME || ".nuvora", "database");
    if (!url && !existsSync(resolve(path, "PG_VERSION")))
      throw new InputError(
        "Existing database required. Check NUVORA_HOME and NUVORA_DATABASE_URL.",
      );
    if (transfer && process.stdin.isTTY)
      process.stderr.write(
        `Transfer ownership from ${current} to ${target}. Both accounts will be signed out.\n`,
      );
    const fields = await readPasswords(transfer);
    const confirmation = transfer ? fields.shift() : "";
    const [password, repeat] = fields;
    if (!password || password !== repeat || !credentials.shape.password.safeParse(password).success)
      throw new InputError("Enter matching passwords of 12–256 characters.");
    const db = await connect(path, url, "existing");
    try {
      await run(db, current, target ?? current, password, confirmation ?? "");
    } finally {
      await db.close();
    }
  } catch (error) {
    console.error(
      error instanceof InputError
        ? error.message
        : "Operation failed. Verify the database and application version.",
    );
    process.exitCode = 1;
  }
}
