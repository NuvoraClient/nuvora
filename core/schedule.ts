import { z } from "zod";

// A deliberately small five-field cron grammar shared by the visual editors.
// At most one run per hour. Days use Sunday = 0. No shell or command input.
const pattern = /^([0-9]|[1-5][0-9]) (\*|[0-9]|1[0-9]|2[0-3]) \* \* (\*|[0-6](?:,[0-6]){0,6})$/;
export const clockRule = z.strictObject({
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
export const intervalRule = z
  .int()
  .min(15)
  .max(30 * 1440);
const slot = z.strictObject({
  minute: z.int().min(0).max(1439),
  days: z.array(z.int().min(0).max(6)).min(1).max(7),
});
export type Slot = z.infer<typeof slot>;
export function weekMinutes(slots: Slot[]) {
  return slots.flatMap((s) => s.days.map((day) => day * 1440 + s.minute)).sort((a, b) => a - b);
}
export function spaced(slots: Slot[]) {
  const times = weekMinutes(slots);
  return (
    times.length > 0 &&
    times.every((t, i) => t - (times[i - 1] ?? Number(times.at(-1)) - 10080) >= 15)
  );
}
export const scheduleRule = z.union([
  clockRule,
  z.strictObject({ intervalMinutes: intervalRule }),
  z.strictObject({
    zone: clockRule.shape.zone,
    slots: z.array(slot).min(1).max(64).refine(spaced),
  }),
]);
export type Schedule = z.infer<typeof scheduleRule>;
export const weekdays = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];

export function nextRun(plan: Schedule, after = Date.now()) {
  if ("intervalMinutes" in plan) return new Date(after + plan.intervalMinutes * 60000);
  const weekly = "slots" in plan ? weekMinutes(plan.slots) : null;
  const [minute, hour, , , days] = "cron" in plan ? plan.cron.split(" ") : [];
  const clock = new Intl.DateTimeFormat("en-US", {
    timeZone: plan.zone,
    weekday: "short",
    hour: "numeric",
    minute: "numeric",
    hourCycle: "h23",
  });
  // A 30-minute clock change can put the next matching minute halfway
  // through an absolute hour. Align both half-hours to the requested minute.
  let time = Math.floor(after / 60000) * 60000 + 60000;
  for (let i = 0; i < 48 * 16; i++) {
    const parts = Object.fromEntries(clock.formatToParts(time).map((p) => [p.type, p.value]));
    if (weekly) {
      const current =
        weekdays.indexOf(parts.weekday ?? "") * 1440 +
        Number(parts.hour) * 60 +
        Number(parts.minute);
      const wait = (weekly.find((m) => m >= current) ?? Number(weekly[0]) + 10080) - current;
      if (wait === 0) return new Date(time);
      time += Math.min(wait, 30 - (current % 30)) * 60000;
      continue;
    }
    const delta = (Number(minute) - Number(parts.minute) + 60) % 60;
    if (
      delta === 0 &&
      (hour === "*" || Number(parts.hour) === Number(hour)) &&
      (days === "*" || days?.split(",").includes(String(weekdays.indexOf(parts.weekday ?? ""))))
    )
      return new Date(time);
    time += (delta % 30 || 30) * 60000;
  }
  throw Error("No matching time for schedule");
}
export function scheduledAt(plan?: Schedule | null) {
  return plan ? nextRun(plan).toISOString() : null;
}
