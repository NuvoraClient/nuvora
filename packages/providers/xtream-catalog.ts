import { randomUUID } from "node:crypto";

type Row = Record<string, unknown>;

// A portal may wrap its channel array in js.data and put the count or
// permission error after it. Validate the whole envelope before publication.
export function portalRows(source: AsyncIterable<Uint8Array>, include?: (row: Row) => boolean) {
  return splitRows(source, { marker: randomUUID(), include });
}

export function catalogRows(source: AsyncIterable<Uint8Array>) {
  return splitRows(source);
}

// Split only the outer array. JSON.parse validates each complete item, including
// nested metadata, while the consumer applies backpressure during database writes.
async function* splitRows(
  source: AsyncIterable<Uint8Array>,
  portal?: { marker: string; include?: (row: Row) => boolean },
) {
  // Opening quote plus up to four escaped UTF-16 code units in "data".
  const maxKey = 1 + 4 * 6;
  let envelope = "",
    key = "",
    token = "",
    inPage = false;
  const decoder = new TextDecoder("utf-8", { fatal: true });
  const invalid = () => new Error(portal ? "Invalid portal catalog" : "Invalid Xtream catalog");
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
    if (bytes > (portal ? 64 : 512) * 1024 * 1024) throw Error("Provider response too large");
    const text = decoder.decode(chunk, { stream: true });
    let start = 0;
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (portal && closed) {
        envelope += text.slice(i);
        if (envelope.length > maxItem) throw invalid();
        break;
      }
      if (portal && !opened) {
        if (envelope.length + i > maxItem) throw invalid();
        // Inspect only the path to the channel array. Keep other fields for
        // JSON.parse to validate at the end, including any late errors.
        if (quoted) {
          if (escaped) escaped = false;
          else if (c === "\\") escaped = true;
          else if (c === '"') {
            quoted = false;
            key = token.length <= maxKey ? JSON.parse(token + c) : "";
          }
          if (token.length <= maxKey) token += c;
        } else if (c === '"') {
          quoted = true;
          token = c;
        } else if (c === "[" || c === "{") {
          if (
            c === "[" &&
            ((depth === 1 && key === "js") || (depth === 2 && inPage && key === "data"))
          ) {
            envelope += text.slice(0, i) + JSON.stringify(portal.marker);
            opened = true;
            start = i + 1;
            depth = 0;
          } else {
            if (depth === 1) inPage = c === "{" && key === "js";
            if (++depth > 64) throw invalid();
          }
          key = "";
        } else if (c === "]" || c === "}") {
          if (--depth < 0) throw invalid();
          key = "";
        } else if (c === ",") key = "";
        continue;
      }
      if (!opened || closed) {
        if (c === " " || c === "\n" || c === "\r" || c === "\t") continue;
        if (closed || c !== "[") throw invalid();
        opened = true;
        start = i + 1;
        continue;
      }
      if (quoted) {
        // Skip string contents in native code. An odd run of backslashes
        // escapes the next character, even across a network chunk boundary.
        if (escaped) {
          escaped = false;
          continue;
        }
        const quote = text.indexOf('"', i);
        const end = quote < 0 ? text.length : quote;
        let startSlashes = end;
        while (startSlashes > i && text[startSlashes - 1] === "\\") startSlashes--;
        const odd = (end - startSlashes) % 2 === 1;
        if (quote < 0) {
          escaped = odd;
          break;
        }
        quoted = odd;
        i = quote;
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
        if (++count > (portal ? 200000 : 500000) || raw.length > maxItem) throw invalid();
        const item: unknown = JSON.parse(raw);
        if (item && typeof item === "object" && !Array.isArray(item)) {
          if (!portal?.include || portal.include(item as Row)) yield item as Row;
        } else if (portal) throw invalid();
      }
    }
    if (portal && !opened) {
      envelope += text;
      if (envelope.length > maxItem) throw invalid();
    }
    if (opened && !closed) {
      pending += text.slice(start);
      if (pending.length > maxItem) throw invalid();
    }
  }
  decoder.decode();
  if (!closed) throw invalid();
  if (portal) {
    const { js } = JSON.parse(envelope);
    if (js === portal.marker) return;
    if (js?.data !== portal.marker) throw invalid();
    if (js.error != null && !["", "0"].includes(String(js.error)))
      throw Error("Portal denied access");
    if (js.total_items != null && Number(js.total_items) !== count)
      throw Error("Incomplete portal catalog");
  }
}
