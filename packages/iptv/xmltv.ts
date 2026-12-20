import { SaxesParser } from "saxes";

function instant(value: string) {
  const m = /^(\d{4})(\d\d)(\d\d)(\d\d)(\d\d)(\d\d)\s*([+-]\d{4}|Z)?$/.exec(value);
  if (!m) return NaN;
  return (
    Date.parse(
      m[1] + "-" + m[2] + "-" + m[3] + "T" + m[4] + ":" + m[5] + ":" + m[6] + (m[7] ?? "Z"),
    ) / 1000
  );
}
export async function* xmltv(input: AsyncIterable<Uint8Array>) {
  const parser = new SaxesParser();
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let current:
    | {
        channel: string;
        start: number;
        stop: number;
        title: string;
        description: string;
        artwork?: string;
      }
    | undefined;
  let field = "",
    lines = "",
    count = 0,
    bytes = 0;
  parser.on("doctype", () => {
    throw Error("DTD disabled");
  });
  parser.on("opentag", (tag) => {
    field = tag.name;
    if (field === "icon" && current && tag.attributes.src && tag.attributes.src.length <= 2048)
      current.artwork = tag.attributes.src;
    if (field === "programme") {
      const a = tag.attributes;
      current = {
        channel: a.channel ?? "",
        start: instant(a.start ?? ""),
        stop: instant(a.stop ?? ""),
        title: "",
        description: "",
      };
    }
  });
  function text(value: string) {
    if (!current) return;
    if (field === "title") current.title = (current.title + value).slice(0, 256);
    if (field === "desc") current.description = (current.description + value).slice(0, 512);
  }
  parser.on("text", text);
  parser.on("cdata", text);
  parser.on("closetag", (tag) => {
    field = "";
    if (tag.name === "programme" && current) {
      if (current.title.trim() && current.channel && current.stop > current.start) {
        lines += JSON.stringify(current) + "\n";
        count++;
      }
      current = undefined;
    }
  });
  for await (const part of input) {
    bytes += part.byteLength;
    if (bytes > 512 * 1024 * 1024) throw Error("Guide too large");
    parser.write(decoder.decode(part, { stream: true }));
    if (lines) {
      yield Buffer.from(lines);
      lines = "";
    }
  }
  parser.write(decoder.decode()).close();
  yield Buffer.from(lines + JSON.stringify({ end: count }) + "\n");
}
