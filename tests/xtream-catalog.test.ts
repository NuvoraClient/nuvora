import assert from "node:assert/strict";
import test from "node:test";
import { catalogRows } from "../packages/providers/xtream-catalog.ts";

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
