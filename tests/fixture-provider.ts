import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import type { ProviderJson } from "../packages/providers/transport.ts";
import { token } from "./fixture-crypto.ts";
import { disposable } from "./rust-process.ts";

// Only a separately compiled debug binary can contact this loopback fixture.
export async function providerFixture(reply: ProviderJson) {
  disposable();
  const key = token();
  const server = createServer(async (req, res) => {
    if (
      req.method !== "POST" ||
      req.url !== "/fixture" ||
      req.headers.authorization !== "Bearer " + key
    ) {
      res.writeHead(403).end();
      return;
    }
    try {
      let data = "";
      req.setEncoding("utf8");
      for await (const part of req) {
        data += part;
        assert.ok(data.length < 1024 * 1024);
      }
      const { provider, path, options } = JSON.parse(data);
      const answer = await reply(provider, path, options);
      res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(answer));
    } catch {
      res.writeHead(502).end();
    }
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const address = server.address();
  assert.ok(address && typeof address !== "string");
  return {
    env: { NUVORA_TEST_PROVIDER_PORT: String(address.port), NUVORA_TEST_PROVIDER_KEY: key },
    close: () => server.close(),
  };
}
