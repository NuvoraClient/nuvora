import { randomUUID } from "node:crypto";
import { mkdir, readdir, readFile, rename, unlink, writeFile } from "node:fs/promises";
import { join } from "node:path";
import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import type { Account } from "../core/media.ts";
import { nextRun, type Schedule, scheduleRule } from "../core/schedule.ts";
import type { Database, Query } from "../packages/database/index.ts";
import {
  type Archive,
  archiveKey,
  encryptedArchive,
  options,
  restore,
  type Selection,
  selection,
  stageArchive,
} from "./archive.ts";
import { ArchiveStage, archiveLimit } from "./archive-stage.ts";
import { describeError } from "./diagnostics.ts";
import { Failure } from "./failure.ts";
import { audit, inheritConnections, lockAssignments, release } from "./profiles.ts";
import { digest, hash, vault } from "./security.ts";
import { session } from "./sessions.ts";

const password = z.string().min(12).max(256);
const config = options.extend({ password });
const schedule = config.extend({
  schedule: scheduleRule.optional(),
  days: z.int().min(1).max(30),
  keep: z.int().min(1).max(90),
});
const upload = z.strictObject({
  password,
  file: z.string().min(64).max(archiveLimit).optional(),
  name: z.string().max(100).optional(),
  uploadId: z.uuid().optional(),
});
const apply = upload.extend({
  review: z.string().length(64),
  family: z
    .array(
      z.strictObject({
        pin: z
          .string()
          .regex(/^[0-9]{4,6}$/)
          .optional(),
        create: z.boolean().optional(),
        map: z.array(z.int().positive().nullable()).optional(),
      }),
    )
    .optional(),
  replace: z.boolean(),
  sections: selection,
});
const filename = /^(auto|manual|recovery)-\d{13}-[0-9a-f-]{36}\.nuvora$/;
const all: Selection = {
  sections: ["settings", "lists", "providers", "activity", "library"],
  secrets: true,
};
type Plan = Selection & {
  schedule?: Schedule;
  retryAfter?: number;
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
    if (!folder) throw new Failure(503, "Backup storage is unavailable");
    await mkdir(folder, { recursive: true, mode: 0o700 });
    const name = kind + "-" + Date.now() + "-" + randomUUID() + ".nuvora";
    const temp = path(randomUUID() + ".partial");
    try {
      await db.transaction((q) =>
        writeFile(temp, encryptedArchive(q, selected, key, material), { flag: "wx", mode: 0o600 }),
      );
      await rename(temp, path(name));
    } catch (error) {
      await unlink(temp).catch(() => {});
      throw error;
    }
    await db.query(
      "INSERT INTO audit(actor,action,subject) SELECT $1,'backup_created',id FROM accounts WHERE admin",
      [actor ?? null],
    );
    return name;
  }
  let running = false;
  function logBackup(error: unknown) {
    console.error(JSON.stringify({ event: "backup_failed", ...describeError(error) }));
  }
  async function due() {
    if (running) return;
    running = true;
    try {
      const p = await plan();
      if (!p || (p.retryAfter ?? 0) > Date.now()) return;
      if (
        p.last &&
        Date.now() <
          (p.schedule ? nextRun(p.schedule, p.last).getTime() : p.last + p.days * 86400000)
      )
        return;
      try {
        const bytes = Buffer.from(cipher.open(p.wrapped), "base64");
        await make("auto", p, { salt: bytes.subarray(0, 16), key: bytes.subarray(16) });
        p.last = Date.now();
        p.failed = false;
        delete p.retryAfter;
        await save("schedule.json", JSON.stringify(p));
        for (const name of (await list()).filter((n) => n.startsWith("auto-")).slice(p.keep))
          await unlink(path(name));
      } catch (error) {
        logBackup(error);
        p.failed = true;
        p.retryAfter = Date.now() + 3600000;
        await save("schedule.json", JSON.stringify(p));
      }
    } finally {
      running = false;
    }
  }
  if (folder) {
    const tick = () => void due().catch(logBackup);
    const interval = setInterval(tick, 60000);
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
            schedule: p.schedule,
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

  // Keep the original encrypted bytes private. Never derive paths from upload IDs supplied by clients.
  const uploads = new Map<string, { access: string; path: string; expires: number }>();
  async function discard(id: string) {
    const entry = uploads.get(id);
    if (!entry) return;
    await unlink(entry.path).catch((e: NodeJS.ErrnoException) => {
      if (e.code !== "ENOENT") throw e;
    });
    uploads.delete(id);
  }
  if (folder) {
    app.addHook("onReady", async () => {
      await mkdir(folder, { recursive: true, mode: 0o700 });
      for (const name of await readdir(folder))
        if (/^[0-9a-f-]{36}\.upload$/.test(name)) await unlink(path(name));
    });
    const sweep = setInterval(() => {
      for (const [id, entry] of uploads)
        if (entry.expires <= Date.now()) void discard(id).catch(() => {});
    }, 60000);
    sweep.unref();
    app.addHook("onClose", async () => {
      clearInterval(sweep);
      await Promise.all([...uploads.keys()].map(discard));
    });
  }
  app.post("/api/backups/uploads", limits, async (req) => {
    if (req.headers["content-type"]?.split(";")[0] !== "text/plain" || !req.body)
      throw new Failure(400, "Upload a .nuvora file");
    if (uploads.size >= 8) throw new Failure(429, "Too many pending uploads");
    const uploadId = randomUUID();
    const temp = path(uploadId + ".upload");
    let bytes = 0;
    async function* bounded() {
      for await (const chunk of req.body as AsyncIterable<Buffer>) {
        bytes += chunk.length;
        if (bytes > archiveLimit) throw new Failure(413, "Backup too large");
        yield chunk;
      }
      if (bytes < 64) throw new Failure(400, "Invalid backup");
    }
    const entry = { path: temp, access: session(req), expires: Infinity };
    uploads.set(uploadId, entry);
    try {
      await writeFile(temp, bounded(), { mode: 0o600, flag: "wx" });
      entry.expires = Date.now() + 15 * 60 * 1000;
      return { uploadId };
    } catch (error) {
      await discard(uploadId);
      throw error;
    }
  });
  app.delete("/api/backups/uploads/:id", async (req, reply) => {
    await current(req, true);
    const { id } = req.params as { id: string };
    if (uploads.get(id)?.access === session(req)) await discard(id);
    return reply.code(204).send();
  });
  async function source(req: FastifyRequest, { file, name, uploadId }: z.infer<typeof upload>) {
    if ([file, name, uploadId].filter((v) => v !== undefined).length !== 1)
      throw new Failure(400, "Select one backup");
    if (file) return { file };
    if (name && filename.test(name) && (await list()).includes(name)) return { path: path(name) };
    const entry = uploadId && uploads.get(uploadId);
    if (
      entry &&
      entry.access === session(req) &&
      Number.isFinite(entry.expires) &&
      entry.expires > Date.now()
    )
      return { path: entry.path };
    throw new Failure(404, "Backup unavailable. Select it again.");
  }

  async function review(
    q: Query,
    access: string,
    file: string,
    data: Archive,
    stage: ArchiveStage,
    lock = false,
  ) {
    const logins = await q<{ id: number; username: string }>(
      "SELECT id,username FROM accounts ORDER BY id" + (lock ? " FOR SHARE" : ""),
    );
    const profiles = await q<{
      identity: string;
      name: string;
      revision: number;
      id: number;
      protected: boolean;
    }>(
      "SELECT identity,lower(name) AS name,revision,id,pin IS NOT NULL AS protected FROM profiles ORDER BY id" +
        (lock ? " FOR UPDATE" : ""),
    );
    const accounts = data.accounts.map((a, i) => {
      const profile =
        profiles.find((p) => p.identity === a.identity) ??
        profiles.find((p) => p.name === a.username);
      return {
        name: a.display ?? a.username,
        target: profile?.name,
        exists: !!profile,
        protected: !!a.protected && !profile?.protected,
        records: stage.count(i, "records"),
        media: stage.count(i, "tables/media"),
        grants: a.grants ?? [],
      };
    });
    return {
      review: digest(access + file + JSON.stringify([profiles, logins])),
      sections: data.sections,
      secrets: data.secrets,
      created: data.created,
      accounts,
      logins,
    };
  }
  app.post("/api/backups/preview", limits, async (req) => {
    await current(req, true);
    const parsed = upload.safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Invalid backup");
    const stage = new ArchiveStage();
    try {
      const { data, fingerprint } = await stageArchive(
        stage,
        await source(req, parsed.data),
        parsed.data.password,
      );
      return await review(db.query, session(req), fingerprint, data, stage);
    } finally {
      stage.close();
    }
  });
  app.post("/api/backups/restore", limits, async (req) => {
    const owner = await current(req, true);
    const parsed = apply.safeParse(req.body);
    if (!parsed.success) throw new Failure(409, "Preview the backup again");
    const { password, sections, replace, uploadId } = parsed.data;
    const stage = new ArchiveStage();
    try {
      const { data, fingerprint } = await stageArchive(
        stage,
        await source(req, parsed.data),
        password,
      );
      if (!sections.every((s) => data.sections.includes(s)))
        throw new Failure(400, "Unavailable backup section");
      const preview = await review(db.query, session(req), fingerprint, data, stage);
      if (preview.review !== parsed.data.review)
        throw new Failure(409, "The family changed. Preview the backup again.");
      const choices = parsed.data.family ?? [];
      const pins = new Map<number, string>();
      for (const [i, row] of preview.accounts.entries()) {
        const choice = choices[i];
        if (!row.exists && !choice?.create)
          throw new Failure(409, "Confirm creation of missing profiles");
        if (row.protected) {
          if (!choice?.pin) throw new Failure(400, "Enter a new PIN for protected profiles");
          pins.set(i, await hash(choice.pin));
        }
      }
      const recovery = await make(
        "recovery",
        { ...all, secrets: data.secrets },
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
        await lockAssignments(q);
        if (
          (await review(q, session(req), fingerprint, data, stage, true)).review !==
          parsed.data.review
        )
          throw new Failure(409, "The family changed. Preview the backup again.");
        const used = new Set<number>();
        for (const [i, entry] of data.accounts.entries()) {
          const row = preview.accounts[i]!;
          const choice = choices[i];
          let id: number;
          if (!row.exists) {
            const [created] = await q<{ id: number }>(
              "INSERT INTO profiles(identity,name,pin) VALUES(coalesce($1::uuid,gen_random_uuid()),$2,$3) RETURNING id",
              [entry.identity ?? null, row.name, pins.get(i) ?? null],
            );
            id = created!.id;
            await inheritConnections(q, id);
            await audit(q, owner.id, "profile_created", id);
          } else {
            entry.username = row.target!;
            const [profile] = await q<{ id: number }>(
              "UPDATE profiles SET pin=coalesce($2,pin),revision=revision+1 WHERE lower(name)=$1 RETURNING id",
              [entry.username, pins.get(i) ?? null],
            );
            id = profile!.id;
            if (pins.has(i)) await release(q, id);
          }
          if (used.has(id)) throw new Failure(409, "Ambiguous target profile");
          used.add(id);
          const recipients = new Set<number>();
          for (const [index, account] of (choice?.map ?? []).entries()) {
            if (account === null) continue;
            const grant = row.grants[index];
            if (
              !sections.includes("settings") ||
              !grant ||
              recipients.has(account) ||
              !preview.logins.some((u) => u.id === account)
            )
              throw new Failure(400, "Review the login mapping");
            recipients.add(account);
            await q(
              `INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$2,$3,$4)
          ON CONFLICT(account,profile) DO UPDATE SET settings=excluded.settings,sources=excluded.sources`,
              [account, id, grant.settings, grant.sources],
            );
            await release(q, id, account);
            await audit(q, owner.id, "profile_access", id, account);
          }
        }
        await restore(q, data, sections, replace, key, stage);
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,'backup_restore',$1)", [
          owner.id,
        ]);
      });
      if (uploadId) await discard(uploadId).catch(() => {});
      return { recovery };
    } finally {
      stage.close();
    }
  });
}
