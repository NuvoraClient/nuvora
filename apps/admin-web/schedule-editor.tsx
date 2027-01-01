import { useRef, useState } from "react";
import { clockTime, jobTime, localZone } from "../../core/clock.ts";
import { cronError, simpleCron } from "../../core/cron.ts";
import { nextRun, type Schedule, type Slot, spaced, weekdays } from "../../core/schedule.ts";
import { usesAmPm } from "./clock.tsx";

const week = [1, 2, 3, 4, 5, 6, 0];
const digits = (n: number) => String(n).padStart(2, "0");
export function readSchedule(data: FormData, name: string): Schedule | null {
  const value = data.get(name);
  return value ? JSON.parse(String(value)) : null;
}

function initialSlot(plan?: Schedule | null): Slot {
  const [m, h, , , d] =
    plan && "cron" in plan && simpleCron.test(plan.cron) ? plan.cron.split(" ") : [];
  return {
    minute: 60 * (h && h !== "*" ? Number(h) : 3) + Number(m ?? 0),
    days: d && d !== "*" ? d.split(",").map(Number) : week,
  };
}
const hourly = (plan?: Schedule | null) =>
  plan && "cron" in plan && plan.cron.split(" ")[1] === "*";
const unitFor = (minutes: number) => (minutes % 1440 === 0 ? 1440 : minutes % 60 === 0 ? 60 : 1);

export function scheduleLabel(plan: Schedule) {
  if ("cron" in plan && !simpleCron.test(plan.cron)) return plan.cron + " · " + plan.zone;
  if ("intervalMinutes" in plan) {
    const unit = unitFor(plan.intervalMinutes),
      n = plan.intervalMinutes / unit;
    return (
      "Every " +
      n +
      " " +
      (unit === 1440 ? "day" : unit === 60 ? "hour" : "minute") +
      (n === 1 ? "" : "s")
    );
  }
  return (
    ("slots" in plan ? plan.slots : [initialSlot(plan)])
      .map(({ minute, days }) => {
        const when = days.length === 7 ? "Daily" : days.map((d) => weekdays[d]).join(", ");
        return hourly(plan)
          ? (days.length === 7 ? "Hourly" : when + " hourly") + " at :" + digits(minute % 60)
          : when + " at " + clockTime(Math.floor(minute / 60), minute % 60, usesAmPm());
      })
      .join(" · ") +
    " · " +
    plan.zone
  );
}

function TimeRow({
  slot,
  eachHour,
  change,
  remove,
}: {
  slot: Slot;
  eachHour: boolean;
  change: (value: Slot) => void;
  remove?: (() => void) | undefined;
}) {
  const { minute, days } = slot;
  const h = Math.floor(minute / 60),
    pm = h >= 12,
    twelve = usesAmPm();
  const select = (days: number[]) => change({ ...slot, days });
  const time = (minute: number) => change({ ...slot, minute });
  return (
    <div className="schedule-slot">
      <div className="schedule-fields">
        {!eachHour && (
          <label>
            Hour
            <select
              value={twelve ? h % 12 || 12 : h}
              onChange={(e) => {
                const selected = Number(e.target.value);
                time((twelve ? (selected % 12) + (pm ? 12 : 0) : selected) * 60 + (minute % 60));
              }}
            >
              {Array.from({ length: twelve ? 12 : 24 }, (_, i) => (twelve ? i + 1 : i)).map((n) => (
                <option key={n} value={n}>
                  {twelve ? n : digits(n)}
                </option>
              ))}
            </select>
          </label>
        )}
        <label>
          {eachHour ? "Minute of the hour" : "Minute"}
          <select value={minute % 60} onChange={(e) => time(h * 60 + Number(e.target.value))}>
            {Array.from({ length: 60 }, (_, i) => i).map((i) => (
              <option key={i} value={i}>
                {digits(i)}
              </option>
            ))}
          </select>
        </label>
        {!eachHour && twelve && (
          <label>
            AM/PM
            <select
              value={pm ? "PM" : "AM"}
              onChange={(e) => time((minute % 720) + (e.target.value === "PM" ? 720 : 0))}
            >
              <option>AM</option>
              <option>PM</option>
            </select>
          </label>
        )}
      </div>
      <div className="week-controls">
        <span>Run on</span>
        <button type="button" onClick={() => select(week)}>
          Every day
        </button>
        <button type="button" onClick={() => select(week.slice(0, 5))}>
          Weekdays
        </button>
        <button type="button" onClick={() => select(week.slice(5))}>
          Weekends
        </button>
      </div>
      <div className="schedule-week">
        {week.map((day) => (
          <button
            type="button"
            key={day}
            aria-pressed={days.includes(day)}
            disabled={days.length === 1 && days.includes(day)}
            onClick={() =>
              select(week.filter((d) => (d === day ? !days.includes(d) : days.includes(d))))
            }
          >
            {weekdays[day]}
          </button>
        ))}
      </div>
      {remove && (
        <button type="button" className="schedule-action" onClick={remove}>
          Remove time
        </button>
      )}
    </div>
  );
}

