import { History, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import { api, message } from "../../packages/api/client.ts";

interface AuditEntry {
  id: number;
  created: string;
  actor: string | null;
  target: string;
  description: string;
}

function Entries() {
  const [rows, setRows] = useState<AuditEntry[]>([]);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState("");
  const [more, setMore] = useState(false);

  const load = useCallback(async (before?: number, signal?: AbortSignal) => {
    setError("");
    setBusy(true);
    try {
      const page = await api<AuditEntry[]>(
        before ? `audit?before=${before}` : "audit",
        "GET",
        undefined,
        signal,
      );
      if (signal?.aborted) return;
      setRows((current) => (before ? [...current, ...page] : page));
      setMore(page.length === 50);
    } catch (e) {
      if (!signal?.aborted) setError(message(e));
    } finally {
      if (!signal?.aborted) setBusy(false);
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    void load(undefined, controller.signal);
    return () => controller.abort();
  }, [load]);

  return (
    <>
      {!busy && !error && !rows.length && <p>No administrative changes yet.</p>}
      <ol className="audit">
        {rows.map((event) => (
          <li key={event.id}>
            <strong>{event.description}</strong>
            <span>
              {event.actor ?? "Local recovery"} → {event.target}
            </span>
            <time dateTime={event.created}>{new Date(event.created).toLocaleString()}</time>
          </li>
        ))}
      </ol>
      {busy && <p role="status">Loading changes…</p>}
      {error && <p role="alert">{error}</p>}
      {!busy && (more || error) && (
        <button type="button" onClick={() => void load(rows.at(-1)?.id)}>
          {error ? "Retry" : "Show older changes"}
        </button>
      )}
    </>
  );
}

export function AuditLog() {
  const modal = useRef<HTMLDialogElement>(null);
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type="button"
        onClick={() => {
          setOpen(true);
          modal.current?.showModal();
        }}
      >
        <History /> Audit log
      </button>
      <dialog ref={modal} aria-label="Audit log" onClose={() => setOpen(false)}>
        <div className="bar">
          <h2>Audit log</h2>
          <button type="button" aria-label="Close audit log" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        {open && <Entries />}
      </dialog>
    </>
  );
}
