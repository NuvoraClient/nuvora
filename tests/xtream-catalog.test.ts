import assert from "node:assert/strict";
import test from "node:test";
import { catalogRows, portalRows } from "../packages/providers/xtream-catalog.ts";

async function* split(input: string) {
  for (const byte of Buffer.from(input)) yield Buffer.of(byte);
}

test("Xtream reads nested catalog rows across split UTF-8, escapes and delimiters", async () => {
  const rows = [
    { name: '🎬 \\ ",] [ }', other: { cast: ["Café", "A,B"] } },
    { stream_id: 1, title: "title\n2" },
  ];
  assert.deepEqual(
    await Array.fromAsync(catalogRows(split("\uFEFF\n" + JSON.stringify(rows) + "\r\n"))),
    rows,
  );
  assert.deepEqual(await Array.fromAsync(catalogRows(split(" [ ] "))), []);
});

test("Xtream rejects truncated, malformed, too deeply nested and oversized entries", async () => {
  for (const invalid of [
    "",
    "{}",
    "[{},]",
    "[,{}]",
    "[{}]{}",
    "[{}",
    ' [{"id":1}, {"name":"abc',
    "[".repeat(70) + "]".repeat(70),
  ])
    await assert.rejects(Array.fromAsync(catalogRows(split(invalid))));
  async function* oversized() {
    yield Buffer.from('[{"title":"');
    for (let i = 0; i < 5; i++) yield Buffer.alloc(1024 * 1024, 65);
  }
  await assert.rejects(Array.fromAsync(catalogRows(oversized())), /Invalid Xtream catalog/);
});

test("Xtream streams a catalog larger than 64 MiB with backpressure", async () => {
  const row = Buffer.from(JSON.stringify({ name: "Example", description: "x".repeat(65536) }));
  let processed = 0;
  async function* catalog() {
    yield Buffer.from("[");
    for (let i = 0; i < 1025; i++) {
      assert.equal(processed, i);
      yield row;
      yield Buffer.from(i === 1024 ? "]" : ",");
    }
  }
  for await (const item of catalogRows(catalog())) {
    assert.equal(item.name, "Example");
    processed++;
  }
  assert.equal(processed, 1025);
});

test("portal keeps filtering streamed rows while checking the final count and permissions", async () => {
  const rows = [{ id: "1", name: 'Café 💫 " ]', nested: [1, 2] }, { id: "2" }];
  for (const js of [rows, { data: rows, total_items: "2" }]) {
    const source = split(JSON.stringify({ info: { data: [{ id: "1" }] }, js }));
    assert.deepEqual(await Array.fromAsync(portalRows(source, (row) => row.id === "1")), [rows[0]]);
  }
  for (const value of [
    '{"js":{"data":[{"id":1}],"error":"denied"}}',
    '{"js":{"data":[{}],"total_items":2}}',
    '{"js":[{}]',
    '{"js":[null]}',
    '{"js":[{}],"js":[]}',
    '{"js":{"other":[]}}',
  ])
    await assert.rejects(Array.fromAsync(portalRows(split(value))));
});

test("portal consumers can process the first row before the next arrives", async () => {
  let read = false;
  async function* chunks() {
    yield Buffer.from('{"js":{"data":[{"id":1},');
    assert.ok(read);
    yield Buffer.from('{"id":2}],"total_items":2}}');
  }
  for await (const row of portalRows(chunks())) if (row.id === 1) read = true;
  assert.ok(read);
});

test("quotes after even and odd backslash runs survive every chunk boundary", async () => {
  const rows = Array.from({ length: 6 }, (_, n) => ({
    title: "a" + "\\".repeat(n) + '",]}',
    name: "\\".repeat(n),
  }));
  const body = Buffer.from(JSON.stringify(rows));
  for (let i = 1; i < body.length; i++) {
    async function* chunks() {
      yield body.subarray(0, i);
      yield body.subarray(i);
    }
    assert.deepEqual(await Array.fromAsync(catalogRows(chunks())), rows);
  }
});
