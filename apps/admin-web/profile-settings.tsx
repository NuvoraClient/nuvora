import { LockKeyhole } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { configurable, sections } from "../../core/customization.ts";
import { portable } from "../../core/sync.ts";
import { api, message } from "../../packages/api/client.ts";
import { type Profile, type Run, settingName, single } from "./family-fields.ts";

const categories = {
  ...sections,
  General: Object.keys(portable).filter((key) => !configurable.includes(key)),
};
type Values = Record<string, unknown>;
type Settings = { values: Values; defaults: Values; locks: Values };
export function Policy({
  profile,
  run,
  report,
}: {
  profile: Profile;
  run: Run;
  report: (msg: string) => void;
}) {
  const [state, show] = useState<Settings>();
  const [key, select] = useState<keyof typeof portable>("theme");
  const [target, scope] = useState("profile");
  const [error, setError] = useState("");
  const load = useCallback(
    async () => show(await api<Settings>("admin/profiles/" + profile.id + "/settings")),
    [profile.id],
  );
  useEffect(() => {
    load().catch((e) => setError(message(e)));
  }, [load]);
  const schema = portable[key].toJSONSchema();
  const options = schema.type === "boolean" ? [true, false] : schema.enum;
  const [clear, setClear] = useState(false);
  const [enforce, setEnforce] = useState(false);
  const value = state?.values[key];
  const lock = state?.locks[key];
  const base = state?.defaults[key];
  const current = lock ?? value ?? base;
  const numeric = schema.type === "integer" || schema.type === "number";
  const structured = schema.type === "object" || schema.type === "array";
  const hint =
    key === "audio"
      ? "Language code, e.g. en"
      : key === "subtitles"
        ? "Language code, forced or off"
        : key === "language"
          ? "Language code, e.g. en-US"
          : schema.pattern?.includes("#")
            ? "#8B5CF6"
            : numeric
              ? String(schema.minimum) + " to " + schema.maximum
              : "Enter value";
  function describe(v: unknown) {
    if (typeof v === "boolean") return v ? "On" : "Off";
    if (v === "") return "Automatic";
    if (v === undefined) return "Inherited";
    return typeof v === "object" ? (
      <details>
        <summary>View JSON</summary>
        <pre>{JSON.stringify(v, null, 2)}</pre>
      </details>
    ) : (
      String(v)
    );
  }
  return (
    <section>
      <p>
        Set a preference for this profile or choose a wider default. Enforcing a value prevents
        changes by members.
      </p>
      {!state ? (
        error ? (
          <p role="alert">
            {error}
            <button type="button" onClick={() => run(load)}>
              Retry
            </button>
          </p>
        ) : (
          <p>Loading settings…</p>
        )
      ) : (
        <>
          <label>
            Setting
            <select
              aria-label="Setting"
              value={key}
              onChange={(e) => {
                scope("profile");
                setEnforce(false);
                setClear(false);
                select(e.target.value as keyof typeof portable);
                report("");
              }}
            >
              {Object.entries(categories).map(([name, keys]) => (
                <optgroup label={name} key={name}>
                  {keys.map((k) => (
                    <option key={k} value={k}>
                      {settingName(k)}
                    </option>
                  ))}
                </optgroup>
              ))}
            </select>
          </label>
          <dl className="policy-summary">
            <div>
              <dt>Saved</dt>
              <dd>{describe(value)}</dd>
            </div>
            <div>
              <dt>Default</dt>
              <dd>{describe(base)}</dd>
            </div>
            <div>
              <dt>
                {lock !== undefined ? (
                  <>
                    <LockKeyhole /> Enforced
                  </>
                ) : (
                  "In use"
                )}
              </dt>
              <dd>{describe(current ?? "App default")}</dd>
            </div>
          </dl>
          <form
            key={key}
            onSubmit={(e) => {
              e.preventDefault();
              const data = new FormData(e.currentTarget);
              const raw = single(data, "value");
              run(async () => {
                const mode = single(data, "mode");
                let value: unknown = null;
                if (!clear) {
                  try {
                    value = options || numeric || structured ? JSON.parse(raw) : raw;
                  } catch {
                    throw Error(structured ? "Enter valid JSON." : "Enter a valid value.");
                  }
                  if (!portable[key].safeParse(value).success)
                    throw Error("Check the value for " + settingName(key) + ".");
                }
                if (
                  target !== "profile" &&
                  !window.confirm(
                    "Change " +
                      settingName(key) +
                      " for " +
                      (target === "all" ? "all profiles" : "this profile group") +
                      "?",
                  )
                )
                  return;
                await api("admin/settings", "PUT", {
                  profile: target === "profile" ? profile.id : undefined,
                  group: target === "group" ? profile.group : undefined,
                  name: key,
                  mode,
                  value,
                });
                await load();
                setClear(false);
                report("Setting updated");
              });
            }}
          >
            <div className="family-grid">
              <label>
                Apply to
                <select
                  value={target}
                  onChange={(e) => {
                    scope(e.target.value);
                    setClear(false);
                    setEnforce(false);
                    report("");
                  }}
                >
                  <option value="profile">{profile.name}</option>
                  {profile.group && <option value="group">Profile group</option>}
                  <option value="all">All profiles</option>
                </select>
              </label>
              <label>
                Action
                <select
                  name="mode"
                  value={enforce ? "lock" : target === "profile" ? "value" : "default"}
                  onChange={(e) => {
                    setEnforce(e.target.value === "lock");
                    setClear(false);
                    report("");
                  }}
                >
                  <option value={target === "profile" ? "value" : "default"}>
                    {target === "profile" ? "Set preference" : "Set default"}
                  </option>
                  <option value="lock">Enforce value</option>
                </select>
              </label>
            </div>
            {!clear && (
              <label htmlFor="policy-value" key={target + String(enforce)}>
                {structured ? "Value (JSON)" : "Value"}
                {options ? (
                  <select
                    id="policy-value"
                    aria-label="Value"
                    name="value"
                    required
                    defaultValue={JSON.stringify(current) ?? ""}
                  >
                    <option value="" disabled>
                      Choose a value
                    </option>
                    {options.map((v) => (
                      <option key={String(v)} value={JSON.stringify(v)}>
                        {describe(v)}
                      </option>
                    ))}
                  </select>
                ) : structured ? (
                  <textarea
                    id="policy-value"
                    aria-label="Value"
                    name="value"
                    rows={6}
                    required
                    defaultValue={JSON.stringify(current, null, 2)}
                  />
                ) : (
                  <input
                    id="policy-value"
                    aria-label="Value"
                    name="value"
                    type={numeric ? "number" : "text"}
                    required={numeric}
                    min={schema.minimum}
                    max={schema.maximum}
                    step={schema.multipleOf}
                    placeholder={hint}
                    defaultValue={String(current ?? "")}
                  />
                )}
              </label>
            )}
            <label>
              <input type="checkbox" checked={clear} onChange={(e) => setClear(e.target.checked)} />
              {enforce
                ? "Remove this lock"
                : target === "profile"
                  ? "Clear this preference"
                  : "Clear this default"}
            </label>
            <button type="submit" className="primary">
              {clear ? "Confirm removal" : "Apply setting"}
            </button>
          </form>
        </>
      )}
    </section>
  );
}
