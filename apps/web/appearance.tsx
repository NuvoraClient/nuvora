import { Lock, Palette, X } from "lucide-react";
import { useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";

export function Appearance({ user, saved }: { user: Account; saved: (account: Account) => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const base = user.groupTheme ?? user.defaultTheme;
  const selected = user.preferredTheme;
  const label = user.groupTheme ? "Group default" : "Server default";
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
        {user.lockedTheme ? (
          <p>
            <Lock /> Theme managed by your administrator
          </p>
        ) : (
          <>
            <p>Profile theme · Default is {themeNames[base]}</p>
          </>
        )}
        <div className="choices">
          {[null, ...themes].map((theme) => (
            <button
              type="button"
              key={theme ?? "default"}
              aria-pressed={(user.lockedTheme ?? selected) === theme}
              disabled={!!user.lockedTheme || user.canEdit === false || saving}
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
              {theme ? themeNames[theme] : label}
            </button>
          ))}
        </div>
        {error && <p role="alert">{error}</p>}
      </dialog>
    </>
  );
}
