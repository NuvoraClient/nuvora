import { Check, ChevronDown, CodeXml, Plus, Trash2 } from "lucide-react";
import { useRef, useState } from "react";
import { jobTime, localZone } from "../../core/clock.ts";
import { cronError, cronFields, cronParts } from "../../core/cron.ts";
import {
  choices,
  describeCron,
  expressions,
  fieldLabel,
  selected,
  spanPart,
  valueName,
} from "../../core/cron-builder.ts";
import { nextRun, type Schedule } from "../../core/schedule.ts";
import { usesAmPm } from "./clock.tsx";

export function readSchedule(data: FormData, name: string): Schedule | null {
  const value = data.get(name);
  return value ? JSON.parse(String(value)) : null;
}

function intervalLabel(minutes: number) {
  const unit = minutes % 1440 === 0 ? 1440 : minutes % 60 === 0 ? 60 : 1;
  const n = minutes / unit;
  return (
    "Every " +
    n +
    " " +
    (unit === 1440 ? "day" : unit === 60 ? "hour" : "minute") +
    (n === 1 ? "" : "s")
  );
}
export function scheduleLabel(plan: Schedule) {
  if ("intervalMinutes" in plan) return intervalLabel(plan.intervalMinutes);
  return (
    expressions(plan)
      .map((rule) => describeCron(rule, usesAmPm()))
      .join(" · ") +
    " · " +
    plan.zone
  );
}

function preview(plan: Schedule) {
  const zone = "zone" in plan ? plan.zone : localZone();
  const now = new Date();
  let from = now.getTime();
  const dates = Array.from({ length: 3 }, () => {
    const date = nextRun(plan, from);
    from = date.getTime();
    return { instant: from, label: jobTime(date, usesAmPm(), now, zone) };
  });
  return (
    <small className="cron-preview" aria-live="polite">
      Next runs
      {dates.map(({ instant, label }) => (
        <span key={instant}>{label}</span>
      ))}
    </small>
  );
}

