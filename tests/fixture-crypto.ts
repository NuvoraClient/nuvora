import {
  argon2,
  createCipheriv,
  createDecipheriv,
  createHash,
  pbkdf2,
  randomBytes,
  timingSafeEqual,
} from "node:crypto";
import { promisify } from "node:util";

// Independent beta 4 file and credential encoders for synthetic compatibility fixtures.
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

const derive = promisify(pbkdf2);
export async function archiveKey(password: string, salt: Buffer = randomBytes(16)) {
  return { salt, key: await derive(password, salt, 600000, 32, "sha256") };
}
type Key = Awaited<ReturnType<typeof archiveKey>>;
const header = Buffer.from("Nuvora01");
export function encodeArchive(raw: string, { salt, key }: Key) {
  const nonce = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, nonce);
  cipher.setAAD(header);
  return Buffer.concat([
    header,
    salt,
    nonce,
    cipher.update(raw, "utf8"),
    cipher.final(),
    cipher.getAuthTag(),
  ]).toString("base64");
}

interface FixtureArchive {
  version: number;
  sections: string[];
  users?: Record<string, unknown>[];
  accounts: {
    username: string;
    personal: { item: Record<string, unknown> }[];
    tables: Record<string, Record<string, unknown>[]>;
    grants?: Record<string, unknown>[];
    connections?: Record<string, unknown>[];
  }[];
}
export async function decodeArchive(encoded: string, password: string): Promise<FixtureArchive> {
  const raw = Buffer.from(encoded, "base64");
  if (raw.length < 53 || !raw.subarray(0, 8).equals(header)) throw Error("Invalid fixture archive");
  const { key } = await archiveKey(password, raw.subarray(8, 24));
  const decipher = createDecipheriv("aes-256-gcm", key, raw.subarray(24, 36));
  decipher.setAAD(header);
  decipher.setAuthTag(raw.subarray(-16));
  return JSON.parse(
    Buffer.concat([decipher.update(raw.subarray(36, -16)), decipher.final()]).toString(),
  );
}
