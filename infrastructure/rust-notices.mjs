// Gather notices from the exact Cargo packages used by this target.
import { execFileSync } from "node:child_process";
import { appendFileSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";

const [host, output] = process.argv.slice(2);
if (!host || !output) throw Error("Use infrastructure/rust-image.sh");
const { packages } = JSON.parse(
  execFileSync(
    "cargo",
    ["metadata", "--locked", "--offline", "--format-version", "1", "--filter-platform", host],
    { encoding: "utf8", maxBuffer: 16 * 1024 * 1024 },
  ),
);
const folder = (name) => dirname(packages.find((p) => p.name === name).manifest_path);
const read = (path) => readFileSync(path, "utf8").trim();
// COPYING from the LibreSSL 4.3.5 distribution used by Alpine 3.24.
const notices = [
  `LibreSSL libcrypto · https://www.libressl.org/\n\n${read("infrastructure/licenses/libressl.txt")}`,
];
for (const pkg of packages) {
  if (!pkg.source) continue;
  const dir = dirname(pkg.manifest_path);
  let files = readdirSync(dir, { withFileTypes: true })
    .filter((f) => f.isFile() && /^(licen[cs]e|copying|notice)(?:\b|_)/i.test(f.name))
    .map((f) => join(dir, f.name));
  // Workspace-level licenses absent from the individual .crate files.
  if (pkg.name === "crc-catalog")
    files = readdirSync(join(dir, "LICENSES")).map((name) => join(dir, "LICENSES", name));
  if (!files.length) {
    if (pkg.name === "diesel_attribute_parser" && pkg.license === "MIT OR Apache-2.0")
      files = ["LICENSE-MIT", "LICENSE-APACHE"].map((name) => join(folder("diesel"), name));
    if (/^jsonschema-(graph|regex|value)$/.test(pkg.name) && pkg.license === "MIT")
      files = [join(folder("jsonschema"), "LICENSE")];
    if (/^smb(-|$)/.test(pkg.name)) files = ["infrastructure/licenses/smb.txt"];
    if (/^binrw(_derive)?$/.test(pkg.name)) files = ["infrastructure/licenses/binrw.txt"];
    if (["uuid-simd", "vsimd"].includes(pkg.name)) files = ["infrastructure/licenses/simd.txt"];
    if (pkg.name === "modular-bitfield-impl")
      files = [join(folder("modular-bitfield"), "LICENSE-MIT")];
    if (pkg.name === "kbkdf" && pkg.license.includes("Apache-2.0"))
      files = [join(folder("modular-bitfield"), "LICENSE-APACHE")];
  }
  if (!files.length || !pkg.license) throw Error(`Missing license for ${pkg.name}`);
  notices.push(
    [`${pkg.name} ${pkg.version} · ${pkg.license}`, pkg.repository, ...files.sort().map(read)]
      .filter(Boolean)
      .join("\n\n"),
  );
}
appendFileSync(output, `\n${notices.join("\n\n-------------------\n\n")}\n`);

const components = packages
  .filter((p) => p.source)
  .map(({ name, version }) => ({
    type: "library",
    name,
    version,
    purl: `pkg:cargo/${name}@${encodeURIComponent(version)}`,
  }));
// Alpine records dynamic libcrypto and musl separately in the image.
writeFileSync(
  process.argv[4],
  JSON.stringify({ bomFormat: "CycloneDX", specVersion: "1.5", version: 1, components }),
);
