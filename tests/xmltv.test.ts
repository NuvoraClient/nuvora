import assert from "node:assert/strict";
import { Readable } from "node:stream";
import test from "node:test";
import { xmltv } from "../packages/iptv/xmltv.ts";

async function decode(xml: string) {
  const chunks = await Array.fromAsync(xmltv(Readable.from([Buffer.from(xml)])));
  return Buffer.concat(chunks)
    .toString()
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
}

test("managed guides accept the inert XMLTV declaration, minute times and timezone offsets", async () => {
  const [programme, end] = await decode(`<!DOCTYPE tv SYSTEM "xmltv.dtd">
    <tv><programme channel=" abc " start="202612202100 +01:00" stop="20261220210000 UTC"><title>Show</title></programme>
    <programme channel="abc" start="20261220210000" stop="20261230210000"><title>Invalid</title></programme></tv>`);
  assert.equal(programme.channel, "abc");
  assert.equal(programme.stop - programme.start, 3600);
  assert.deepEqual(end, { end: 1 });
});

test("managed guides reject arbitrary external declarations, internal subsets and truncated XML", async () => {
  for (const input of [
    '<!DOCTYPE tv SYSTEM "https://example.invalid/xmltv.dtd"><tv/>',
    '<!DOCTYPE tv [<!ENTITY x "text">]><tv/>',
    "<tv><programme>",
  ]) {
    await assert.rejects(decode(input));
  }
});
