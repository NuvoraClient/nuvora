import { RefreshCw, X } from "lucide-react";
import { useRef, useState } from "react";
import type { DeviceVersion } from "../../core/releases.ts";
import { api, message } from "../../packages/api/client.ts";
import { Remind, VersionDetails } from "../web/device-version.tsx";
import { dashboardTime } from "./clock.tsx";

type Device = DeviceVersion & {
  id: number;
  username: string;
  name: string | null;
  device: string;
  synced: string | null;
};
export function Synchronization() {
  const modal = useRef<HTMLDialogElement>(null);
  const [devices, setDevices] = useState<Device[]>([]);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  async function run(task: () => Promise<void>) {
    setNotice("");
    setBusy(true);
    try {
      await task();
    } catch (e) {
      setNotice(message(e));
    } finally {
      setBusy(false);
    }
  }
  async function refresh() {
    setDevices(await api<Device[]>("sync/devices"));
  }
  return (
    <>
      <button
        type="button"
        onClick={() => {
          modal.current?.showModal();
          void run(refresh);
        }}
      >
        <RefreshCw /> Synchronization
      </button>
      <dialog ref={modal} className="overview" aria-label="Synchronization">
        <div className="bar">
          <h2>Synchronization</h2>
          <button
            type="button"
            onClick={() => modal.current?.close()}
            aria-label="Close synchronization"
          >
            <X />
          </button>
        </div>
        <p>
          Last contact for signed-in devices. Manage playback preferences in Profiles → Settings.
        </p>
        {notice && <p role="alert">{notice}</p>}
        <button type="button" disabled={busy} onClick={() => void run(refresh)}>
          {busy ? "Updating…" : "Refresh devices"}
        </button>
        <Remind devices={devices} refresh={() => void run(refresh)} bulk />
        {!busy && !devices.length && <p>No connected devices</p>}
        {devices.map((d) => (
          <section className="account-entry" key={d.id}>
            <strong>
              {d.username} · {d.name || (d.client ? "Device #" + d.id : d.device)}
            </strong>
            <div className="device-info">
              <VersionDetails device={d} />
            </div>
            <Remind devices={[d]} refresh={() => void run(refresh)} />
            <p>
              {d.synced
                ? "Last contact " + dashboardTime(new Date(d.synced))
                : "Waiting for first sync"}
            </p>
          </section>
        ))}
      </dialog>
    </>
  );
}
