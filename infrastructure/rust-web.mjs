import { readFileSync } from "node:fs";
import { build } from "vite";

// Keep beta 4 assets available for rollback and paired comparisons.
const version = readFileSync("Cargo.toml", "utf8").match(/^version = "([0-9a-z.-]+)"$/m)?.[1];
if (!version) throw Error("Missing Cargo workspace version");
await build({
  root: "apps/web",
  build: { outDir: "../../dist/rust-web", emptyOutDir: true },
  plugins: [
    {
      name: "candidate-version",
      enforce: "pre",
      transform(code, id) {
        if (!id.endsWith("/core/releases.ts")) return;
        const declaration = /export const serverVersion = "[^"]+";/;
        if (!declaration.test(code)) throw Error("Missing Dashboard version");
        return code.replace(
          declaration,
          "export const serverVersion = " + JSON.stringify(version) + ";",
        );
      },
    },
  ],
});
