import { useState } from "react";
import { nextRun, type Schedule, weekdays } from "../../core/schedule.ts";

const week = [1, 2, 3, 4, 5, 6, 0];
const digits = (n: number) => String(n).padStart(2, "0");
export function readSchedule(data: FormData, name: string): Schedule | null {
  const value = data.get(name);
  return value ? JSON.parse(String(value)) : null;
}

export function scheduleLabel(plan: Schedule) {
  const [minute, hour, , , days] = plan.cron.split(" ");
  const when =
    days === "*"
      ? "Daily"
      : days
          ?.split(",")
          .map((d) => weekdays[Number(d)])
          .join(", ");
  return (
    (hour === "*"
      ? (days === "*" ? "Hourly" : when + " hourly") + " at :" + digits(Number(minute))
      : when + " at " + digits(Number(hour)) + ":" + digits(Number(minute))) +
    " · " +
    plan.zone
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
  const local = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const [minute, hour, , , days] = plan?.cron.split(" ") ?? [];
  const [mode, setMode] = useState(
    plan ? (hour === "*" ? "hourly" : "time") : interval ? "interval" : "off",
  );
  const [time, setTime] = useState(
    digits(hour && hour !== "*" ? Number(hour) : 3) + ":" + digits(Number(minute ?? 0)),
  );
  const [zone, setZone] = useState(plan?.zone ?? local);
  const [selected, setSelected] = useState(
    days && days !== "*" ? days.split(",").map(Number) : week,
  );
  const [period, setPeriod] = useState(interval || (backup ? 1 : 24));
  const [h, m] = time.split(":").map(Number);
  const timed = mode === "time" || mode === "hourly";
  const schedule =
    timed && time
      ? {
          zone,
          cron: [
            m,
            mode === "hourly" ? "*" : h,
            "*",
            "*",
            selected.length === 7 ? "*" : selected.join(","),
          ].join(" "),
        }
      : null;
  const next = schedule && nextRun(schedule);
  return (
    <fieldset className="schedule-editor">
      <legend>{title}</legend>
      <input
        type="hidden"
        name={name}
        value={mode === "off" ? 0 : timed ? (mode === "time" && !backup ? 24 : 1) : period}
      />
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
            onChange={(e) => {
              if (!time) setTime("03:00");
              setMode(e.target.value);
            }}
          >
            {!backup && <option value="off">Manual only</option>}
            <option value="interval">Regular interval</option>
            <option value="time">At a set time</option>
            <option value="hourly">Hourly</option>
          </select>
        </label>
        {mode === "interval" && (
          <label>
            Interval
            <select value={period} onChange={(e) => setPeriod(Number(e.target.value))}>
              {Array.from({ length: backup ? 30 : 24 }, (_, i) => i + 1).map((n) => (
                <option key={n} value={n}>
                  Every {n} {backup ? "day" : "hour"}
                  {n > 1 ? "s" : ""}
                </option>
              ))}
            </select>
          </label>
        )}
        {mode === "time" && (
          <label>
            Run at
            <input required type="time" value={time} onChange={(e) => setTime(e.target.value)} />
          </label>
        )}
        {mode === "hourly" && (
          <label>
            Minute of the hour
            <select
              value={m ?? 0}
              onChange={(e) => setTime("03:" + digits(Number(e.target.value)))}
            >
              {Array.from({ length: 60 }, (_, i) => i).map((i) => (
                <option key={i} value={i}>
                  :{digits(i)}
                </option>
              ))}
            </select>
          </label>
        )}
        {timed && (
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
      {timed && (
        <>
          <div className="week-controls">
            <span>Run on</span>
            <button type="button" onClick={() => setSelected(week)}>
              Every day
            </button>
            <button type="button" onClick={() => setSelected(week.slice(0, 5))}>
              Weekdays
            </button>
          </div>
          <div className="schedule-week">
            {week.map((day) => (
              <button
                type="button"
                key={day}
                aria-pressed={selected.includes(day)}
                disabled={selected.length === 1 && selected.includes(day)}
                onClick={() =>
                  setSelected(
                    week.filter((d) => (d === day ? !selected.includes(d) : selected.includes(d))),
                  )
                }
              >
                {weekdays[day]}
              </button>
            ))}
          </div>
          <small aria-live="polite">
            {next
              ? "Next run · " +
                next.toLocaleString("en-GB", {
                  timeZone: zone,
                  weekday: "short",
                  day: "numeric",
                  month: "short",
                  hour: "2-digit",
                  minute: "2-digit",
                  timeZoneName: "short",
                })
              : "Choose a time."}
          </small>
        </>
      )}
    </fieldset>
  );
}
