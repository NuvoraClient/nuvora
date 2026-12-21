import {
  argon2,
  createCipheriv,
  createDecipheriv,
  createHash,
  randomBytes,
  timingSafeEqual,
} from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { Failure } from "./failure.ts";

export const token = () => randomBytes(32).toString("hex");
export const digest = (s: string) => createHash("sha256").update(s).digest("hex");
export function hash(password: string, salt = randomBytes(16).toString("hex")) {
  return new Promise<string>((resolve, reject) => {
    argon2(
      "argon2id",
      {
        message: password,
        nonce: Buffer.from(salt, "hex"),
        parallelism: 1,
        tagLength: 32,
        memory: 32768,
        passes: 3,
      },
      (err, key) => {
        if (err) reject(err);
        else resolve(`v1:${salt}:${key.toString("hex")}`);
      },
    );
  });
}
export async function matches(password: string, encoded?: string) {
  const computed = await hash(password, encoded?.split(":")[1]);
  return !!encoded && timingSafeEqual(Buffer.from(computed), Buffer.from(encoded));
}
export function localKey(dir: string) {
  const path = join(dir, "media.key");
  if (!existsSync(path)) writeFileSync(path, token(), { mode: 0o600, flag: "wx" });
  return readFileSync(path, "utf8").trim();
}
export function vault(secret: string) {
  if (!/^[a-f0-9]{64}$/i.test(secret))
    throw Error("NUVORA_MEDIA_KEY requires 32 hex-encoded bytes");
  const key = Buffer.from(secret, "hex");
  return {
    seal(url: string) {
      const iv = randomBytes(12);
      const cipher = createCipheriv("aes-256-gcm", key, iv);
      const data = Buffer.concat([cipher.update(url), cipher.final()]);
      return Buffer.concat([iv, cipher.getAuthTag(), data]).toString("base64");
    },
    open(value: string) {
      const data = Buffer.from(value, "base64");
      const cipher = createDecipheriv("aes-256-gcm", key, data.subarray(0, 12));
      cipher.setAuthTag(data.subarray(12, 28));
      return Buffer.concat([cipher.update(data.subarray(28)), cipher.final()]).toString();
    },
  };
}

// A second, process-local budget across peer addresses. Reserve before the
// expensive check so concurrent failures cannot exceed the same window.
export function attemptBudget() {
  const windows = new Map<string, { until: number; count: number }>();
  return async (key: string, verify: () => Promise<boolean>) => {
    const now = Date.now();
    let bucket = windows.get(key);
    if (!bucket || bucket.until <= now) {
      windows.delete(key);
      if (windows.size >= 4096) windows.delete(windows.keys().next().value as string);
      bucket = { count: 0, until: now + 60_000 };
      windows.set(key, bucket);
    }
    if (bucket.count >= 10) throw new Failure(429, "Too many attempts. Try again in a minute.");
    bucket.count++;
    const ok = await verify();
    if (ok && windows.get(key) === bucket) windows.delete(key);
    return ok;
  };
}
