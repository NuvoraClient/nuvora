import { useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { api, message } from "../../packages/api/client.ts";

export function PasswordReset({ user, disabled }: { user: Account; disabled: boolean }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [done, setDone] = useState(false);
  return (
    <>
      <button
        type="button"
        disabled={disabled}
        onClick={() => {
          setDone(false);
          dialog.current?.showModal();
        }}
      >
        Reset password
      </button>
      {done && (
        <span role="status">Password reset for {user.username}. All devices signed out.</span>
      )}
      <dialog
        ref={dialog}
        aria-label="Reset user password"
        onCancel={(event) => {
          if (busy) event.preventDefault();
        }}
        onClose={(event) => {
          event.currentTarget.querySelector("form")?.reset();
          setError("");
        }}
      >
        <h2>Reset password for {user.username}</h2>
        <p>
          This signs the user out on every device and cancels pending pairing codes. Their library
          and preferences are preserved.
        </p>
        <form
          onSubmit={async (event) => {
            event.preventDefault();
            const fields = new FormData(event.currentTarget);
            const newPassword = String(fields.get("newPassword"));
            if (newPassword !== fields.get("repeat")) {
              setError("The new passwords do not match.");
              return;
            }
            setBusy(true);
            setError("");
            try {
              await api(`users/${user.id}/password`, "PUT", {
                adminPassword: String(fields.get("adminPassword")),
                newPassword,
              });
              dialog.current?.close();
              setDone(true);
            } catch (e) {
              setError(message(e));
            } finally {
              setBusy(false);
            }
          }}
        >
          <label>
            Your administrator password
            <input
              name="adminPassword"
              type="password"
              autoComplete="current-password"
              required
              minLength={12}
              maxLength={256}
            />
          </label>
          <label>
            New user password
            <input
              name="newPassword"
              type="password"
              autoComplete="new-password"
              required
              minLength={12}
              maxLength={256}
              placeholder="At least 12 characters"
            />
          </label>
          <label>
            Repeat new password
            <input
              name="repeat"
              type="password"
              autoComplete="new-password"
              required
              minLength={12}
              maxLength={256}
            />
          </label>
          {error && <p role="alert">{error}</p>}
          <button type="submit" className="primary" disabled={busy}>
            {busy ? "Resetting…" : "Reset and sign out devices"}
          </button>
          <button type="button" disabled={busy} onClick={() => dialog.current?.close()}>
            Cancel
          </button>
        </form>
      </dialog>
    </>
  );
}
