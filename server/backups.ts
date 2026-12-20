import { randomUUID } from "node:crypto";
import { mkdir, readdir, readFile, rename, unlink, writeFile } from "node:fs/promises";
import { join } from "node:path";
import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import type { Account } from "../core/media.ts";
import type { Database } from "../packages/database/index.ts";
import {
  archiveKey,
  collect,
  decodeArchive,
  encodeArchive,
  options,
  restore,
  type Selection,
  selection,
} from "./archive.ts";
import { Failure } from "./failure.ts";
import { digest, vault } from "./security.ts";
import { session } from "./sessions.ts";

const password = z.string().min(12).max(256);
const config = options.extend({ password });
const schedule = config.extend({ days: z.int().min(1).max(30), keep: z.int().min(1).max(90) });
const upload = z.strictObject({
  password,
  file: z
    .string()
    .min(64)
    .max(128 * 1024 * 1024),
});
const apply = upload.extend({
  review: z.string().length(64),
  replace: z.boolean(),
  sections: selection,
});
const filename = /^(auto|manual|recovery)-\d{13}-[0-9a-f-]{36}\.nuvora$/;
const all: Selection = {
  sections: ["settings", "lists", "providers", "activity", "library"],
  secrets: true,
};
type Plan = Selection & {
  days: number;
  keep: number;
  wrapped: string;
  last: number;
  failed: boolean;
};

