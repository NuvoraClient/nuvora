import { spawn } from "node:child_process";
import { lookup } from "node:dns/promises";
import { once } from "node:events";
import { createInterface } from "node:readline";
import { Readable } from "node:stream";
import ip from "ipaddr.js";
import type { Source } from "../../core/media.ts";
import type { Provider } from "./transport.ts";

export function relativePath(encoded: string) {
  const path = Buffer.from(encoded, "base64url").toString("utf8");
  if (
    path.length > 2048 ||
    path.split("/").some((part) => !part || /[\\:*?"<>|\p{Cc}]|[. ]$/u.test(part))
  )
    throw Error("Invalid share path");
  return path;
}
async function helper(
  provider: Provider,
  command: "list" | "test" | "read",
  signal: AbortSignal,
  path = "",
  range = "",
) {
  const { url, username, password } = provider.endpoint;
  const endpoint = new URL(url);
  if (
    provider.kind !== "smb" ||
    !provider.lan ||
    endpoint.protocol !== "smb:" ||
    !username ||
    !password
  )
    throw Error("Unavailable share");
  const targets = await lookup(endpoint.hostname.replace(/^\[|\]$/g, ""), { all: true });
  const first = targets[0];
  if (
    !first ||
    !targets.every((t) => ["private", "uniqueLocal"].includes(ip.process(t.address).range()))
  )
    throw Error("Private address required");
  const cp = process.env.NUVORA_SMB_CLASSPATH ?? "/opt/nuvora-smb:/opt/nuvora-smb/*";
  const child = spawn("java", ["-Xmx96m", "-cp", cp, "NuvoraShare"], {
    stdio: ["pipe", "pipe", "ignore"],
    env: { PATH: process.env.PATH },
    signal,
  });
  const result = once(child, "close").then(
    ([status]) => status === 0,
    () => false,
  );
  child.stdin.on("error", () => {});
  child.stdin.end(
    [
      first.address,
      username,
      password,
      decodeURIComponent(endpoint.pathname.slice(1)),
      command,
      path,
      range,
    ]
      .map((v) => Buffer.from(v).toString("base64") + "\n")
      .join(""),
  );
  return {
    stream: child.stdout,
    result,
    close: () => {
      if (child.exitCode === null) child.kill();
    },
  };
}
export async function* shareFiles(
  provider: Provider,
  test = false,
  signal = AbortSignal.timeout(600000),
): AsyncGenerator<Source> {
  const task = await helper(provider, test ? "test" : "list", signal);
  try {
    for await (const line of createInterface({ input: task.stream })) {
      const path = relativePath(line);
      const name = path.split("/").at(-1) as string;
      yield {
        title: name.slice(0, 250),
        kind: "vod",
        group: "SMB",
        providerId: "",
        duration: 1,
        url:
          "https://smb.invalid/" +
          Buffer.from(path).toString("base64url") +
          "." +
          name.split(".").at(-1),
      };
    }
    if (!(await task.result)) throw Error("Share unavailable");
  } finally {
    task.close();
  }
}
export async function shareRead(
  provider: Provider,
  url: string,
  range: string | undefined,
  signal: AbortSignal,
) {
  const ref = /^https:\/\/smb\.invalid\/([a-zA-Z0-9_-]+)\.[a-zA-Z0-9]{2,6}$/.exec(url)?.[1];
  if (!ref || (range && !/^bytes=(?:\d{1,16}-\d{0,16}|-\d{1,16})$/.test(range)))
    throw Error("Invalid file request");
  const task = await helper(provider, "read", signal, relativePath(ref), range);
  const bytes = task.stream[Symbol.asyncIterator]();
  let header: Buffer = Buffer.alloc(0);
  try {
    while (header.length < 24) {
      const part = await bytes.next();
      if (part.done) throw Error("Missing file");
      header = Buffer.concat([header, part.value]);
    }
    const size = Number(header.readBigInt64BE(0)),
      start = Number(header.readBigInt64BE(8)),
      end = Number(header.readBigInt64BE(16));
    if (!Number.isSafeInteger(size) || size <= 0) throw Error("Invalid size");
    const invalid = start > end || start >= size;
    async function* body() {
      try {
        if (invalid) return;
        if (header.length > 24) yield header.subarray(24);
        for await (const chunk of bytes) yield chunk;
        if (!(await task.result)) throw Error("Incomplete file");
      } finally {
        task.close();
      }
    }
    const output = Readable.from(body(), { objectMode: false });
    output.on("close", task.close);
    return Object.assign(output, {
      statusCode: invalid ? 416 : range ? 206 : 200,
      headers: {
        "accept-ranges": "bytes",
        "content-length": String(invalid ? 0 : end - start + 1),
        "content-type": "application/octet-stream",
        "content-range": invalid
          ? "bytes */" + size
          : range
            ? "bytes " + start + "-" + end + "/" + size
            : undefined,
      } as Record<string, string | undefined>,
    });
  } catch (error) {
    task.close();
    throw error;
  }
}
