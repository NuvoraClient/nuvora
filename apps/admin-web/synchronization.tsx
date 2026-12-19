import { RefreshCw, X } from "lucide-react";
import { useRef, useState } from "react";
import type { User } from "../../core/accounts.ts";
import { api, message } from "../../packages/api/client.ts";

type Device = {
  id: number;
  username: string;
  name: string | null;
  device: string;
  synced: string | null;
};
const settings = {
  autoplay: ["Autoplay next episode", "0", "5", "10", "15"],
  forward: ["Fast forward", "5", "10", "15", "20", "30", "60"],
  rewind: ["Rewind", "5", "10", "15", "20", "30", "60"],
  buffer: ["Live buffer", "AUTO", "QUICK", "STEADY"],
  size: ["Subtitle size", "AUTO", "SMALL", "NORMAL", "LARGE", "LARGER", "LARGEST"],
  style: [
    "Subtitle style",
    "AUTO",
    "OUTLINE",
    "WHITE_ON_BLACK",
    "YELLOW_ON_BLACK",
    "BLACK_ON_WHITE",
  ],
} as const;
type Locks = Record<string, string | number>;
export function Synchronization() {
  const modal = useRef<HTMLDialogElement>(null);
  const [devices, setDevices] = useState<Device[]>([]);
  const [members, setMembers] = useState<User[]>([]);
  const [member, setMember] = useState("");
  const [locks, setLocks] = useState<Locks>({});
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
    setMembers((await api<User[]>("users")).filter((user) => !user.admin));
    setMember("");
  }
  async function select(id: string) {
    setMember("");
    if (!id) return;
    setLocks((await api<{ locks: Locks }>(`users/${id}/sync`)).locks);
    setMember(id);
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
        {notice && <p role="alert">{notice}</p>}
        <button type="button" disabled={busy} onClick={() => void run(refresh)}>
          {busy ? "Updating…" : "Refresh devices"}
        </button>
        {!busy && !devices.length && <p>No connected devices</p>}
        {devices.map((d) => (
          <section className="account-entry" key={d.id}>
            <strong>
              {d.username} · {d.name || d.device}
            </strong>
            <p>
              {d.synced
                ? "Last contact " + new Date(d.synced).toLocaleString()
                : "Waiting for first sync"}
            </p>
          </section>
        ))}
        <h3>Managed playback settings</h3>
        <select
          aria-label="Member"
          disabled={busy}
          value={member}
          onChange={(e) => void run(() => select(e.target.value))}
        >
          <option value="">Choose account</option>
          {members.map((u) => (
            <option key={u.id} value={u.id}>
              {u.username}
            </option>
          ))}
        </select>
        {member &&
          Object.entries(settings).map(([name, [label, ...values]]) => (
            <label key={name} className="account-entry">
              {label}
              <select
                disabled={busy}
                value={locks[name] ?? ""}
                onChange={(e) => {
                  const choice = e.target.value;
                  void run(async () => {
                    const value = choice ? (/^\d+$/.test(choice) ? Number(choice) : choice) : null;
                    setLocks(
                      (await api<{ locks: Locks }>(`users/${member}/sync`, "PUT", { name, value }))
                        .locks,
                    );
                    setNotice("Policy saved.");
                  });
                }}
              >
                <option value="">User choice</option>
                {values.map((v) => (
                  <option value={v} key={v}>
                    {v === "0" ? "Off" : /^\d+$/.test(v) ? v + " seconds" : v.replaceAll("_", " ")}
                  </option>
                ))}
              </select>
            </label>
          ))}
      </dialog>
    </>
  );
}
