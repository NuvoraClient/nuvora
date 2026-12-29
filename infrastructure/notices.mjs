// Bundle runtime notices for the server and its compiled browser assets.
import { existsSync, readdirSync, readFileSync, writeFileSync } from "node:fs";

const read = (file) => readFileSync(file, "utf8").trim();
const { packages } = JSON.parse(read("package-lock.json"));
const notices = [read("apps/android/app/src/main/assets/licenses/Manrope-OFL.txt")];
for (const [dir, entry] of Object.entries(packages)) {
  if (!dir || entry.dev || (entry.optional && !existsSync(dir))) continue;
  const { name, version } = JSON.parse(read(`${dir}/package.json`));
  if (version !== entry.version) throw Error("Run npm ci before packaging");
  const files = readdirSync(dir).filter((file) => /^(licen[cs]e|copying|notice)\b/i.test(file));
  let text = files.map((file) => read(`${dir}/${file}`)).join("\n\n");
  if (!text && (name === "pg-types" || name === "pgpass")) {
    text = read(`${dir}/README.md`)
      .split(/^## license\s*$/im)[1]
      ?.trim();
  }
  if (!text && name === "abstract-logging" && entry.license === "MIT") {
    text = read("LICENSE").replace("2026 NuvoraClient", "James Sumners");
  }
  if (!text && name === "saxes" && entry.license === "ISC") {
    text = `Copyright (c) Louis-Dominique Dubeau

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.`;
  }
  if (!text) throw Error(`Missing license for ${name}`);
  notices.push(`${name} ${version} · ${entry.license}\n\n${text}`);
}
writeFileSync(
  (process.argv[2] ?? "dist/web") + "/THIRD_PARTY.txt",
  `${notices.join("\n\n-------------------\n\n")}\n`,
);
