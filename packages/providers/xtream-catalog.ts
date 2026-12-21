// Split only the outer array. JSON.parse validates each complete item, including
// nested metadata, while the consumer applies backpressure during database writes.
export async function* catalogRows(source: AsyncIterable<Uint8Array>) {
  const decoder = new TextDecoder("utf-8", { fatal: true });
  const invalid = () => new Error("Invalid Xtream catalog");
  const maxItem = 4 * 1024 * 1024;
  let bytes = 0,
    count = 0,
    depth = 0;
  let quoted = false,
    escaped = false,
    opened = false,
    closed = false;
  let pending = "";
  for await (const chunk of source) {
    bytes += chunk.byteLength;
    if (bytes > 512 * 1024 * 1024) throw Error("Provider response too large");
    const text = decoder.decode(chunk, { stream: true });
    let start = 0;
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (!opened || closed) {
        if (c === " " || c === "\n" || c === "\r" || c === "\t") continue;
        if (closed || c !== "[") throw invalid();
        opened = true;
        start = i + 1;
        continue;
      }
      if (quoted) {
        if (escaped) escaped = false;
        else if (c === "\\") escaped = true;
        else if (c === '"') quoted = false;
      } else if (c === '"') quoted = true;
      else if (c === "{" || c === "[") {
        if (++depth > 64) throw invalid();
      } else if (depth && (c === "}" || c === "]")) depth--;
      else if (!depth && (c === "," || c === "]")) {
        const raw = pending + text.slice(start, i);
        pending = "";
        start = i + 1;
        closed = c === "]";
        if (closed && !count && !raw.trim()) continue;
        if (++count > 500000 || raw.length > maxItem) throw invalid();
        const item: unknown = JSON.parse(raw);
        if (item && typeof item === "object" && !Array.isArray(item))
          yield item as Record<string, unknown>;
      }
    }
    if (opened && !closed) {
      pending += text.slice(start);
      if (pending.length > maxItem) throw invalid();
    }
  }
  decoder.decode();
  if (!closed) throw invalid();
}
