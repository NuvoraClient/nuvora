import { MonitorSmartphone, RefreshCw, X } from "lucide-react";
import { QRCodeCanvas } from "qrcode.react";
import { type ReactNode, useEffect, useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

interface Device {
  id: number;
  device: string;
  started: string;
  expires: string;
  current?: boolean;
  activePlaybacks: number;
  lastPlaybackId: number | null;
}

function PairCode() {
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    if (!code) return;
    const timer = setTimeout(() => setCode(""), 120000);
    return () => clearTimeout(timer);
  }, [code]);
  return (
    <>
      <p>
        {["127.0.0.1", "localhost", "[::1]"].includes(location.hostname)
          ? "This address only works on this computer. For phone pairing, open Nuvora at an HTTPS address both devices can reach."
          : "Scan with your other device’s camera or enter the code manually. Keep both private."}
      </p>
      {code ? (
        <div className="pair-code">
          <QRCodeCanvas
            value={`${location.origin}/#pair=${code}`}
            size={216}
            style={{ height: "auto" }}
            level="M"
            marginSize={4}
            title="Pair this account in another browser"
          />
          <output>{code}</output>
          <small>Valid once for two minutes.</small>
        </div>
      ) : (
        <button
          type="button"
          className="primary"
          disabled={busy}
          onClick={async () => {
            setBusy(true);
            setError("");
            try {
              setCode((await api<{ code: string }>("pairing", "POST")).code);
            } catch (e) {
              setError(message(e));
            } finally {
              setBusy(false);
            }
          }}
        >
          {busy ? "Creating code…" : "Pair a device"}
        </button>
      )}
      {error && <p role="alert">{error}</p>}
    </>
  );
}

function DeviceList({ member, reload }: { member?: Account; reload: () => void }) {
  const path = member ? `users/${member.id}/devices` : "devices";
  const [devices, setDevices] = useState<Device[]>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState<number>();
  const [notice, setNotice] = useState("");
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setError("");
    setDevices(undefined);
    api<Device[]>(path, "GET", undefined, signal)
      .then((rows) => {
        if (!signal.aborted) setDevices(rows);
      })
      .catch((e) => {
        if (!signal.aborted) setError(message(e));
      });
    return () => controller.abort();
  }, [path]);

  async function change(d: Device, stop = false) {
    const who = member ? member.username : "your account";
    const prompt = stop
      ? `Stop all playback for ${who} on device #${d.id}? The device will stay signed in. Players stop at their next server check.`
      : `Sign out ${who} on device #${d.id}? Any unused pairing code from this device will stop working.`;
    if (!confirm(prompt)) return;
    setBusy(d.id);
    setError("");
    setNotice("");
    try {
      if (stop) {
        await api(`${path}/${d.id}/stop-playback`, "POST", {
          activePlaybacks: d.activePlaybacks,
          lastPlaybackId: d.lastPlaybackId,
        });
        setDevices((rows) =>
          rows?.map((row) =>
            row.id === d.id ? { ...row, activePlaybacks: 0, lastPlaybackId: null } : row,
          ),
        );
        setNotice(`Playback slots released on device #${d.id}. The device is still signed in.`);
      } else {
        await api(`${path}/${d.id}`, "DELETE");
        setDevices((rows) => rows?.filter((row) => row.id !== d.id));
      }
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(undefined);
    }
  }

  return (
    <>
      {error && (
        <p role="alert">
          {error}{" "}
          <button type="button" onClick={reload}>
            Reload devices
          </button>
        </p>
      )}
      {notice && <p role="status">{notice}</p>}
      {devices && !error && (
        <div className="bar">
          <strong>Signed-in devices</strong>
          <button type="button" disabled={busy !== undefined} onClick={reload}>
            <RefreshCw /> Refresh
          </button>
        </div>
      )}
      {!devices && !error && <p role="status">Loading devices…</p>}
      {devices?.length === 0 && <p role="status">No active devices.</p>}
      {devices?.map((d) => (
        <div key={d.id} className="user">
          <div className="device-info">
            <strong>Device #{d.id}</strong>
            <span>
              {d.activePlaybacks
                ? `${d.activePlaybacks} active ${d.activePlaybacks === 1 ? "player" : "players"}`
                : "No active players"}
            </span>
            <small>{d.device}</small>
            <span>Signed in {new Date(d.started).toLocaleString()}</span>
            <span>Expires {new Date(d.expires).toLocaleString()}</span>
          </div>
          {busy === d.id && <small role="status">Updating…</small>}
          {d.activePlaybacks > 0 && (
            <button
              type="button"
              disabled={busy !== undefined}
              onClick={() => void change(d, true)}
            >
              Stop playback
            </button>
          )}
          {d.current ? (
            <strong>This device</strong>
          ) : (
            <button type="button" disabled={busy !== undefined} onClick={() => void change(d)}>
              Revoke
            </button>
          )}
        </div>
      ))}
    </>
  );
}

export function Devices({ member, children }: { member?: Account; children?: ReactNode }) {
  const modal = useRef<HTMLDialogElement>(null);
  const [version, setVersion] = useState(0);
  const [open, setOpen] = useState(false);
  const label = member ? `Devices for ${member.username}` : "Devices";
  const title = member ? label : "Nuvora Connect";
  return (
    <>
      <button
        aria-label={label}
        title={label}
        type="button"
        onClick={() => {
          setOpen(true);
          modal.current?.showModal();
        }}
      >
        <MonitorSmartphone />
        {member && "Devices"}
      </button>
      <dialog ref={modal} onClose={() => setOpen(false)} aria-label={title}>
        <div className="bar">
          <h2>{title}</h2>
          <button type="button" aria-label="Close" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        {open && children}
        {open && !member && <PairCode />}
        {open && (
          <DeviceList member={member} key={version} reload={() => setVersion((n) => n + 1)} />
        )}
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
