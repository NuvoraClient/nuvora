import { Bell } from "lucide-react";
import { useState } from "react";
import { canRemind, type DeviceVersion, serverVersion, supported } from "../../core/releases.ts";
import { api, message } from "../../packages/api/client.ts";

export function VersionDetails({ device }: { device: DeviceVersion }) {
  const { client, reported, reminder } = device;
  if (!client) return <small>Version not reported</small>;
  if (client.platform === "web")
    return (
      <small>
        Web {client.version} · {client.version === serverVersion ? "Current" : "Reload available"}
      </small>
    );
  const status = !supported(client.build, client.protocol)
    ? "Unsupported"
    : !client.latest
      ? "Availability unknown"
      : client.latest.build > client.build
        ? `Update available · ${client.latest.version}`
        : "Up to date";
  const issue = {
    "download-failed": "Download failed",
    "install-failed": "Installation failed",
    "check-failed": "Update check failed",
    cancelled: "Installation cancelled",
    installed: "Update installed",
    checked: "",
    unknown: "",
  }[client.result];
  return (
    <>
      <strong>
        Android {client.version} · Build {client.build}
      </strong>
      <span>
        {status}
        {reminder ? " · Reminder queued" : ""}
      </span>
      {issue && <span>{issue}</span>}
      {client.checkedAt && <small>Last check {new Date(client.checkedAt).toLocaleString()}</small>}
      {reported && <small>Reported {new Date(reported).toLocaleString()}</small>}
    </>
  );
}

export function Remind({
  devices,
  refresh,
  bulk = false,
}: {
  devices: DeviceVersion[];
  refresh: () => void;
  bulk?: boolean;
}) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState("");
  const ids = devices.filter(canRemind).map((d) => d.id);
  if (!ids.length || (bulk && ids.length < 2)) return null;
  async function send() {
    setPending(true);
    setError("");
    try {
      await api("devices/remind-update", "POST", { devices: ids });
      refresh();
    } catch (e) {
      setError(message(e));
    } finally {
      setPending(false);
    }
  }
  return (
    <div>
      <button type="button" disabled={pending} onClick={send}>
        <Bell />
        {pending ? "Queuing…" : bulk ? `Remind all (${ids.length})` : "Remind to update"}
      </button>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}
