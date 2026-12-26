// Compress the immutable Vite payload once, outside the server request path.
import { readdirSync, readFileSync, writeFileSync } from "node:fs";
import { brotliCompressSync, gzipSync } from "node:zlib";

for (const file of readdirSync("dist/web/assets")) {
  if (!/\.(js|css)$/.test(file)) continue;
  const path = "dist/web/assets/" + file;
  const data = readFileSync(path);
  writeFileSync(path + ".br", brotliCompressSync(data));
  writeFileSync(path + ".gz", gzipSync(data, { level: 9 }));
}