type FieldProps = {
  index: number;
  part: string;
  change: (value: string) => void;
  close: () => void;
};
function Field({ index, part, change, close }: FieldProps) {
  const values = choices(index);
  const first = values[0]!,
    last = values.at(-1)!;
  const existing = selected(index, part);
  const [kind, setKind] = useState(
    part === "*"
      ? "any"
      : part.includes(",")
        ? "several"
        : part.includes("/") || part.includes("-")
          ? "span"
          : "one",
  );
  const [start, setStart] = useState(existing.length > 1 ? existing[0]! : first);
  const endPart = part.split("/")[0]!.split("-")[1];
  const [end, setEnd] = useState(
    endPart && !part.includes(",") ? Math.max(start, selected(index, endPart)[0]!) : last,
  );
  const [step, setStep] = useState(Math.min(values.length, Number(part.split("/")[1]) || 1));
  const name = (n: number) => valueName(index, n, usesAmPm());
  const options = (numbers: number[]) =>
    numbers.map((n) => (
      <option key={n} value={n}>
        {name(n)}
      </option>
    ));
  const choose = (next: string) => {
    setKind(next);
    if (next === "any") change("*");
    if (next === "one") change(String(existing[0]));
    if (next === "several" && part !== "*") change(existing.join(","));
    if (next === "span") change(spanPart(index, start, end, step));
  };
  function toggle(n: number) {
    const picks =
      part === "*"
        ? [n]
        : values.filter((v) => (v === n ? !existing.includes(v) : existing.includes(v)));
    if (picks.length) change(picks.join(","));
  }
  return (
    <div className="cron-panel">
      <div className="cron-actions">
        {Object.entries({
          any: "Any",
          one: "One value",
          several: "Pick several",
          span: "Range or step",
        }).map(([key, text]) => (
          <button type="button" key={key} aria-pressed={kind === key} onClick={() => choose(key)}>
            {text}
          </button>
        ))}
        <button type="button" className="cron-done" onClick={close}>
          <Check size={15} />
          Done
        </button>
      </div>
      {index === 4 && (
        <div className="cron-shortcuts">
          <button
            type="button"
            onClick={() => {
              setKind("several");
              change("1,2,3,4,5");
            }}
          >
            Weekdays
          </button>
          <button
            type="button"
            onClick={() => {
              setKind("several");
              change("0,6");
            }}
          >
            Weekends
          </button>
        </div>
      )}
      {kind === "one" && (
        <div className="schedule-fields">
          <label>
            {cronFields[index]!.label}
            <select value={existing[0]} onChange={(e) => change(e.target.value)}>
              {options(values)}
            </select>
          </label>
        </div>
      )}
      {kind === "several" && (
        <div className={"cron-grid field-" + index}>
          {values.map((n) => (
            <button
              type="button"
              key={n}
              aria-pressed={part !== "*" && existing.includes(n)}
              disabled={existing.length === 1 && existing[0] === n}
              onClick={() => toggle(n)}
            >
              {name(n)}
            </button>
          ))}
        </div>
      )}
      {kind === "span" && (
        <>
          <div className="schedule-fields">
            <label>
              From
              <select
                value={start}
                onChange={(e) => {
                  const n = Number(e.target.value);
                  const until = n > end ? last : end;
                  setStart(n);
                  setEnd(until);
                  change(spanPart(index, n, until, step));
                }}
              >
                {options(values)}
              </select>
            </label>
            <label>
              Through
              <select
                value={end}
                onChange={(e) => {
                  const n = Number(e.target.value);
                  setEnd(n);
                  change(spanPart(index, start, n, step));
                }}
              >
                {options(values.filter((n) => n >= start))}
              </select>
            </label>
            <label>
              Step
              <select
                value={step}
                onChange={(e) => {
                  const n = Number(e.target.value);
                  setStep(n);
                  change(spanPart(index, start, end, n));
                }}
              >
                {values.map((value, i) => (
                  <option key={value} value={i + 1}>
                    {i === 0 ? "Every value" : "Every " + (i + 1)}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <small>{existing.map(name).join(", ")}</small>
        </>
      )}
    </div>
  );
}

function Rule({
  rule,
  change,
  remove,
  number,
}: {
  rule: string;
  change: (s: string) => void;
  remove?: (() => void) | undefined;
  number: number;
}) {
  const [open, setOpen] = useState(-1);
  const [before, setBefore] = useState<string>();
  const editing = before !== undefined;
  const error = cronError(rule);
  // A raw expression can be temporarily incomplete. Keep its last valid controls available on cancel.
  const parts = cronParts(editing ? before : rule);
  const controls = useRef<(HTMLButtonElement | null)[]>([]);
  const close = () => {
    controls.current[open]?.focus();
    setOpen(-1);
  };
  return (
    <div className="cron-rule">
      <div className="cron-summary">
        <strong>
          {remove ? "Rule " + number + " · " : ""}
          {error || describeCron(rule, usesAmPm())}
        </strong>
        {remove && (
          <button type="button" aria-label={"Remove rule " + number} onClick={remove}>
            <Trash2 size={16} />
          </button>
        )}
      </div>
      {!editing && (
        <>
          <div className="cron-fields">
            {parts.map((part, i) => {
              const label = cronFields[i]!.label;
              const selectedLabel = fieldLabel(i, part, usesAmPm());
              return (
                <button
                  key={label}
                  type="button"
                  aria-label={label + ", " + selectedLabel}
                  ref={(el) => {
                    controls.current[i] = el;
                  }}
                  aria-expanded={open === i}
                  onClick={() => setOpen(open === i ? -1 : i)}
                >
                  <span>{label}</span>
                  <b>{selectedLabel}</b>
                  <ChevronDown size={14} />
                </button>
              );
            })}
          </div>
          {open >= 0 && (
            <Field
              key={open}
              index={open}
              part={parts[open]!}
              close={close}
              change={(value) =>
                change(parts.map((old, i) => (i === open ? value : old)).join(" "))
              }
            />
          )}
          <button
            className="cron-code"
            type="button"
            aria-label="Edit cron expression"
            onClick={() => {
              setOpen(-1);
              setBefore(rule);
            }}
          >
            <CodeXml size={16} />
            <code>{rule}</code>
          </button>
        </>
      )}
      {editing && (
        <div className="cron-raw">
          <div className="schedule-fields">
            <label>
              Cron expression
              <input
                type="text"
                autoCapitalize="off"
                autoComplete="off"
                spellCheck={false}
                required
                maxLength={512}
                aria-invalid={!!error}
                value={rule}
                onChange={(e) => change(e.target.value)}
              />
            </label>
          </div>
          <small>Minute · Hour (0–23) · Day of month · Month · Weekday</small>
          <div className="cron-shortcuts">
            <button
              type="button"
              disabled={!!error}
              onClick={() => {
                change(rule.trim());
                setBefore(undefined);
              }}
            >
              Done
            </button>
            <button
              type="button"
              onClick={() => {
                change(before);
                setBefore(undefined);
              }}
            >
              Cancel edit
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

export function ScheduleEditor({
  title,
  name,
  interval,
  plan,
  isNew = false,
}: {
  title: string;
  name: "hours" | "guideHours" | "days";
  interval: number;
  plan?: Schedule | null | undefined;
  isNew?: boolean;
}) {
  const backup = name === "days";
  const local = localZone();
  const [enabled, enable] = useState(backup || interval > 0);
  const [keep, setKeep] = useState(!isNew && interval > 0 && (!plan || "intervalMinutes" in plan));
  const [rows, setRows] = useState(() => expressions(plan).map((rule, id) => ({ rule, id })));
  const nextId = useRef(rows.length);
  const [zone, setZone] = useState(plan && "zone" in plan ? plan.zone : local);
  const rules = rows.map((r) => r.rule.trim());
  const same =
    plan &&
    "zone" in plan &&
    zone === plan.zone &&
    expressions(plan).join("\n") === rules.join("\n");
  const unchanged = keep || same;
  const schedule: Schedule | null = !enabled
    ? null
    : unchanged
      ? (plan ?? null)
      : rules.length === 1
        ? { zone, cron: rules[0]! }
        : { zone, rules };
  let error =
    !enabled || keep
      ? ""
      : rules.map(cronError).find(Boolean) ||
        (new Set(rules).size !== rules.length
          ? "Two rules are identical. Change or remove one."
          : "");
  let upcoming = null;
  if (!error && !keep && schedule) {
    // A valid calendar pattern can land entirely inside a recurring daylight saving gap.
    try {
      upcoming = preview(schedule);
    } catch {
      error = "No runs in this time zone. Choose a different time or date.";
    }
  }
  return (
    <fieldset className="schedule-editor">
      <legend>{title}</legend>
      <input type="hidden" name={name} value={!enabled ? 0 : unchanged ? interval : 1} />
      <input
        type="hidden"
        name={name === "guideHours" ? "guideSchedule" : "schedule"}
        value={schedule ? JSON.stringify(schedule) : ""}
      />
      <div className="cron-bar">
        {!backup && (
          <label>
            <input type="checkbox" checked={enabled} onChange={(e) => enable(e.target.checked)} />
            Automatic refresh
          </label>
        )}
        {enabled && !keep && (
          <label>
            Time zone
            <select
              value={zone}
              ref={(element) => {
                element?.setCustomValidity(error);
              }}
              onChange={(e) => setZone(e.target.value)}
            >
              {[
                ...new Set([local, "UTC", zone, ...(Intl.supportedValuesOf?.("timeZone") ?? [])]),
              ].map((z) => (
                <option key={z}>{z}</option>
              ))}
            </select>
          </label>
        )}
      </div>
      {enabled && keep && (
        <>
          <small>
            {intervalLabel(
              plan && "intervalMinutes" in plan
                ? plan.intervalMinutes
                : interval * (backup ? 1440 : 60),
            )}{" "}
            after the last successful run.
          </small>
          <button type="button" className="schedule-action" onClick={() => setKeep(false)}>
            Build a calendar schedule
          </button>
        </>
      )}
      {!keep && (
        <fieldset disabled={!enabled} hidden={!enabled} className="cron-rules">
          {rows.map(({ rule, id }, i) => (
            <Rule
              key={id}
              rule={rule}
              number={i + 1}
              change={(rule) => setRows(rows.map((row) => (row.id === id ? { id, rule } : row)))}
              remove={rows.length > 1 ? () => setRows(rows.filter((r) => r.id !== id)) : undefined}
            />
          ))}
          {rows.length < 64 && (
            <button
              type="button"
              className="schedule-action"
              onClick={() => {
                const hour =
                  [18, 9, 3, ...choices(1)].find((h) => !rules.includes("0 " + h + " * * *")) ?? 3;
                setRows([...rows, { id: nextId.current++, rule: "0 " + hour + " * * *" }]);
              }}
            >
              <Plus size={16} /> Add rule
            </button>
          )}
          {error ? <small role="alert">{error}</small> : upcoming}
        </fieldset>
      )}
    </fieldset>
  );
}
