import { Lock, Plus } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

export function Profile({ user }: { user: Account }) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const upload = useRef<HTMLInputElement>(null);
  const abort = useRef<AbortController | null>(null);
  useEffect(() => () => abort.current?.abort(), []);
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
    } catch (e) {
      if (controller.signal.aborted) {
        setNotice("Import stopped. Completed batches were kept.");
      } else setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <main className="profile-tools">
      <section className="profile-identity">
        <small>Signed in as {user.username}</small>
        <h1>{user.profileName ?? user.username}</h1>
        <p>Open Devices to pair your Android app or manage signed-in devices.</p>
      </section>
      <section className="profile-import">
        <div className="bar">
          <h2>Playlist import</h2>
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
                Import M3U
              </button>
            </>
          ) : (
            <span>
              <Lock /> Imports managed by your administrator
            </span>
          )}
        </div>
        {busy && <progress aria-label="Importing playlist" />}
        {user.canImport && !busy && !notice && (
          <p>Choose an M3U file from this device to add channels and titles to this profile.</p>
        )}
        {error && <p role="alert">{error}</p>}
        {(busy || notice) && <p role="status">{busy ? "Importing playlist…" : notice}</p>}
      </section>
    </main>
  );
}
