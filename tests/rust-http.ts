import { type IncomingMessage, request, type ServerResponse } from "node:http";
import type { Database } from "../packages/database/index.ts";
import { rustProcess } from "./rust-process.ts";

// Mirror the HTTPS test fixture's internal provisioning calls over loopback.
export async function androidServer(db: Database) {
  return rustHTTP(db, { NUVORA_ORIGIN: "https://127.0.0.1" }, "192.0.2.6");
}
export async function rustHTTP(db: Database, env: Record<string, string>, peer = "127.0.0.1") {
  const server = await rustProcess(process.cwd(), env);
  const peers = new Map<string, string>();
  return {
    async inject(opts: {
      url: string;
      method?: string;
      headers?: Record<string, string | undefined>;
      payload?: object | string;
      remoteAddress?: string;
    }) {
      // Provisioning traffic uses separate fixture peers, just like Fastify injection.
      const body = typeof opts.payload === "string" ? opts.payload : JSON.stringify(opts.payload);
      const address = opts.remoteAddress ?? peer;
      if (!peers.has(address)) peers.set(address, "127.0.1." + (peers.size + 1));
      const res = await new Promise<IncomingMessage>((resolve, reject) => {
        const req = request(
          server.base + opts.url,
          {
            method: opts.method,
            localAddress: peers.get(address),
            headers: {
              ...(body !== undefined
                ? {
                    "content-type": "application/json",
                    "content-length": String(Buffer.byteLength(body)),
                  }
                : {}),
              host: "localhost:80",
              ...opts.headers,
            },
          },
          resolve,
        );
        req.on("error", reject);
        req.end(body);
      });
      const chunks: Buffer[] = [];
      for await (const chunk of res) chunks.push(chunk);
      return {
        statusCode: res.statusCode ?? 502,
        headers: res.headers,
        body: Buffer.concat(chunks).toString(),
        json: () => JSON.parse(Buffer.concat(chunks).toString()),
        cookies: (res.headers["set-cookie"] ?? []).map((c) => ({
          value: c.split(";")[0]?.split("=")[1] ?? "",
          name: c.split("=")[0] ?? "",
          maxAge: Number(c.match(/Max-Age=(\d+)/i)?.[1]),
          httpOnly: /HttpOnly/i.test(c),
          path: c.match(/Path=([^;]+)/i)?.[1],
        })),
      };
    },
    routing(req: IncomingMessage, res: ServerResponse) {
      const upstream = request(
        server.base,
        {
          method: req.method,
          path: req.url,
          headers: { ...req.headers, host: new URL(server.base).host },
        },
        (response) => {
          res.writeHead(response.statusCode ?? 502, response.headers);
          response.pipe(res);
        },
      );
      upstream.on("error", () => res.destroy());
      req.on("aborted", () => upstream.destroy());
      req.pipe(upstream);
    },
    async close() {
      try {
        await server.close();
      } finally {
        await db.close();
      }
    },
  };
}