function Preview({ plan }: { plan: Schedule }) {
  const zone = "zone" in plan ? plan.zone : localZone();
  const now = new Date();
  let from = now.getTime();
  const dates = Array.from({ length: 3 }, () => {
    const date = nextRun(plan, from);
    from = date.getTime();
    return { instant: from, label: jobTime(date, usesAmPm(), now, zone) };
  });
  return (
    <small aria-live="polite">
      Next runs
      {" · "}
      {zone}
      {"intervalMinutes" in plan ? " · Estimated from now" : ""}
      {dates.map(({ instant, label }) => (
        <span key={instant}>{label}</span>
      ))}
    </small>
  );
}

export function ScheduleEditor({
  title,
  name,
  interval,
  plan,
}: {
  title: string;
  name: "hours" | "guideHours" | "days";
  interval: number;
  plan?: Schedule | null;
}) {
  const backup = name === "days";
  const local = localZone();
  const elapsed = plan && "intervalMinutes" in plan ? plan.intervalMinutes : 0;
  const [expression, setExpression] = useState(plan && "cron" in plan ? plan.cron : "0 3 * * *");
  const [mode, setMode] = useState(
    plan && "cron" in plan && !simpleCron.test(plan.cron)
      ? "cron"
      : elapsed
        ? "interval"
        : plan
          ? hourly(plan)
            ? "hourly"
            : "time"
          : interval
            ? "interval"
            : "off",
  );
  const [slots, setSlots] = useState(() =>
    (plan && "slots" in plan ? plan.slots : [initialSlot(plan)]).map((slot, id) => ({
      ...slot,
      id,
    })),
  );
  const nextId = useRef(slots.length);
  const [zone, setZone] = useState(plan && "zone" in plan ? plan.zone : local);
  const [unit, setUnit] = useState<number>(elapsed ? unitFor(elapsed) : 60);
  const [amount, setAmount] = useState(
    String(elapsed ? elapsed / unit : interval || (backup ? 1 : 24)),
  );
  const minutes = Number(amount) * unit;
  const cron = mode === "cron";
  const timed = mode === "time" || mode === "hourly";
  const first = slots[0]!;
  const rows = mode === "hourly" ? [first] : slots;
  const error = cron
    ? cronError(expression)
    : timed && !spaced(rows)
      ? "Leave at least 15 minutes between runs, including overnight."
      : mode === "interval" &&
          !backup &&
          (!Number.isInteger(Number(amount)) || minutes < 15 || minutes > 43200)
        ? "Choose a whole number from 15 minutes to 30 days."
        : "";
  const extended = !backup && mode === "interval" && (minutes % 60 !== 0 || minutes > 1440);
  const schedule: Schedule | null = cron
    ? { cron: expression.trim(), zone }
    : timed
      ? rows.length > 1
        ? { zone, slots: rows.map(({ minute, days }) => ({ minute, days })) }
        : {
            zone,
            cron: [
              first.minute % 60,
              mode === "hourly" ? "*" : Math.floor(first.minute / 60),
              "*",
              "*",
              first.days.length === 7 ? "*" : first.days.join(","),
            ].join(" "),
          }
      : extended
        ? { intervalMinutes: minutes }
        : null;
  const period =
    mode === "off"
      ? 0
      : mode === "time" && !backup
        ? 24
        : timed || cron || extended
          ? 1
          : backup
            ? Number(amount)
            : minutes / 60;
  return (
    <fieldset className="schedule-editor">
      <legend>{title}</legend>
      <input type="hidden" name={name} value={period} />
      <input
        type="hidden"
        name={name === "guideHours" ? "guideSchedule" : "schedule"}
        value={schedule ? JSON.stringify(schedule) : ""}
      />
      <div className="schedule-fields">
        <label>
          Repeat
          <select
            value={mode}
            ref={(element) => {
              element?.setCustomValidity(error);
            }}
            onChange={(e) => setMode(e.target.value)}
          >
            {!backup && <option value="off">Manual only</option>}
            <option value="interval">Regular interval</option>
            <option value="time">{backup ? "At a set time" : "Times by weekday"}</option>
            <option value="hourly">Hourly</option>
            <option value="cron">Cron expression</option>
          </select>
        </label>
        {mode === "interval" &&
          (backup ? (
            <label>
              Interval
              <select value={amount} onChange={(e) => setAmount(e.target.value)}>
                {Array.from({ length: 30 }, (_, i) => i + 1).map((n) => (
                  <option key={n} value={n}>
                    Every {n} day{n === 1 ? "" : "s"}
                  </option>
                ))}
              </select>
            </label>
          ) : (
            <>
              <label>
                Every
                <input
                  type="number"
                  required
                  min={Math.ceil(15 / unit)}
                  max={43200 / unit}
                  step={1}
                  value={amount}
                  onChange={(e) => setAmount(e.target.value)}
                />
              </label>
              <label>
                Unit
                <select value={unit} onChange={(e) => setUnit(Number(e.target.value))}>
                  <option value={1}>Minutes</option>
                  <option value={60}>Hours</option>
                  <option value={1440}>Days</option>
                </select>
              </label>
            </>
          ))}
        {(timed || cron) && (
          <label>
            Time zone
            <select value={zone} onChange={(e) => setZone(e.target.value)}>
              {[
                ...new Set([local, "UTC", zone, ...(Intl.supportedValuesOf?.("timeZone") ?? [])]),
              ].map((z) => (
                <option key={z}>{z}</option>
              ))}
            </select>
          </label>
        )}
      </div>
      {cron && (
        <div className="cron-fields">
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
              value={expression}
              onChange={(e) => setExpression(e.target.value)}
            />
          </label>
          <small>Minute · Hour (0–23) · Day of month · Month · Weekday (0 or 7 = Sun)</small>
          <div className="week-controls">
            <button type="button" onClick={() => setExpression("*/15 * * * *")}>
              Every 15 minutes
            </button>
            <button type="button" onClick={() => setExpression("0 8,18 * * MON-FRI")}>
              Weekdays at {clockTime(8, 0, usesAmPm())} and {clockTime(18, 0, usesAmPm())}
            </button>
            <button type="button" onClick={() => setExpression("0 3 1 * *")}>
              First of the month
            </button>
          </div>
          <small>
            Use * for all values, commas for lists, a hyphen for ranges and / for steps. When both
            day fields are restricted, either can match.
          </small>
        </div>
      )}
      {timed &&
        rows.map((slot, i) => (
          <TimeRow
            key={slot.id}
            slot={slot}
            eachHour={mode === "hourly"}
            change={(value) =>
              setSlots(slots.map((s, j) => (i === j ? { ...value, id: s.id } : s)))
            }
            remove={rows.length > 1 ? () => setSlots(rows.filter((_, j) => i !== j)) : undefined}
          />
        ))}
      {!backup && mode === "time" && rows.length < 64 && (
        <button
          type="button"
          className="schedule-action"
          onClick={() => {
            const last = slots.at(-1)!;
            setSlots([
              ...slots,
              { ...last, id: nextId.current++, minute: (last.minute + 60) % 1440 },
            ]);
          }}
        >
          Add time
        </button>
      )}
      {error ? (
        <small role="alert">{error}</small>
      ) : (
        mode !== "off" &&
        (timed || cron || !backup) && <Preview plan={schedule ?? { intervalMinutes: minutes }} />
      )}
    </fieldset>
  );
}
