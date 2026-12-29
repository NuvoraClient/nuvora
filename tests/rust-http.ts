import { type IncomingMessage, request, type ServerResponse } from "node:http";
import type { Duplex } from "node:stream";
import type { Database } from "../packages/database/index.ts";
import { rustProcess } from "./rust-process.ts";

// Exercise a real server process, including authorization, transfer encodings and TLS proxying.
export async function rustHTTP(db: Database, env: Record<string, string>, cwd = process.cwd()) {
  let server = await rustProcess(cwd, env);
  let closed = false;
  const host = () => new URL(env.NUVORA_ORIGIN || server.base).host;
  const peers = new Map<string, string>();
  return {
    get pid() {
      return server.pid;
    },
    get base() {
      return server.base;
    },
    async restart() {
      await server.close();
      server = await rustProcess(cwd, env);
    },
    async inject(opts: {
      url: string;
      method?: string;
      headers?: Record<string, string | undefined>;
      payload?: object | string;
      remoteAddress?: string;
    }) {
      // Use a separate loopback peer for each synthetic device.
      const body = typeof opts.payload === "string" ? opts.payload : JSON.stringify(opts.payload);
      const address = opts.remoteAddress ?? "127.0.0.1";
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
        rawPayload: Buffer.concat(chunks),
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
          headers: { ...req.headers, host: host() },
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
    upgrade(req: IncomingMessage, client: Duplex, head: Buffer) {
      const upstream = request(server.base, {
        path: req.url,
        headers: { ...req.headers, host: host() },
      });
      upstream.on("error", () => client.destroy());
      upstream.on("response", (res) => {
        res.resume();
        client.end("HTTP/1.1 " + res.statusCode + " Rejected\r\nConnection: close\r\n\r\n");
      });
      upstream.on("upgrade", (res, socket, data) => {
        const headers = res.rawHeaders;
        let answer = "HTTP/1.1 101 Switching Protocols\r\n";
        for (let i = 0; i < headers.length; i += 2)
          answer += headers[i] + ": " + headers[i + 1] + "\r\n";
        client.write(answer + "\r\n");
        if (data.length) client.write(data);
        if (head.length) socket.write(head);
        client.on("error", () => socket.destroy());
        socket.on("error", () => client.destroy());
        client.on("close", () => socket.destroy());
        socket.on("close", () => client.destroy());
        client.pipe(socket).pipe(client);
      });
      upstream.end();
    },
    async close() {
      if (closed) return;
      closed = true;
      try {
        await server.close();
      } finally {
        await db.close();
      }
    },
  };
}
