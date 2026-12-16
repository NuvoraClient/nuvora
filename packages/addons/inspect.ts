import { createReadStream } from "node:fs";
import { inspectCatalog, manifest } from "./manifest.ts";

async function read(path: string) {
  const parts: Buffer[] = [];
  let size = 0;
  for await (const part of createReadStream(path)) {
    size += part.length;
    if (size > 2 ** 20) throw Error("Oversized input");
    parts.push(part);
  }
  return JSON.parse(Buffer.concat(parts).toString("utf8"));
}
try {
  const [path, catalog] = process.argv.slice(2);
  if (!path) throw Error("Missing file");
  const addon = manifest.parse(await read(path));
  console.log(
    JSON.stringify(
      {
        id: addon.id,
        version: addon.version,
        resources: addon.resources.map((r) => (typeof r === "string" ? r : r.name)),
        catalogs: addon.catalogs.length,
        ...(catalog ? { items: inspectCatalog(addon, await read(catalog)) } : {}),
      },
      null,
      2,
    ),
  );
} catch {
  console.error("Supply a supported manifest.json and optional catalog.json, each up to 1 MiB.");
  process.exitCode = 1;
}
