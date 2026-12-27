import { createHash, createPrivateKey, createPublicKey, sign, verify } from "node:crypto";
import { readFileSync } from "node:fs";
import { supported } from "../core/releases.ts";

type Entry = {
  version: string;
  build: number;
  requiredProtocol: number;
  minimumAndroidApi: number;
  notes: string;
  url: string;
  size: number;
  sha256: string;
  publishedAt: string;
};
type Catalog = { schema: 1; revision: number; releases: Entry[] };
type Envelope = { payload: string; signature: string };
function publicKey(encoded: string) {
  const key = createPublicKey({ key: Buffer.from(encoded, "base64"), format: "der", type: "spki" });
  if (key.asymmetricKeyDetails?.namedCurve !== "prime256v1")
    throw Error("Expected a P-256 public key");
  return key;
}
export function readCatalog(envelope: Envelope, encoded: string): Catalog {
  const payload = Buffer.from(envelope.payload, "base64");
  if (!verify("sha256", payload, publicKey(encoded), Buffer.from(envelope.signature, "base64")))
    throw Error("Invalid catalog signature");
  const data = JSON.parse(payload.toString());
  if (
    data.schema !== 1 ||
    !Number.isSafeInteger(data.revision) ||
    data.revision < 1 ||
    !Array.isArray(data.releases)
  )
    throw Error("Invalid catalog");
  return data;
}
export function sealCatalog(data: Catalog, secret: string, encoded: string) {
  const payload = Buffer.from(JSON.stringify(data));
  const key = createPrivateKey({
    key: Buffer.from(secret, "base64"),
    format: "der",
    type: "pkcs8",
  });
  const envelope = {
    payload: payload.toString("base64"),
    signature: sign("sha256", payload, key).toString("base64"),
  };
  readCatalog(envelope, encoded);
  const file = JSON.stringify(envelope);
  if (file.length > 1_000_000) throw Error("Catalog is too large. Review supported releases.");
  return file;
}
export function validateCandidate(
  previous: Catalog,
  version: string,
  build: number,
  protocol: number,
) {
  if (
    !/^\d+\.\d+\.\d+(-beta\.\d+)?$/.test(version) ||
    !Number.isSafeInteger(build) ||
    build <= 4 ||
    !supported(build, protocol) ||
    build > 2100000000 ||
    previous.releases.some((r) => r.build >= build || r.version === version)
  )
    throw Error("Unsupported protocol or reused Android build/version");
}

export async function updateCatalog(
  mode: string | undefined,
  env: NodeJS.ProcessEnv,
  request: typeof fetch = fetch,
  download: (path: string) => Buffer = readFileSync,
) {
  const {
    NUVORA_CATALOG_PUBLIC_KEY: encoded = "",
    CATALOG_PRIVATE_KEY: secret = "",
    GH_TOKEN: token,
    VERSION: version = "",
  } = env;
  if (mode === "init") {
    console.log(sealCatalog({ schema: 1, revision: 1, releases: [] }, secret, encoded));
    return;
  }
  if (!token || !["check", "publish"].includes(mode ?? ""))
    throw Error("Expected check or publish and a workflow token");
  const url = "https://api.github.com/repos/NuvoraClient/nuvora/contents/android.json";
  const headers = { Authorization: `Bearer ${token}`, Accept: "application/vnd.github+json" };
  const current = await request(url + "?ref=updates", {
    headers,
    redirect: "error",
    signal: AbortSignal.timeout(15000),
  });
  if (!current.ok) throw Error("Cannot read signed updates branch");
  const { sha, content } = await current.json();
  const previous = readCatalog(JSON.parse(Buffer.from(content, "base64").toString()), encoded);
  const gradle = readFileSync("apps/android/app/build.gradle.kts", "utf8");
  const build = Number(/versionCode = (\d+)/.exec(gradle)?.[1]);
  const requiredProtocol = Number(/"CONNECT_PROTOCOL", "(\d+)"/.exec(gradle)?.[1]);
  const minimumAndroidApi = Number(/minSdk = (\d+)/.exec(gradle)?.[1]);
  if (
    !Number.isInteger(minimumAndroidApi) ||
    minimumAndroidApi < 24 ||
    !gradle.includes(`versionName = "${version}"`)
  )
    throw Error("Android release metadata mismatch");
  validateCandidate(previous, version, build, requiredProtocol);
  const notes = readFileSync("docs/releases/android.md", "utf8").split("\n\n")[1]?.trim();
  if (!notes || notes.length > 2048) throw Error("Missing or oversized Android summary");
  if (mode === "check") return;
  const name = `Nuvora-${version}.apk`;
  const apk = download("downloads-android/" + name);
  if (!apk.length || apk.length > 268435456) throw Error("APK size outside updater limits");
  const release: Entry = {
    version,
    build,
    requiredProtocol,
    minimumAndroidApi,
    notes,
    publishedAt: new Date().toISOString(),
    size: apk.length,
    sha256: createHash("sha256").update(apk).digest("hex"),
    url: `https://github.com/NuvoraClient/nuvora/releases/download/android-v${version}/${name}`,
  };
  const file = sealCatalog(
    { schema: 1, revision: previous.revision + 1, releases: [...previous.releases, release] },
    secret,
    encoded,
  );
  const result = await request(url, {
    method: "PUT",
    headers: { ...headers, "Content-Type": "application/json" },
    body: JSON.stringify({
      sha,
      branch: "updates",
      message: `release: announce Android ${version}`,
      content: Buffer.from(file).toString("base64"),
    }),
    redirect: "error",
    signal: AbortSignal.timeout(30000),
  });
  if (!result.ok)
    throw Error("Catalog promotion failed. Check branch protection and concurrent edits.");
}
if (import.meta.main) await updateCatalog(process.argv[2], process.env);
