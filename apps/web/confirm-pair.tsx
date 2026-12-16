import { useEffect, useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

export function readPairingLink() {
  if (!location.hash.startsWith("#pair=")) return;
  const code = location.hash.slice(6);
  history.replaceState(null, "", location.pathname + location.search);
  return /^[a-fA-F0-9]{12}$/.test(code) ? code : undefined;
}

export function ConfirmPair({
  code,
  finish,
}: {
  code: string;
  finish: (account?: Account) => void;
}) {
  const [username, setUsername] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    api<{ username: string }>("pairing/preview", "POST", { code }, signal)
      .then((account) => setUsername(account.username))
      .catch((e) => {
        if (!signal.aborted) setError(message(e));
      });
    return () => controller.abort();
  }, [code]);

  async function connect() {
    setBusy(true);
    setError("");
    try {
      finish(await api<Account>("pairing/redeem", "POST", { code, username }));
    } catch (e) {
      setError(message(e));
      setBusy(false);
    }
  }

  return (
    <>
      <h1>Pair this browser</h1>
      {username ? (
        <>
          <p>
            Sign in as <strong>{username}</strong> on <strong>{location.host}</strong>?
          </p>
          <p>Continue only if this is your account and you created the code on a trusted device.</p>
          <button type="button" className="primary" onClick={connect} disabled={busy}>
            {busy ? "Connecting…" : "Confirm sign-in"}
          </button>
        </>
      ) : (
        !error && <p role="status">Checking pairing code…</p>
      )}
      {error && <p role="alert">{error}</p>}
      <button type="button" disabled={busy} onClick={() => finish()}>
        Back to sign-in
      </button>
    </>
  );
}
