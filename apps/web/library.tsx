import {
  ChevronRight,
  Clapperboard,
  Lock,
  MonitorPlay,
  Plus,
  Radio,
  RefreshCw,
  Search,
  Star,
} from "lucide-react";
import { useEffect, useRef, useState } from "react";
import type { Account, Entry } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";
import { Player } from "../../packages/playback/player.tsx";

const tabs = [
  ["", "All"],
  ["live", "Live TV"],
  ["vod", "Movies"],
  ["episode", "Episodes"],
  ["radio", "Radio"],
  ["favorites", "Favorites"],
  ["continue", "Continue watching"],
] as const;
type Page = { items: Entry[]; next: number | null };
export function Library({ user }: { user: Account }) {
  const [kind, filter] = useState("");
  const [q, search] = useState("");
  const [selected, select] = useState<Entry>();
  const [page, setPage] = useState<Page>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const [revision, refresh] = useState(0);
  const [after, setAfter] = useState(0);
  const upload = useRef<HTMLInputElement>(null);
  const abort = useRef<AbortController | null>(null);
  // biome-ignore lint/correctness/useExhaustiveDependencies: revision explicitly reloads unchanged filters.
  useEffect(() => {
    const controller = new AbortController();
    const params = new URLSearchParams({ q, after: String(after) });
    if (kind) params.set("kind", kind);
    if (!after) setPage(undefined);
    const timer = setTimeout(
      () => {
        api<Page>(`library?${params}`, "GET", undefined, controller.signal)
          .then((result) => {
            if (!controller.signal.aborted)
              setPage((previous) =>
                after && previous
                  ? { ...result, items: [...previous.items, ...result.items] }
                  : result,
              );
          })
          .catch((e) => {
            if (!controller.signal.aborted) setError(message(e));
          });
      },
      q ? 200 : 0,
    );
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [q, kind, after, revision]);
  useEffect(() => () => abort.current?.abort(), []);
  function reload() {
    setAfter(0);
    setError("");
    refresh((n) => n + 1);
  }
  async function ingest(file: File) {
    setError("");
    setNotice("");
    setBusy(true);
    const controller = new AbortController();
    abort.current = controller;
    try {
      const result = await api<{ processed: number; skipped: number }>(
        "playlist",
        "POST",
        file,
        controller.signal,
      );
      setNotice(`${result.processed} processed · ${result.skipped} skipped`);
      search("");
      filter("");
      reload();
    } catch (e) {
      if (controller.signal.aborted) {
        setNotice("Import stopped. Completed batches were kept.");
        reload();
      } else setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function toggle(item: Entry) {
    try {
      const favorite = !item.favorite;
      await api(`media/${item.id}/favorite`, "PUT", { favorite });
      if (kind === "favorites") reload();
      else
        setPage(
          (p) =>
            p && { ...p, items: p.items.map((i) => (i.id === item.id ? { ...i, favorite } : i)) },
        );
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <main>
      <div className="bar">
        <h1>Library</h1>
        {busy ? (
          <button type="button" onClick={() => abort.current?.abort()}>
            Cancel import
          </button>
        ) : user.canImport ? (
          <>
            <input
              hidden
              ref={upload}
              type="file"
              aria-label="Playlist file"
              accept=".m3u,.m3u8,.txt"
              onChange={(e) => {
                const file = e.target.files?.[0];
                if (file) void ingest(file);
                e.target.value = "";
              }}
            />
            <button type="button" className="primary" onClick={() => upload.current?.click()}>
              <Plus />
              Import playlist
            </button>
          </>
        ) : (
          <span>
            <Lock /> Imports managed by your administrator
          </span>
        )}
      </div>
      <div className="tabs">
        {tabs.map(([value, label]) => (
          <button
            type="button"
            key={value}
            aria-pressed={kind === value}
            onClick={() => {
              filter(value);
              reload();
            }}
          >
            {label}
          </button>
        ))}
      </div>
      {error && (
        <p role="alert">
          {error}{" "}
          <button type="button" onClick={reload}>
            Retry
          </button>
        </p>
      )}
      {(busy || notice) && <p role="status">{busy ? "Importing playlist…" : notice}</p>}
      <div className="columns library">
        <section>
          <div className="search">
            <Search />
            <input
              type="search"
              maxLength={120}
              aria-label="Search library"
              placeholder="Search titles and groups"
              value={q}
              onChange={(e) => {
                search(e.target.value);
                setAfter(0);
              }}
            />
            <button type="button" aria-label="Refresh library" onClick={reload}>
              <RefreshCw />
            </button>
          </div>
          {!page && !error && <p role="status">Loading library…</p>}
          {page && !page.items.length && (
            <div className="empty">
              <h2>{q || kind ? "No matching titles" : "Your library is empty"}</h2>
              <p>
                {q || kind
                  ? "Try another search or category."
                  : user.canImport
                    ? "Import an authorized M3U file to browse live channels and movies."
                    : "Contact your administrator to enable imports."}
              </p>
            </div>
          )}
          {page?.items.map((item) => (
            <div key={item.id} className={selected?.id === item.id ? "row playing" : "row"}>
              <button type="button" className="title" onClick={() => select(item)}>
                {item.kind === "live" ? (
                  <MonitorPlay />
                ) : item.kind === "radio" ? (
                  <Radio />
                ) : (
                  <Clapperboard />
                )}
                <span>
                  <strong>{item.title}</strong>
                  <small>
                    {item.group || item.kind}
                    {item.seconds > 0 && ` · Resume at ${Math.floor(item.seconds)}s`}
                  </small>
                </span>
              </button>
              <button
                type="button"
                aria-label={item.favorite ? "Remove favorite" : "Add favorite"}
                aria-pressed={item.favorite}
                onClick={() => toggle(item)}
              >
                <Star fill={item.favorite ? "currentColor" : "none"} />
              </button>
            </div>
          ))}
          {page?.next && (
            <button type="button" onClick={() => setAfter(page.next ?? 0)}>
              Load more <ChevronRight />
            </button>
          )}
        </section>
        {selected ? (
          <Player key={selected.id} entry={selected} />
        ) : (
          <div className="idle">
            <div className="orbit" aria-hidden="true">
              <div />
            </div>
            <h2>Nuvora Player</h2>
            <span>Select a title to play</span>
          </div>
        )}
      </div>
    </main>
  );
}
