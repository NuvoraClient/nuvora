import { type IncomingMessage, request, type ServerResponse } from "node:http";
import type { Database } from "../packages/database/index.ts";
import { rustProcess } from "./rust-process.ts";

// Mirror the HTTPS test fixture's internal provisioning calls over loopback.
export async function androidServer(db: Database) {
  const server = await rustProcess(process.cwd(), { NUVORA_ORIGIN: "https://127.0.0.1" });
  return {
    async inject(opts: {
      url: string;
      method?: string;
      headers: Record<string, string | undefined>;
      payload?: object;
      remoteAddress?: string;
    }) {
      // Provisioning traffic uses separate fixture peers, just like Fastify injection.
      const body = JSON.stringify(opts.payload);
      const res = await new Promise<IncomingMessage>((resolve, reject) => {
        const req = request(
          server.base + opts.url,
          {
            method: opts.method,
            localAddress: opts.remoteAddress === "192.0.2.7" ? "127.0.0.7" : "127.0.0.6",
            headers: { "content-type": "application/json", ...opts.headers },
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
        json: () => JSON.parse(Buffer.concat(chunks).toString()),
        cookies: (res.headers["set-cookie"] ?? []).map((c) => ({
          value: c.split(";")[0]?.split("=")[1],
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
