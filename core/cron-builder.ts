import { clockTime } from "./clock.ts";
import { cronFields, cronParts, cronValues } from "./cron.ts";
import type { Schedule } from "./schedule.ts";

export function expressions(plan?: Schedule | null) {
  if (plan && "rules" in plan) return plan.rules;
  if (plan && "cron" in plan) return [plan.cron];
  if (plan && "slots" in plan)
    return plan.slots.map(({ minute, days }) =>
      [
        minute % 60,
        Math.floor(minute / 60),
        "*",
        "*",
        days.length === 7 ? "*" : days.join(","),
      ].join(" "),
    );
  return ["0 3 * * *"];
}

export function choices(index: number) {
  const { low, high } = cronFields[index]!;
  return Array.from({ length: high - low + 1 }, (_, i) => low + i).filter(
    (n) => index !== 4 || n !== 7,
  );
}
export function selected(index: number, part: string) {
  const set = cronValues(index, part);
  if (index === 4 && set.has(7)) set.add(0);
  return choices(index).filter((n) => set.has(n));
}
export function valueName(index: number, n: number, twelve: boolean) {
  if (index === 1 && twelve) return String(n % 12 || 12) + (n < 12 ? " AM" : " PM");
  if (index < 2) return String(n).padStart(2, "0");
  const { low, names } = cronFields[index]!;
  const name = names[n - low];
  return name ? name[0] + name.slice(1).toLowerCase() : String(n);
}
export function spanPart(index: number, from: number, to: number, step: number) {
  const { low, high } = cronFields[index]!;
  const base =
    from === low && to === (index === 4 ? 6 : high)
      ? "*"
      : from === to
        ? String(from)
        : from + "-" + to;
  return step === 1 || from === to ? base : base + "/" + step;
}
export function fieldLabel(index: number, part: string, twelve: boolean) {
  if (part === "*") return "Any";
  const values = selected(index, part);
  if (index === 4) {
    if (values.join() === "1,2,3,4,5") return "Weekdays";
    if (values.join() === "0,6") return "Weekends";
  }
  const name = (n: number) => valueName(index, n, twelve);
  if (/^\*\/\d+$/.test(part)) return "Every " + part.slice(2);
  if (values.length > 2 && values.at(-1)! - values[0]! === values.length - 1)
    return name(values[0]!) + "–" + name(values.at(-1)!);
  return values.map(name).join(", ");
}

// Use the same sets as the scheduler. Keep hour and minute lists separate
// when spelling out the full cross product would make a long sentence.
export function describeCron(expression: string, twelve: boolean) {
  const parts = cronParts(expression);
  const label = (i: number) => fieldLabel(i, parts[i]!, twelve);
  const minutes = selected(0, parts[0]!),
    hours = selected(1, parts[1]!);
  const dates = parts[2] !== "*",
    days = parts[4] !== "*";
  const time = (h: number, m: number) => clockTime(h, m, twelve);
  const hourSpan = hours.at(-1)! - hours[0]! === hours.length - 1;
  const step = parts[0] === "*" ? 1 : Number(parts[0]!.split("*/")[1]);
  let when: string;
  if (minutes.length * hours.length <= 4) {
    when = "At " + hours.flatMap((h) => minutes.map((m) => time(h, m))).join(", ");
  } else {
    const regular = parts[0] === "*" || (parts[0]!.startsWith("*/") && 60 % step === 0);
    when = regular
      ? step === 1
        ? "Every minute"
        : "Every " + step + " minutes"
      : minutes.length === 1
        ? "At minute " + valueName(0, minutes[0]!, false)
        : "At minutes " +
          (label(0).startsWith("Every")
            ? minutes.map((m) => valueName(0, m, false)).join(", ")
            : label(0));
    if (parts[1] === "*") {
      if (!regular) when += " of every hour";
    } else if (regular && hourSpan)
      when +=
        " from " + time(hours[0]!, minutes[0]!) + " to " + time(hours.at(-1)!, minutes.at(-1)!);
    else if (label(1).startsWith("Every")) when += ", " + label(1).toLowerCase() + " hours";
    else when += " during " + label(1) + (twelve ? "" : " h");
  }
  if (!dates && !days && parts[1] !== "*") when += " every day";
  if (dates)
    when += label(2).startsWith("Every")
      ? ", " + label(2).toLowerCase() + " days of the month"
      : " on day " + label(2);
  if (days) {
    const text = label(4);
    when += dates
      ? parts[2]!.startsWith("*") || parts[4]!.startsWith("*")
        ? " and "
        : " or "
      : " on ";
    when += text.startsWith("Week")
      ? text.toLowerCase()
      : text.startsWith("Every")
        ? selected(4, parts[4]!)
            .map((n) => valueName(4, n, twelve))
            .join(", ")
        : text;
  }
  if (parts[3] !== "*")
    when += label(3).startsWith("Every")
      ? ", " + label(3).toLowerCase() + " months"
      : " in " + label(3);
  return when;
}
