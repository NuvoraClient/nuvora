#!/usr/bin/env node
import { spawn } from "node:child_process";
import { createReadStream, existsSync, mkdirSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { parsePlaylist } from "../../packages/iptv/m3u.ts";

async function main() {
  const [path, selection] = process.argv.slice(2);
  if (!path || !existsSync(path))
    throw Error("Usage: npm run desktop -- <media or M3U file> [channel number]");
  const dir = process.env.NUVORA_HOME || join(homedir(), ".config", "nuvora");
  mkdirSync(dir, { recursive: true, mode: 0o700 });
  const db = new DatabaseSync(join(dir, "standalone.sqlite"));
  db.exec("CREATE TABLE IF NOT EXISTS recent (path TEXT PRIMARY KEY, opened INTEGER NOT NULL)");
  let source = resolve(path);
  if (/\.m3u8?$/i.test(path)) {
    let index = 0;
    let found = false;
    for await (const item of parsePlaylist(createReadStream(path))) {
      index++;
      if (!selection) console.log(index, item.kind, item.title.replace(/\p{Cc}/gu, ""));
      else if (index === Number(selection)) {
        source = item.url;
        found = true;
        break;
      }
    }
    if (!selection) {
      db.close();
      return;
    }
    if (!found) throw Error("Channel not found");
  }
  const player = spawn(
    "mpv",
    [
      "--no-config",
      "--really-quiet",
      ...(process.env.NUVORA_HEADLESS === "1" ? ["--vo=null", "--ao=null"] : []),
      `--save-position-on-quit=${selection ? "no" : "yes"}`,
      `--watch-later-directory=${join(dir, "resume")}`,
      "--",
      source,
    ],
    { stdio: "inherit" },
  );
  const exit = await new Promise<number | null>((resolve, reject) => {
    player.once("error", reject);
    player.once("exit", resolve);
  });
  if (exit !== 0) throw Error("Nuvora Player could not play the selection");
  db.prepare("INSERT OR REPLACE INTO recent VALUES(?,?)").run(resolve(path), Date.now());
  db.close();
}
main().catch((e) => {
  console.error(e.message);
  process.exitCode = 1;
});
