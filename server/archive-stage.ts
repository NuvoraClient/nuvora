import { createDecipheriv, createHash, type DecipherGCM } from "node:crypto";
import { open } from "node:fs/promises";
import { DatabaseSync } from "node:sqlite";
import { Writable } from "node:stream";
import { pipeline } from "node:stream/promises";
import Assembler from "stream-json/assembler.js";
import parser, { type Token } from "stream-json/parser.js";
import { Failure } from "./failure.ts";
import { token, vault } from "./security.ts";

export const archiveLimit = 128 * 1024 * 1024;
type Source = { path: string } | { file: string };
type Derive = (password: string, salt: Buffer) => Promise<{ key: Buffer }>;

// An empty SQLite filename creates a private, automatically removed database.
// Only encrypted records and numeric ID mappings can spill to temporary storage.
export class ArchiveStage {
  private db = new DatabaseSync("");
  private cipher = vault(token());
  private counts = new Map<string, number>();
  private save;
  private read;
  private lookup;
  private assign;

  constructor() {
    this.db.exec(`PRAGMA cache_size=-2048;
      CREATE TABLE batches(id INTEGER PRIMARY KEY, field TEXT, data TEXT);
      CREATE INDEX by_field ON batches(field,id);
      CREATE TABLE ids(kind TEXT, old INTEGER, new INTEGER, PRIMARY KEY(kind,old)) WITHOUT ROWID;`);
    this.save = this.db.prepare("INSERT INTO batches(field,data) VALUES(?,?)");
    this.read = this.db.prepare("SELECT data FROM batches WHERE field=? ORDER BY id");
    this.lookup = this.db.prepare("SELECT new FROM ids WHERE kind=? AND old=?");
    this.assign = this.db.prepare("INSERT OR REPLACE INTO ids VALUES(?,?,?)");
  }

  close() {
    this.db.close();
  }

  ids(kind: string) {
    return {
      get: (id: number) => this.lookup.get(kind, id)?.new as number | undefined,
      set: (id: number, value: number) => this.assign.run(kind, id, value),
    };
  }

  count(index: number, field: string) {
    return this.counts.get(index + "/" + field) ?? 0;
  }

  *batches<T>(index: number, field: string): Generator<T[]> {
    for (const { data } of this.read.iterate(index + "/" + field))
      yield JSON.parse(this.cipher.open(String(data)));
  }

  // Empty large arrays as they arrive. Keep profile headers for the family review.
  async parse(input: AsyncIterable<Buffer>) {
    const builder = new Assembler();
    let bulk: { depth: number; field: string } | undefined;
    let characters = 0;
    const flush = (rows: unknown[], field: string) => {
      if (!rows.length) return;
      characters = 0;
      this.save.run(field, this.cipher.seal(JSON.stringify(rows)));
      this.counts.set(field, (this.counts.get(field) ?? 0) + rows.length);
      rows.length = 0;
    };
    const consume = (part: Token) => {
      if (builder.depth > 128) throw Error();
      if (part.name === "keyValue" && Object.hasOwn(builder.current as object, part.value))
        throw Error();
      if (bulk && builder.depth === bulk.depth && part.name === "endArray") {
        flush(builder.current as unknown[], bulk.field);
        bulk = undefined;
      }
      if (bulk && part.name === "stringValue") characters += part.value.length;
      builder.consume(part);
      if (!bulk && part.name === "startArray" && (builder.depth === 4 || builder.depth === 5)) {
        const [root, index, key, table] = builder.path;
        if (root === "accounts" && typeof index === "number" && typeof key === "string") {
          const field =
            key === "tables" && typeof table === "string"
              ? "tables/" + table
              : table === undefined && ["records", "retained", "direct"].includes(key)
                ? key
                : null;
          if (field) bulk = { depth: builder.depth, field: index + "/" + field };
        }
      }
      // Large artwork or vault values can dominate even a short batch.
      if (
        bulk &&
        builder.depth === bulk.depth &&
        (characters >= 512 * 1024 || (builder.current as unknown[]).length >= 128)
      )
        flush(builder.current as unknown[], bulk.field);
    };
    await pipeline(
      input,
      parser.asStream({ streamValues: false }),
      new Writable({
        objectMode: true,
        write(part: Token, _encoding, done) {
          try {
            consume(part);
            done();
          } catch (error) {
            done(error as Error);
          }
        },
      }),
    );
    if (!builder.done) throw Error();
    return builder.current;
  }
}

// Authenticate before parsing. Read the same open file twice and verify both passes,
// including the exact encoded bytes used to bind the administrator's review.
export async function readArchive(
  stage: ArchiveStage,
  source: Source,
  password: string,
  derive: Derive,
) {
  const file = "path" in source ? await open(source.path, "r") : undefined;
  async function* chunks() {
    if (file) yield* file.createReadStream({ start: 0, autoClose: false });
    else if ("file" in source)
      for (let i = 0; i < source.file.length; i += 65536)
        yield Buffer.from(source.file.slice(i, i + 65536));
  }
  let key: Buffer | undefined;
  let fingerprint: string | undefined;
  async function* decrypt() {
    const hash = createHash("sha256");
    let bytes = 0;
    let carry = "";
    let padded = false;
    let tail: Buffer = Buffer.alloc(0);
    let decipher: DecipherGCM | undefined;
    for await (const chunk of chunks()) {
      bytes += chunk.length;
      if (bytes > archiveLimit) throw new Failure(413, "Backup too large");
      hash.update(chunk);
      const encoded = carry + chunk.toString("latin1").replace(/\s/g, "");
      if (padded && encoded.length) throw Error();
      const cut = encoded.length - (encoded.length % 4);
      carry = encoded.slice(cut);
      const segment = encoded.slice(0, cut);
      if (!/^[A-Za-z0-9+/]*={0,2}$/.test(segment)) throw Error();
      padded ||= segment.endsWith("=");
      const block = Buffer.concat([tail, Buffer.from(segment, "base64")]);
      let start = 0;
      if (!decipher) {
        if (block.length < 52) {
          tail = block;
          continue;
        }
        const header = block.subarray(0, 8);
        if (header.toString() !== "Nuvora01") throw Error();
        key ??= (await derive(password, block.subarray(8, 24))).key;
        decipher = createDecipheriv("aes-256-gcm", key, block.subarray(24, 36));
        decipher.setAAD(header);
        start = 36;
      }
      tail = block.subarray(-16);
      yield decipher.update(block.subarray(start, block.length - 16));
    }
    if (!decipher || carry.length) throw Error();
    decipher.setAuthTag(tail);
    decipher.final();
    const digest = hash.digest("hex");
    if (fingerprint && fingerprint !== digest) throw Error();
    fingerprint = digest;
  }
  try {
    for await (const _ of decrypt()) {
      /* discard unauthenticated output */
    }
    const data = await stage.parse(decrypt());
    return { data, fingerprint: fingerprint! };
  } finally {
    await file?.close();
  }
}
