import { useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

export function DeviceLimit({
  member,
  saved,
}: {
  member: Account;
  saved: (limit: number | null) => void;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [done, setDone] = useState(false);
  async function save(form: FormData) {
    const value = form.get("deviceLimit");
    setBusy(true);
    setDone(false);
    setError("");
    try {
      const updated = await api<Account>(`users/${member.id}/device-limit`, "PUT", {
        deviceLimit: value ? Number(value) : null,
      });
      saved(updated.deviceLimit);
      setDone(true);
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
        Device limit
        <input
          name="deviceLimit"
          type="number"
          min="1"
          max="2147483647"
          step="1"
          placeholder="Unlimited"
          defaultValue={member.deviceLimit ?? ""}
          disabled={busy}
          onChange={() => {
            setDone(false);
            setError("");
          }}
        />
      </label>
      <button type="submit" className="primary" disabled={busy}>
        {busy ? "Saving…" : "Save limit"}
      </button>
      <small>
        Leave blank for unlimited devices. Each sign-in counts once. Existing sessions stay active.
      </small>
      {error && <span role="alert">{error}</span>}
      {done && (
        <span role="status">
          {member.deviceLimit
            ? `Device limit saved (${member.deviceLimit}).`
            : "Device limit removed."}
        </span>
      )}
    </form>
  );
}
