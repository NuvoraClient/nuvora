import { Lock, Palette, X } from "lucide-react";
import { useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";

export function Appearance({ user, saved }: { user: Account; saved: (account: Account) => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  return (
    <>
      <button
        type="button"
        aria-label="Appearance"
        title="Appearance"
        onClick={() => {
          setError("");
          ref.current?.showModal();
        }}
      >
        <Palette />
      </button>
      <dialog aria-label="Appearance" ref={ref}>
        <div className="bar">
          <h2>Appearance</h2>
          <button type="button" aria-label="Close appearance" onClick={() => ref.current?.close()}>
            <X />
          </button>
        </div>
        <p>
          {user.lockedTheme ? (
            <>
              <Lock /> Theme managed by your administrator
            </>
          ) : (
            `Choose a theme for all your connected devices. The server default is ${themeNames[user.defaultTheme]}.`
          )}
        </p>
        <div className="choices">
          {[null, ...themes].map((theme) => (
            <button
              type="button"
              key={theme ?? "default"}
              aria-pressed={(user.lockedTheme ?? user.preferredTheme) === theme}
              disabled={!!user.lockedTheme || saving}
              onClick={async () => {
                setSaving(true);
                setError("");
                try {
                  saved(await api<Account>("settings/appearance", "PUT", { theme }));
                } catch (e) {
                  setError(message(e));
                } finally {
                  setSaving(false);
                }
              }}
            >
              {theme ? themeNames[theme] : "Server default"}
            </button>
          ))}
        </div>
        {error && <p role="alert">{error}</p>}
      </dialog>
    </>
  );
}
