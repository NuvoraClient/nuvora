import { ChevronDown, ChevronUp, X } from "lucide-react";
import { useEffect, useState } from "react";
import { api } from "../../packages/api/client.ts";

type Source = {
  label: string;
  metadata?: string;
  order?: string;
  addon?: number;
  disabled?: string[];
};
const path = "admin/setting-sources";
export function isSource(name: string) {
  return name === "sourceOrder" || name === "metadataProvider";
}

export function useSettingSources(active: boolean, profile?: number) {
  const [rows, show] = useState<Source[]>([]);
  const [loading, busy] = useState(false);
  const [error, warn] = useState("");
  useEffect(() => {
    if (!active) return;
    const controller = new AbortController();
    const { signal } = controller;
    show([]);
    warn("");
    busy(true);
    async function load() {
      const items = await api<Source[]>(
        path + (profile ? "?profile=" + profile : ""),
        "GET",
        undefined,
        signal,
      );
      if (signal.aborted) return;
      show(items);
      const queue = items.filter((s) => s.addon);
      async function inspect() {
        while (!signal.aborted) {
          const source = queue.shift();
          if (!source) return;
          const { addon, disabled = [] } = source;
          try {
            const info = await api<{ meta: boolean; movie: boolean; series: boolean }>(
              path + "/" + addon,
              "GET",
              undefined,
              signal,
            );
            if (signal.aborted) return;
            const metadata =
              info.meta && !disabled.includes("meta") ? "addon:server-" + addon : undefined;
            const order =
              (info.movie && !disabled.includes("movie")) ||
              (info.series && !disabled.includes("series"))
                ? "ADDON:server-" + addon
                : undefined;
            show((current) =>
              current.map((row) => (row.addon === addon ? { ...row, metadata, order } : row)),
            );
          } catch {
            if (!signal.aborted) warn("Some addons could not be checked. Saved choices are kept.");
          }
        }
      }
      await Promise.all(Array.from({ length: Math.min(4, queue.length) }, inspect));
    }
    load()
      .catch(() => {
        if (!signal.aborted) warn("Could not load providers. Reopen this setting to retry.");
      })
      .finally(() => {
        if (!signal.aborted) busy(false);
      });
    return () => {
      controller.abort();
    };
  }, [active, profile]);
  const names: Record<string, string> = { auto: "Automatic", cinemeta: "Cinemeta" };
  for (const row of rows) for (const id of [row.metadata, row.order]) if (id) names[id] = row.label;
  function label(key: string) {
    if (names[key]) return names[key];
    const id = key.match(/(?:managed:|server-|connection-|direct-|playlist-)(\d+)$/)?.[1];
    if (id) return "Unavailable provider #" + id;
    return key.startsWith("addon:") || key.startsWith("ADDON:")
      ? "Personal addon"
      : "Personal " + key.slice(0, key.indexOf(":")).toLowerCase();
  }
  return { rows, loading, error, label };
}

export function SourceSetting({
  name,
  value,
  sources,
  onChange,
}: {
  name: string;
  value: unknown;
  sources: ReturnType<typeof useSettingSources>;
  onChange?: (value: unknown) => void;
}) {
  const [draft, store] = useState(value);
  const current = onChange ? value : draft;
  const { rows, label, error, loading } = sources;
  const order = Array.isArray(current) ? (current as string[]) : [];
  const provider = typeof current === "string" ? current : "auto";
  const choices = [
    "auto",
    "cinemeta",
    ...rows.flatMap((row) => (row.metadata ? [row.metadata] : [])),
  ];
  if (!choices.includes(provider)) choices.push(provider);
  const remaining = rows.flatMap((row) =>
    row.order && !order.includes(row.order) ? [row.order] : [],
  );
  function change(next: string | string[]) {
    if (onChange) onChange(next);
    else store(next);
  }
  function move(i: number, offset: number) {
    const copy = order.slice();
    copy.splice(i + offset, 0, ...copy.splice(i, 1));
    change(copy);
  }
  return (
    <div className="source-setting">
      {name === "metadataProvider" ? (
        <label>
          Title details from
          <select value={provider} name="value" onChange={(e) => change(e.target.value)}>
            {choices.map((id) => (
              <option key={id} value={id}>
                {label(id)}
              </option>
            ))}
          </select>
        </label>
      ) : (
        <>
          <input type="hidden" name="value" value={JSON.stringify(order)} />
          <small>First available source appears first. Other sources keep their usual order.</small>
          {order.map((key, i) => (
            <div className="source-rank" key={key}>
              <span>
                {i + 1}. {label(key)}
              </span>
              <button
                type="button"
                disabled={!i}
                aria-label={"Move " + label(key) + " up"}
                onClick={() => move(i, -1)}
              >
                <ChevronUp />
              </button>
              <button
                type="button"
                disabled={i === order.length - 1}
                aria-label={"Move " + label(key) + " down"}
                onClick={() => move(i, 1)}
              >
                <ChevronDown />
              </button>
              <button
                type="button"
                aria-label={"Remove " + label(key)}
                onClick={() => change(order.filter((k) => k !== key))}
              >
                <X />
              </button>
            </div>
          ))}
          <label>
            Add a source
            <select
              value=""
              disabled={!remaining.length || order.length >= 500}
              onChange={(e) => change([...order, e.target.value])}
            >
              <option value="" disabled>
                {remaining.length
                  ? "Choose a provider"
                  : loading
                    ? "Checking providers…"
                    : "No more providers"}
              </option>
              {remaining.map((id) => (
                <option key={id} value={id}>
                  {label(id)}
                </option>
              ))}
            </select>
          </label>
        </>
      )}
      {loading && <small role="status">Checking provider support…</small>}
      {error && <small role="alert">{error}</small>}
    </div>
  );
}
