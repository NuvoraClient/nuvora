import { MonitorSmartphone, RefreshCw, X } from "lucide-react";
import { QRCodeCanvas } from "qrcode.react";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { displayNamePattern } from "../../core/accounts.ts";
import type { Account } from "../../core/media.ts";
import type { DeviceVersion } from "../../core/releases.ts";
import { api, message } from "../../packages/api/client.ts";
import { Remind, VersionDetails } from "./device-version.tsx";
import { isLocalDashboard } from "./server-address.ts";

interface Device extends DeviceVersion {
  id: number;
  device: string;
  name: string | null;
  started: string;
  expires: string;
  current?: boolean;
  activePlaybacks: number;
  lastPlaybackId: number | null;
}

function PairCode() {
  const [ticket, setTicket] = useState<{ code: string; deadline: number }>();
  const [seconds, setSeconds] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  useEffect(() => {
    if (!ticket) return;
    const { code } = ticket;
    const controller = new AbortController();
    const { signal } = controller;
    let deadline = ticket.deadline;
    const tick = () => {
      const remaining = Math.ceil((deadline - Date.now()) / 1000);
      if (remaining <= 0) {
        setTicket(undefined);
        setError("");
        setNotice("Code expired.");
      } else setSeconds(remaining);
    };
    tick();
    const timer = setInterval(tick, 1000);
    let next: ReturnType<typeof setTimeout>;
    async function check() {
      try {
        const { remaining } = await api<{ remaining: number }>(
          "pairing/status",
          "POST",
          { code },
          signal,
        );
        if (signal.aborted) return;
        if (!remaining) {
          setTicket(undefined);
          setError("");
          setNotice("Code no longer active. Refresh the device list to check new sign-ins.");
          return;
        }
        deadline = Math.min(deadline, Date.now() + remaining * 1000);
      } catch {
        // Only a successful check can end the display before the local deadline.
      }
      if (!signal.aborted) next = setTimeout(check, 5000);
    }
    if (!busy) next = setTimeout(check, 5000);
    return () => {
      clearTimeout(next);
      clearInterval(timer);
      controller.abort();
    };
  }, [ticket, busy]);

  async function change() {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      if (ticket) {
        const { cancelled } = await api<{ cancelled: boolean }>("pairing/cancel", "POST", {
          code: ticket.code,
        });
        setTicket(undefined);
        setNotice(
          cancelled ? "Code cancelled." : "Code no longer active. Check signed-in devices.",
        );
      } else {
        const deadline = Date.now() + 120000;
        const { code } = await api<{ code: string }>("pairing", "POST");
        setSeconds(Math.max(0, Math.ceil((deadline - Date.now()) / 1000)));
        setTicket({ code, deadline });
      }
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <p>
        {isLocalDashboard() ? (
          "Localhost only works on this computer. On Android, enter the server’s LAN address and the code. To scan the QR code, first open this page at an address both devices can reach."
        ) : (
          <>
            On Android, enter <bdi>{location.origin}</bdi> and the code. To sign in through a
            browser, scan the QR code. Keep both codes private.
          </>
        )}
      </p>
      {ticket ? (
        <div className="pair-code">
          <QRCodeCanvas
            value={`${location.origin}/#pair=${ticket.code}`}
            size={216}
            style={{ height: "auto" }}
            level="M"
            marginSize={4}
            title="Pair this account in another browser"
          />
          <output>{ticket.code}</output>
          <small>
            Single use · Expires in {Math.floor(seconds / 60)}:
            {String(seconds % 60).padStart(2, "0")}
          </small>
          <button type="button" disabled={busy} onClick={change}>
            {busy ? "Cancelling…" : "Cancel code"}
          </button>
        </div>
      ) : (
        <button type="button" className="primary" disabled={busy} onClick={change}>
          {busy ? "Creating code…" : "Pair a device"}
        </button>
      )}
      {notice && <p role="status">{notice}</p>}

      {error && <p role="alert">{error}</p>}
    </>
  );
}

