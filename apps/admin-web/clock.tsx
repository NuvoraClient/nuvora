import { useEffect, useState } from "react";
import {
  type ClockFormat,
  clockFormats,
  formatTime,
  jobTime,
  localZone,
  twelveHour,
} from "../../core/clock.ts";

const key = "nuvora.dashboard.clock";
export function loadClock(): ClockFormat {
  try {
    return clockFormats.find((f) => f === localStorage.getItem(key)) ?? "Automatic";
  } catch {
    return "Automatic";
  }
}
let choice = loadClock();
export function useDashboardClock() {
  const [format, update] = useState(choice);
  const [, tick] = useState(0);
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    function reschedule() {
      clearTimeout(timer);
      const next = new Date();
      next.setHours(24, 0, 0, 0);
      timer = setTimeout(refresh, Math.max(100, next.getTime() - Date.now()));
    }
    function refresh() {
      tick((n) => n + 1);
      reschedule();
    }
    reschedule();
    window.addEventListener("focus", refresh);
    return () => {
      clearTimeout(timer);
      window.removeEventListener("focus", refresh);
    };
  }, []);
  return {
    format,
    change: (v: ClockFormat) => {
      choice = v;
      try {
        localStorage.setItem(key, v);
      } catch {
        /* Session only in private storage. */
      }
      update(v);
    },
  };
}
export const usesAmPm = () => twelveHour(choice);
export function dashboardTime(date: Date, withDate = true) {
  const time = formatTime(date, usesAmPm(), localZone(), true);
  return withDate
    ? date.toLocaleDateString(undefined, { dateStyle: "medium" }) + ", " + time
    : time;
}
export function Timestamp({ value }: { value: string }) {
  const date = new Date(value);
  const full = dashboardTime(date) + " · " + localZone();
  return (
    <details className="job-timestamp">
      <summary title={full}>
        <time dateTime={value}>{jobTime(date, usesAmPm())}</time>
      </summary>
      <span>{full}</span>
    </details>
  );
}