export function registerBackups(
  app: FastifyInstance,
  db: Database,
  current: (r: FastifyRequest, admin?: boolean) => Promise<Account>,
  key: string,
  home?: string,
) {
  const folder = home ? join(home, "backups") : null;
  const cipher = vault(key);
  function path(name: string) {
    if (!folder) throw new Failure(503, "Backup storage is unavailable");
    return join(folder, name);
  }
  async function list() {
    if (!folder) return [];
    await mkdir(folder, { recursive: true, mode: 0o700 });
    return (await readdir(folder))
      .filter((f) => filename.test(f))
      .sort((a, b) => Number(b.split("-")[1]) - Number(a.split("-")[1]));
  }
  async function save(name: string, content: string) {
    if (!folder) throw new Failure(503, "Backup storage is unavailable");
    await mkdir(folder, { recursive: true, mode: 0o700 });
    const temp = path(randomUUID() + ".partial");
    await writeFile(temp, content, { mode: 0o600, flag: "wx" });
    await rename(temp, path(name));
  }
  async function plan(): Promise<Plan | null> {
    if (!folder) return null;
    try {
      return JSON.parse(await readFile(path("schedule.json"), "utf8"));
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code === "ENOENT") return null;
      throw e;
    }
  }
  async function make(
    kind: "manual" | "auto" | "recovery",
    config: Selection,
    material: Awaited<ReturnType<typeof archiveKey>>,
    actor?: number,
  ) {
    const selected = options.parse({
      sections: config.sections,
      secrets: config.secrets,
      username: config.username,
    });
    const raw = await db.transaction((q) => collect(q, selected, key));
    const content = encodeArchive(JSON.stringify(raw), material);
    if (content.length > 128 * 1024 * 1024)
      throw new Failure(413, "Choose fewer backup sections or one member");
    const name = kind + "-" + Date.now() + "-" + randomUUID() + ".nuvora";
    await save(name, content);
    await db.query(
      "INSERT INTO audit(actor,action,subject) SELECT $1,'backup_created',id FROM accounts WHERE admin",
      [actor ?? null],
    );
    return name;
  }
  let running = false;
  async function due() {
    if (running) return;
    running = true;
    try {
      const p = await plan();
      if (!p || Date.now() - p.last < p.days * 86400000) return;
      try {
        const bytes = Buffer.from(cipher.open(p.wrapped), "base64");
        await make("auto", p, { salt: bytes.subarray(0, 16), key: bytes.subarray(16) });
        p.last = Date.now();
        p.failed = false;
        await save("schedule.json", JSON.stringify(p));
        for (const name of (await list()).filter((n) => n.startsWith("auto-")).slice(p.keep))
          await unlink(path(name));
      } catch {
        p.failed = true;
        await save("schedule.json", JSON.stringify(p));
      }
    } finally {
      running = false;
    }
  }
  if (folder) {
    const tick = () =>
      void due().catch(() => console.error(JSON.stringify({ event: "backup_failed" })));
    const interval = setInterval(tick, 3600000);
    interval.unref();
    app.addHook("onReady", async () => tick());
    app.addHook("onClose", async () => {
      clearInterval(interval);
    });
  }
  app.get("/api/backups", async (req) => {
    await current(req, true);
    const p = await plan();
    return {
      files: await list(),
      schedule: p
        ? {
            last: p.last,
            days: p.days,
            keep: p.keep,
            failed: p.failed,
            sections: p.sections,
            secrets: p.secrets,
          }
        : null,
    };
  });
  app.put("/api/backups/schedule", async (req) => {
    const owner = await current(req, true);
    if (running) throw new Failure(409, "Automatic backup in progress");
    if (z.strictObject({ enabled: z.literal(false) }).safeParse(req.body).success)
      await save("schedule.json", "null");
    else {
      const parsed = schedule.safeParse(req.body);
      if (!parsed.success || parsed.data.username)
        throw new Failure(400, "Check backup schedule and password");
      const { password, ...p } = parsed.data;
      const material = await archiveKey(password);
      const wrapped = cipher.seal(Buffer.concat([material.salt, material.key]).toString("base64"));
      await save("schedule.json", JSON.stringify({ ...p, last: 0, failed: false, wrapped }));
      await due();
    }
    await db.query("INSERT INTO audit(actor,action,subject) VALUES($1,'backup_schedule',$1)", [
      owner.id,
    ]);
    return { saved: true };
  });
  app.post("/api/backups", async (req) => {
    const owner = await current(req, true);
    const parsed = config.safeParse(req.body);
    if (!parsed.success)
      throw new Failure(400, "Select backup contents and a passphrase of at least 12 characters");
    return {
      name: await make("manual", parsed.data, await archiveKey(parsed.data.password), owner.id),
    };
  });
  app.delete("/api/backups/:name", async (req) => {
    const owner = await current(req, true);
    const { name } = req.params as { name: string };
    if (!filename.test(name)) throw new Failure(404, "Unknown backup");
    if (running) throw new Failure(409, "Automatic backup in progress");
    try {
      await unlink(path(name));
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === "ENOENT")
        throw new Failure(404, "Unknown backup");
      throw error;
    }
    await db.query("INSERT INTO audit(actor,action,subject) VALUES($1,'backup_removed',$1)", [
      owner.id,
    ]);
    return { removed: true };
  });
  app.get("/api/backups/:name", async (req) => {
    await current(req, true);
    const { name } = req.params as { name: string };
    if (!filename.test(name) || !(await list()).includes(name))
      throw new Failure(404, "Unknown backup");
    return { file: await readFile(path(name), "utf8") };
  });
  const limits = {
    onRequest: async (req: FastifyRequest) => {
      await current(req, true);
    },
    bodyLimit: 129 * 1024 * 1024,
  };
  app.post("/api/backups/preview", limits, async (req) => {
    await current(req, true);
    const parsed = upload.safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Invalid backup");
    const data = await decodeArchive(parsed.data.file, parsed.data.password);
    const existing = new Set(
      (await db.query<{ username: string }>("SELECT lower(name) AS username FROM profiles")).map(
        (row) => row.username,
      ),
    );
    return {
      review: digest(session(req) + parsed.data.file),
      sections: data.sections,
      secrets: data.secrets,
      created: data.created,
      accounts: data.accounts.map((a) => ({
        name: a.username,
        exists: existing.has(a.username),
        records: a.records.length,
        media: a.tables.media?.length ?? 0,
      })),
    };
  });
  app.post("/api/backups/restore", limits, async (req) => {
    const owner = await current(req, true);
    const parsed = apply.safeParse(req.body);
    if (!parsed.success || parsed.data.review !== digest(session(req) + parsed.data.file))
      throw new Failure(409, "Preview the backup again");
    const { password, file, sections, replace } = parsed.data;
    const data = await decodeArchive(file, password);
    if (!sections.every((s) => data.sections.includes(s)))
      throw new Failure(400, "Unavailable backup section");
    const recovery = await make(
      "recovery",
      { ...all, username: data.username, secrets: data.secrets },
      await archiveKey(password),
      owner.id,
    );
    await db.transaction(async (q) => {
      if (
        !(
          await q(
            "SELECT 1 FROM accounts JOIN sessions ON account=accounts.id WHERE accounts.id=$1 AND admin AND digest=$2 AND access_expires>now() FOR UPDATE",
            [owner.id, session(req)],
          )
        ).length
      )
        throw new Failure(403, "Administrator access required");
      await restore(q, data, sections, replace, key);
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,'backup_restore',$1)", [owner.id]);
    });
    return { recovery };
  });
}
