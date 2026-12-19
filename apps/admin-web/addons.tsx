import { Puzzle, X } from "lucide-react";
import { useRef, useState } from "react";
import { type AddonPolicy, type AddonRule, validOrigin } from "../../core/addons.ts";
import { api, message } from "../../packages/api/client.ts";

export function Addons() {
  const modal = useRef<HTMLDialogElement>(null);
  const [policy, setPolicy] = useState<AddonPolicy>();
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const [origin, setOrigin] = useState("");
  async function load(change?: AddonPolicy) {
    setBusy(true);
    setNotice("");
    try {
      setPolicy(await api<AddonPolicy>("addons", change ? "PUT" : "GET", change));
      if (change) setNotice("Addon policy saved.");
    } catch (e) {
      setNotice(message(e));
    } finally {
      setBusy(false);
    }
  }
  function edit(rules: AddonRule[]) {
    if (policy) setPolicy({ ...policy, rules });
    setNotice("");
  }
  return (
    <>
      <button
        type="button"
        disabled={busy}
        onClick={() => {
          setOrigin("");
          setPolicy(undefined);
          modal.current?.showModal();
          void load();
        }}
      >
        <Puzzle /> Addon policy
      </button>
      <dialog ref={modal} className="overview" aria-label="Addon policy">
        <div className="bar">
          <h2>Addon policy</h2>
          <button type="button" aria-label="Close addons" onClick={() => modal.current?.close()}>
            <X />
          </button>
        </div>
        <p>
          These rules apply to everyone. Enter only the public host address here. To share a
          configured addon with specific profiles, add its full manifest URL in Connections.
        </p>
        <p>
          Required hosts install /manifest.json on Android. Allowed hosts accept personal
          installations. Blocked hosts cannot supply addons.
        </p>
        {policy && (
          <>
            <label className="account-import">
              <input
                type="checkbox"
                checked={policy.personal}
                disabled={busy}
                onChange={() => {
                  setPolicy({ ...policy, personal: !policy.personal });
                  setNotice("");
                }}
              />{" "}
              Allow installations from unlisted hosts
            </label>
            {policy.rules.map((rule, index) => (
              <section key={rule.origin} className="account-entry">
                <strong style={{ overflowWrap: "anywhere" }}>{rule.origin}</strong>
                <div className="template-actions">
                  <select
                    aria-label={`Access for ${rule.origin}`}
                    disabled={busy}
                    value={rule.mode}
                    onChange={(event) =>
                      edit(
                        policy.rules.map((row) =>
                          row === rule
                            ? { ...row, mode: event.target.value as AddonRule["mode"] }
                            : row,
                        ),
                      )
                    }
                  >
                    <option value="allowed">Allowed</option>
                    <option value="required">Required</option>
                    <option value="blocked">Blocked</option>
                  </select>
                  {index > 0 && (
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => {
                        const rows = policy.rules.filter((row) => row !== rule);
                        rows.splice(index - 1, 0, rule);
                        edit(rows);
                      }}
                    >
                      Move up
                    </button>
                  )}
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => edit(policy.rules.filter((row) => row !== rule))}
                  >
                    Remove
                  </button>
                </div>
              </section>
            ))}
            {policy.rules.length < 12 && (
              <form
                onSubmit={(event) => {
                  event.preventDefault();
                  const value = origin.trim();
                  if (!validOrigin(value) || policy.rules.some((row) => row.origin === value)) {
                    setNotice(
                      "Use a new HTTPS origin in lowercase without credentials, path or trailing slash.",
                    );
                    return;
                  }
                  edit([...policy.rules, { origin: value, mode: "allowed" }]);
                  setOrigin("");
                }}
              >
                <label>
                  Public HTTPS origin
                  <input
                    disabled={busy}
                    placeholder="https://addons.example.org"
                    maxLength={512}
                    value={origin}
                    onChange={(event) => setOrigin(event.target.value)}
                  />
                </label>
                <button disabled={busy} type="submit">
                  Add host
                </button>
              </form>
            )}
            <p>Saving affects all connected accounts and stops active addon playback.</p>
          </>
        )}
        {busy && <p role="status">Working…</p>}
        {notice && <p role="status">{notice}</p>}
        <div className="template-actions">
          <button type="button" disabled={busy} onClick={() => void load()}>
            Reload
          </button>
          {policy && (
            <button
              type="button"
              disabled={busy || !!origin.trim()}
              onClick={() => {
                if (confirm("Apply these rules to all accounts and stop active addon playback?"))
                  void load(policy);
              }}
            >
              Save rules
            </button>
          )}
        </div>
      </dialog>
    </>
  );
}
