import { z } from "zod";

// A deliberately small five-field cron grammar shared by the visual editors.
// At most one run per hour. Days use Sunday = 0. No shell or command input.
const pattern = /^([0-9]|[1-5][0-9]) (\*|[0-9]|1[0-9]|2[0-3]) \* \* (\*|[0-6](?:,[0-6]){0,6})$/;
export const scheduleRule = z.strictObject({
  cron: z
    .string()
    .regex(pattern)
    .refine((value) => {
      const days = value.split(" ")[4]?.split(",") ?? [];
      return new Set(days).size === days.length;
    }),
  zone: z
    .string()
    .min(1)
    .max(80)
    .refine((timeZone) => {
      try {
        return !/^[+-]/.test(timeZone) && !!new Intl.DateTimeFormat("en", { timeZone });
      } catch {
        return false;
      }
    }),
});
export type Schedule = z.infer<typeof scheduleRule>;
export const weekdays = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];

export function nextRun(plan: Schedule, after = Date.now()) {
  const [minute, hour, , , days] = plan.cron.split(" ");
  const clock = new Intl.DateTimeFormat("en-US", {
    timeZone: plan.zone,
    weekday: "short",
    hour: "numeric",
    minute: "numeric",
    hourCycle: "h23",
  });
  // Walk actual hours, including repeated hours at the end of daylight saving.
  // Align to the local minute first (some zones have fractional UTC offsets).
  let time = Math.floor(after / 60000) * 60000 + 60000;
  for (let i = 0; i < 24 * 16; i++) {
    const parts = Object.fromEntries(clock.formatToParts(time).map((p) => [p.type, p.value]));
    const delta = (Number(minute) - Number(parts.minute) + 60) % 60;
    if (
      delta === 0 &&
      (hour === "*" || Number(parts.hour) === Number(hour)) &&
      (days === "*" || days?.split(",").includes(String(weekdays.indexOf(parts.weekday ?? ""))))
    )
      return new Date(time);
    time += (delta || 60) * 60000;
  }
  throw Error("No matching time for schedule");
}
export function scheduledAt(plan?: Schedule | null) {
  return plan ? nextRun(plan).toISOString() : null;
}
