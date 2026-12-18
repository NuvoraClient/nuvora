import { z } from "zod";
import { identity } from "../metadata/classify.ts";

const label = z
  .string()
  .trim()
  .min(1)
  .max(256)
  .refine((s) => !/[\p{Cc}]/u.test(s));
const labels = z.array(label).max(128);
const resource = z.union([
  label,
  z.object({ name: label, types: labels.min(1), idPrefixes: labels.optional() }),
]);
export const manifest = z
  .object({
    id: label.refine((s) => /^[\w-]+(?:\.[\w-]+)+$/.test(s)),
    name: label,
    version: z
      .string()
      .max(80)
      .regex(/^\d+\.\d+\.\d+(?:[-+][\w.+-]+)?$/),
    types: labels.min(1),
    resources: z.array(resource).max(128),
    idPrefixes: labels.optional(),
    catalogs: z.array(z.object({ id: label, type: label, name: label.optional() })).max(500),
  })
  .refine((value) => value.resources.length > 0 || value.catalogs.length > 0);
export type Manifest = z.infer<typeof manifest>;

export function supports(addon: Manifest, resourceName: string, type: string, id: string) {
  if (resourceName === "catalog") {
    const declarations = addon.resources.filter(
      (r) => (typeof r === "string" ? r : r.name) === "catalog",
    );
    const allowed = declarations.length
      ? declarations.some((r) => (typeof r === "string" ? addon.types : r.types).includes(type))
      : addon.types.includes(type);
    return allowed && addon.catalogs.some((c) => c.type === type && c.id === id);
  }
  return addon.resources.some((entry) => {
    const r = typeof entry === "string" ? { name: entry, types: addon.types } : entry;
    if (r.name !== resourceName || !r.types.includes(type)) return false;

    const prefixes = typeof entry === "string" ? addon.idPrefixes : entry.idPrefixes;
    return !prefixes || prefixes.some((prefix) => id.startsWith(prefix));
  });
}

const catalog = z.object({ metas: z.array(z.unknown()).max(10000) });
const title = z.object({ id: label, type: label, name: label });
export function inspectCatalog(addon: Manifest, data: unknown) {
  const { metas } = catalog.parse(data);
  const unique = new Set<string>();
  let rejected = 0;
  let duplicates = 0;
  for (const raw of metas) {
    const item = title.safeParse(raw);
    if (!item.success || !addon.types.includes(item.data.type)) {
      rejected++;
      continue;
    }
    const key = identity(addon.id, item.data);
    if (unique.has(key)) duplicates++;
    unique.add(key);
  }
  return { accepted: unique.size, rejected, duplicates };
}