function DeviceList({
  member,
  reload,
  format = (date) => date.toLocaleString(),
}: {
  format?: (date: Date) => string;
  member?: Account;
  reload: () => void;
}) {
  const path = member ? `users/${member.id}/devices` : "devices";
  const [devices, setDevices] = useState<Device[]>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState<number>();
  const [editing, setEditing] = useState<number>();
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

  async function rename(id: number, value: string) {
    setBusy(id);
    setError("");
    setNotice("");
    try {
      const { name } = await api<Pick<Device, "name">>(`devices/${id}/name`, "PUT", {
        name: value.trim() || null,
      });
      setDevices((rows) => rows?.map((row) => (row.id === id ? { ...row, name } : row)));
      setEditing(undefined);
      setNotice(name ? `Device #${id} renamed.` : `Name removed from device #${id}.`);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(undefined);
    }
  }

  async function change(d: Device, stop = false) {
    const who = member ? member.username : "your account";
    const target = d.name ? `device #${d.id} (“${d.name}”)` : `device #${d.id}`;
    const prompt = stop
      ? `Stop all playback for ${who} on ${target}? The device will stay signed in. Players stop at their next server check.`
      : `Sign out ${who} on ${target}? Any unused pairing code from this device will stop working.`;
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
          {member && <Remind devices={devices} refresh={reload} bulk />}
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
            <strong>
              Device #{d.id}
              {d.name && (
                <>
                  {" "}
                  · <bdi>{d.name}</bdi>
                </>
              )}
            </strong>
            <span>
              {d.activePlaybacks
                ? `${d.activePlaybacks} active ${d.activePlaybacks === 1 ? "player" : "players"}`
                : "No active players"}
            </span>
            {!d.client && <small>{d.device}</small>}
            <VersionDetails device={d} />
            {member && <Remind devices={[d]} refresh={reload} />}
            <span>Signed in {format(new Date(d.started))}</span>
            <span>Expires {format(new Date(d.expires))}</span>
          </div>
          {!member && editing !== d.id && (
            <button
              type="button"
              disabled={busy !== undefined}
              aria-label={`Rename device #${d.id}`}
              onClick={() => setEditing(d.id)}
            >
              Rename
            </button>
          )}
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
          {editing === d.id && (
            <form
              className="device-name"
              onSubmit={(event) => {
                event.preventDefault();
                void rename(d.id, String(new FormData(event.currentTarget).get("name")));
              }}
            >
              <label>
                Device name
                <input
                  name="name"
                  disabled={busy !== undefined}
                  maxLength={48}
                  defaultValue={d.name ?? ""}
                  placeholder="Living room TV"
                  onChange={({ currentTarget: field }) => {
                    const value = field.value.trim();
                    field.setCustomValidity(
                      !value || displayNamePattern.test(value)
                        ? ""
                        : "Start with a letter or number. Use letters, numbers, spaces or simple punctuation.",
                    );
                  }}
                />
              </label>
              <small>
                Start with a letter or number. Leave blank to clear. Your administrator can see this
                name.
              </small>
              <div className="bar">
                <button className="primary" type="submit" disabled={busy !== undefined}>
                  Save name
                </button>
                <button
                  type="button"
                  disabled={busy !== undefined}
                  onClick={() => setEditing(undefined)}
                >
                  Cancel
                </button>
              </div>
            </form>
          )}
        </div>
      ))}
    </>
  );
}

export function Devices({
  member,
  children,
  format,
}: {
  format?: (date: Date) => string;
  member?: Account;
  children?: ReactNode;
}) {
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
        {member ? "Devices" : <span className="device-label">Devices</span>}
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
          <DeviceList
            member={member}
            format={format}
            key={version}
            reload={() => setVersion((n) => n + 1)}
          />
        )}
      </dialog>
    </>
  );
}

export function PairLogin({ review }: { review: (code: string) => void }) {
  return (
    <details>
      <summary>Sign in with a pairing code</summary>
      <p>Open Devices on a signed-in device, then choose Pair a device.</p>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const code = String(new FormData(e.currentTarget).get("code")).trim();
          e.currentTarget.reset();
          review(code);
        }}
      >
        <label>
          Pairing code
          <input
            name="code"
            type="password"
            required
            autoComplete="one-time-code"
            pattern="[0-9a-fA-F]{12}"
            maxLength={12}
          />
        </label>
        <button className="primary" type="submit">
          Check code
        </button>
      </form>
    </details>
  );
}
