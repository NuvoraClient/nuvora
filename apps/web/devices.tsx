import { MonitorSmartphone, X } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

interface Device {
  id: number;
  device: string;
  started: string;
  current: boolean;
}
export function Devices() {
  const modal = useRef<HTMLDialogElement>(null);
  const [devices, setDevices] = useState<Device[]>([]);
  const [code, setCode] = useState("");
  const [error, setError] = useState("");
  useEffect(() => {
    if (!code) return;
    const timer = setTimeout(() => setCode(""), 120000);
    return () => clearTimeout(timer);
  }, [code]);
  async function open() {
    setError("");
    setDevices([]);
    modal.current?.showModal();
    try {
      setDevices(await api<Device[]>("devices"));
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <>
      <button aria-label="Devices" title="Devices" type="button" onClick={open}>
        <MonitorSmartphone />
      </button>
      <dialog ref={modal} onClose={() => setCode("")} aria-label="Nuvora Connect">
        <div className="bar">
          <h2>Nuvora Connect</h2>
          <button type="button" aria-label="Close" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        <p>Enter the code on your other device to sign in to this account. Keep it private.</p>
        {code ? (
          <>
            <output>{code}</output>
            <p>Valid once for two minutes.</p>
          </>
        ) : (
          <button
            type="button"
            className="primary"
            onClick={async () => {
              try {
                setCode((await api<{ code: string }>("pairing", "POST")).code);
              } catch (e) {
                setError(message(e));
              }
            }}
          >
            Pair a device
          </button>
        )}
        {error && <p role="alert">{error}</p>}
        {!devices.length && !error && <p role="status">Loading devices…</p>}
        {devices.map((d) => (
          <div key={d.id} className="user">
            <small>{d.device}</small>
            <span>{new Date(d.started).toLocaleString()}</span>
            {d.current ? (
              <strong>This device</strong>
            ) : (
              <button
                type="button"
                onClick={async () => {
                  if (!confirm("Sign this device out?")) return;
                  try {
                    await api(`devices/${d.id}`, "DELETE");
                    setDevices((all) => all.filter((row) => row.id !== d.id));
                  } catch (e) {
                    setError(message(e));
                  }
                }}
              >
                Revoke
              </button>
            )}
          </div>
        ))}
      </dialog>
    </>
  );
}

export function PairLogin({ signIn }: { signIn: (u: Account) => void }) {
  const [error, setError] = useState("");
  return (
    <details>
      <summary>Sign in with a pairing code</summary>
      <p>Open Devices on a signed-in device, then choose Pair a device.</p>
      <form
        onSubmit={async (e) => {
          e.preventDefault();
          const code = String(new FormData(e.currentTarget).get("code")).trim();
          try {
            signIn(await api<Account>("pairing/redeem", "POST", { code }));
          } catch (e) {
            setError(message(e));
          }
        }}
      >
        <label>
          Pairing code
          <input
            name="code"
            required
            autoComplete="one-time-code"
            pattern="[0-9a-fA-F]{12}"
            maxLength={12}
          />
        </label>
        <button className="primary" type="submit">
          Connect
        </button>
        {error && <p role="alert">{error}</p>}
      </form>
    </details>
  );
}
