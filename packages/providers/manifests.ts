import { DOMParser, type Element, XMLSerializer } from "@xmldom/xmldom";

type Rewrite = (value: string) => string;
export function hls(input: string, rewrite: Rewrite) {
  if (!input.trimStart().startsWith("#EXTM3U")) throw Error("Invalid playlist");
  return input
    .split(/\r?\n/)
    .map((line) => {
      const part = line.trim();
      if (!part) return "";
      if (!part.startsWith("#")) return rewrite(part);
      if (!part.startsWith("#EXT")) return "";
      if (/^#EXT-X-(DEFINE|CONTENT-STEERING)/.test(part)) throw Error("Unsupported playlist");
      const result = part.replace(
        /(URI=)"([^"]+)"/g,
        (_, name, link) => name + '"' + rewrite(link) + '"',
      );
      if (/URI=[^"]|https?:\/\//i.test(result.replace(/URI="[^"]+"/g, "")))
        throw Error("Unsupported URI");
      return result;
    })
    .join("\n");
}
export function dash(input: string, origin: string, rewrite: Rewrite) {
  if (/<!DOCTYPE|<!ENTITY/i.test(input)) throw Error("Invalid manifest");
  const doc = new DOMParser({
    onError: () => {
      throw Error("Invalid XML");
    },
  }).parseFromString(input, "application/xml");
  if (doc.documentElement?.localName !== "MPD") throw Error("Expected DASH");
  function visit(node: Element, parent: string, level: number) {
    if (level > 48 || node.hasAttribute("xlink:href") || node.hasAttribute("xml:base"))
      throw Error("Unsupported DASH reference");
    const children = Array.from(node.childNodes).filter(
      (child): child is Element => child.nodeType === 1,
    );
    const bases = children.filter((item) => item.localName === "BaseURL");
    const base = bases[0]?.textContent?.trim();
    const target = base ? new URL(base, parent).href : parent;
    for (const entry of bases) node.removeChild(entry);
    if (
      node.localName === "Representation" &&
      !children.some((c) => c.localName === "SegmentList" || c.localName === "SegmentTemplate") &&
      (base || !target.endsWith("/")) &&
      target !== origin
    ) {
      const item = doc.createElement("BaseURL");
      item.textContent = rewrite(target);
      node.insertBefore(item, node.firstChild);
    }
    for (const attribute of [
      "media",
      "initialization",
      "index",
      "sourceURL",
      "bitstreamSwitching",
    ]) {
      const v = node.getAttribute(attribute);
      if (v && v !== "true" && v !== "false")
        node.setAttribute(attribute, rewrite(new URL(v, target).href));
    }
    for (const item of children) {
      if (item.localName === "BaseURL") continue;
      if (
        ["Location", "PatchLocation", "UTCTiming", "ContentSteering"].includes(item.localName ?? "")
      )
        node.removeChild(item);
      else visit(item, target, level + 1);
    }
  }
  visit(doc.documentElement, origin, 0);
  return new XMLSerializer().serializeToString(doc);
}
