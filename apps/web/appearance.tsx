import { Lock, Palette, X } from "lucide-react";
import { useRef, useState } from "react";
import type { Account } from "../../core/media.ts";
import { themeNames, themes } from "../../core/settings.ts";
import { api, message } from "../../packages/api/client.ts";

export function Appearance({ user, saved }: { user: Account; saved: (account: Account) => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const [device, setDevice] = useState(false);
  const base = user.groupTheme ?? user.defaultTheme;
  const inherited = device ? (user.preferredTheme ?? base) : base;
  const selected = device ? user.deviceTheme : user.preferredTheme;
  const label = device ? "Use account theme" : user.groupTheme ? "Group default" : "Server default";
  return (
    <>
      <button
        type="button"
        aria-label="Appearance"
        title="Appearance"
        onClick={() => {
          setError("");
          setDevice(!!user.deviceTheme);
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
            <fieldset className="scope" aria-label="Apply theme to">
              <button
                type="button"
                disabled={saving}
                aria-pressed={!device}
                onClick={() => setDevice(false)}
              >
                My account
              </button>
              <button
                type="button"
                disabled={saving}
                aria-pressed={device}
                onClick={() => setDevice(true)}
              >
                This device
              </button>
            </fieldset>
            <p>
              {device
                ? `The account theme is ${themeNames[inherited]}. A device choice only affects this browser profile.`
                : `The ${user.groupTheme ? "group" : "server"} default is ${themeNames[base]}.${user.deviceTheme ? ` This device will keep using ${themeNames[user.deviceTheme]}.` : ""}`}
            </p>
          </>
        )}
        <div className="choices">
          {[null, ...themes].map((theme) => (
            <button
              type="button"
              key={theme ?? "default"}
              aria-pressed={(user.lockedTheme ?? selected) === theme}
              disabled={!!user.lockedTheme || saving}
              onClick={async () => {
                setSaving(true);
                setError("");
                try {
                  saved(
                    await api<Account>(
                      device ? "settings/device/appearance" : "settings/appearance",
                      "PUT",
                      { theme },
                    ),
                  );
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
