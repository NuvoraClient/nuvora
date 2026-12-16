import { useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

export function DeviceLimit({
  member,
  saved,
  playback = false,
}: {
  member: Account;
  saved: () => void;
  playback?: boolean;
}) {
  const name = playback ? "playbackLimit" : "deviceLimit";
  const label = playback ? "Playback limit" : "Device limit";
  const endpoint = playback ? "playback-limit" : "device-limit";
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  async function save(form: FormData) {
    const value = form.get(name);
    setBusy(true);
    setNotice("");
    setError("");
    try {
      const updated = await api<Account>(`users/${member.id}/${endpoint}`, "PUT", {
        [name]: value ? Number(value) : null,
      });
      saved();
      setNotice(updated[name] ? `${label} saved (${updated[name]}).` : `${label} removed.`);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <form
      className="device-limit"
      onSubmit={(event) => {
        event.preventDefault();
        void save(new FormData(event.currentTarget));
      }}
    >
      <label>
        {label}
        <input
          name={name}
          type="number"
          min="1"
          max="2147483647"
          step="1"
          placeholder="Unlimited"
          defaultValue={member[name] ?? ""}
          disabled={busy}
          onChange={() => {
            setNotice("");
            setError("");
          }}
        />
      </label>
      <button type="submit" className="primary" disabled={busy}>
        {busy ? "Saving…" : playback ? "Save playback" : "Save limit"}
      </button>
      <small>
        {playback
          ? "Each open player counts until paused or closed. Lower limits apply to new starts. Leave blank for unlimited playback."
          : "Leave blank for unlimited devices. Each sign-in counts once. Existing sessions stay active."}
      </small>
      {error && <span role="alert">{error}</span>}
      {notice && <span role="status">{notice}</span>}
    </form>
  );
}
