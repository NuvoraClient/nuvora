import { useState } from "react";
import { message } from "../../packages/api/client.ts";
export function Credentials({
  action,
  code = false,
  children,
  submit,
}: {
  action: string;
  code?: boolean;
  children?: React.ReactNode;
  submit: (
    fields: { username: string; password: string; code?: string },
    form: FormData,
  ) => Promise<void>;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  return (
    <form
      onSubmit={async (e) => {
        e.preventDefault();
        const form = e.currentTarget;
        const fields = new FormData(form);
        setError("");
        setBusy(true);
        try {
          await submit(
            {
              username: String(fields.get("username")),
              password: String(fields.get("password")),
              ...(code ? { code: String(fields.get("code")) } : {}),
            },
            fields,
          );
          form.reset();
        } catch (e) {
          setError(message(e));
        } finally {
          setBusy(false);
        }
      }}
    >
      {location.protocol === "http:" &&
        !["127.0.0.1", "localhost", "[::1]"].includes(location.hostname) && (
          <p role="alert">
            Unencrypted HTTP. Only sign in on a trusted network. Passwords and session tokens can be
            intercepted.
          </p>
        )}
      <label>
        Username
        <input
          name="username"
          required
          autoComplete="username"
          pattern="[a-zA-Z0-9_.\-]{3,48}"
          title="3–48 letters, numbers, dots, underscores or hyphens"
        />
      </label>
      <label>
        Password
        <input
          name="password"
          type="password"
          autoComplete={action === "Sign in" ? "current-password" : "new-password"}
          required
          minLength={12}
          maxLength={256}
          placeholder="At least 12 characters"
        />
      </label>
      {code && (
        <label>
          Setup code
          <input name="code" type="password" required />
        </label>
      )}
      {children}
      <button type="submit" className="primary" disabled={busy}>
        {busy ? "Please wait…" : action}
      </button>
      {error && <p role="alert">{error}</p>}
    </form>
  );
}
