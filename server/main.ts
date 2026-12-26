#!/usr/bin/env node
import { mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { connect } from "../packages/database/index.ts";
import { createApp } from "./app.ts";
import { localKey } from "./security.ts";

const env = process.env;
const dir = resolve(env.NUVORA_HOME || ".nuvora");
const host = env.NUVORA_HOST || "127.0.0.1";
const port = Number(env.NUVORA_PORT || 8787);
const slowQueryMs = Number(env.NUVORA_SLOW_QUERY_MS || 250);
if (!Number.isFinite(slowQueryMs) || slowQueryMs < 0)
  throw Error("Set NUVORA_SLOW_QUERY_MS to a non-negative number");
const origin = env.NUVORA_ORIGIN;
const code = env.NUVORA_SETUP_CODE;
if (host !== "127.0.0.1" && (!origin || !code || code.length < 24))
  throw Error("Set NUVORA_ORIGIN and a strong NUVORA_SETUP_CODE before binding externally");
if (env.NUVORA_DATABASE_URL && !env.NUVORA_MEDIA_KEY)
  throw Error("Set NUVORA_MEDIA_KEY for PostgreSQL");
mkdirSync(dir, { recursive: true, mode: 0o700 });
const key = env.NUVORA_MEDIA_KEY || localKey(dir);
const db = await connect(join(dir, "database"), env.NUVORA_DATABASE_URL);
const app = await createApp(db, {
  key,
  home: dir,
  slowQueryMs,
  code,
  origin,
  secure: origin?.startsWith("https://"),
  web: fileURLToPath(
    new URL(import.meta.url.endsWith(".ts") ? "../dist/web" : "../web", import.meta.url),
  ),
});
for (const event of ["SIGTERM", "SIGINT"]) process.once(event, () => void app.close());
console.log(
  JSON.stringify({ service: "nuvora-server", address: await app.listen({ host, port }) }),
);
