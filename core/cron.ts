// Five calendar fields. Expressions are data only and never contain a command.
const aliases: Record<string, string> = {
  "@yearly": "0 0 1 1 *",
  "@annually": "0 0 1 1 *",
  "@monthly": "0 0 1 * *",
  "@weekly": "0 0 * * 0",
  "@daily": "0 0 * * *",
  "@midnight": "0 0 * * *",
  "@hourly": "0 * * * *",
};
const monthNames = "JAN FEB MAR APR MAY JUN JUL AUG SEP OCT NOV DEC".split(" ");
const dayNames = "SUN MON TUE WED THU FRI SAT".split(" ");
// Only these expressions can be safely edited with the old hour and weekday pickers.
export const simpleCron =
  /^([0-9]|[1-5][0-9]) (\*|[0-9]|1[0-9]|2[0-3]) \* \* (\*|[0-6](?:,[0-6]){0,6})$/;

function field(text: string, low: number, high: number, label: string, names: string[] = []) {
  const values = new Set<number>();
  const error = new Error("Check " + label + " (" + low + "–" + high + ").");
  function number(value: string) {
    const index = names.indexOf(value);
    const n = index >= 0 ? low + index : /^[0-9]{1,2}$/.test(value) ? Number(value) : NaN;
    if (!Number.isInteger(n) || n < low || n > high) throw error;
    return n;
  }
  const items = text.split(",");
  if (new Set(items).size !== items.length) throw error;
  for (const item of items) {
    const [range, stepText, extra] = item.split("/");
    if (!range || extra !== undefined || (stepText !== undefined && !/^[0-9]{1,2}$/.test(stepText)))
      throw error;
    const step = Number(stepText ?? 1);
    if (step < 1 || step > high - low + 1) throw error;
    const [left, right, rest] = range.split("-");
    if (!left || rest !== undefined) throw error;
    const start = range === "*" ? low : number(left);
    const end =
      right !== undefined ? number(right) : range === "*" || stepText !== undefined ? high : start;
    if (end < start) throw error;
    for (let n = start; n <= end; n += step) values.add(n);
  }
  return values;
}

export function parseCron(expression: string) {
  if (expression.length > 512 || /[^a-zA-Z0-9@*,/ \t-]/.test(expression))
    throw Error("Use a five-field schedule without a command.");
  const text = expression.trim().toLowerCase();
  const fields = (Object.hasOwn(aliases, text) ? aliases[text]! : text)
    .toUpperCase()
    .split(/[ \t]+/);
  if (fields.length !== 5) throw Error("Enter minute, hour, day of month, month and weekday.");
  const minutes = field(fields[0]!, 0, 59, "minutes");
  const hours = field(fields[1]!, 0, 23, "hours");
  const days = field(fields[2]!, 1, 31, "day of month");
  const months = field(fields[3]!, 1, 12, "month", monthNames);
  const week = field(fields[4]!, 0, 7, "weekday", dayNames);
  if (week.has(7)) week.add(0);
  const either = !fields[2]!.startsWith("*") && !fields[4]!.startsWith("*");
  const lengths = [31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
  if (!either && ![...months].some((m) => Math.min(...days) <= lengths[m - 1]!))
    throw Error("That day does not exist in the selected months.");
  return {
    minutes,
    hours,
    matches(day: Date) {
      const date = days.has(day.getUTCDate()),
        dow = week.has(day.getUTCDay());
      return months.has(day.getUTCMonth() + 1) && (either ? date || dow : date && dow);
    },
  };
}

export function cronError(expression: string) {
  try {
    parseCron(expression);
    return "";
  } catch (error) {
    return (error as Error).message;
  }
}

const minuteMs = 60000,
  dayMs = 86400000;
// Skip entire nonmatching calendar dates (including years between leap days).
// Search matching dates on the absolute timeline so gaps disappear and folds repeat.
export function nextCron(expression: string, zone: string, after: number) {
  const rule = parseCron(expression);
  const clock = new Intl.DateTimeFormat("en-US", {
    timeZone: zone,
    year: "numeric",
    month: "numeric",
    day: "numeric",
    hour: "numeric",
    minute: "numeric",
    hourCycle: "h23",
  });
  function local(time: number) {
    const p = Object.fromEntries(
      clock.formatToParts(time).map((part) => [part.type, Number(part.value)]),
    );
    return { day: Date.UTC(p.year!, p.month! - 1, p.day!), hour: p.hour!, minute: p.minute! };
  }
  const first = (Math.floor(after / minuteMs) + 1) * minuteMs;
  const start = local(first).day;
  // A full Gregorian cycle also covers rare leap day and weekday combinations.
  for (let day = start; day <= start + 146097 * dayMs; day += dayMs) {
    if (!rule.matches(new Date(day))) continue;
    // All modern IANA zones fit within 14 hours either side of UTC.
    let time = Math.max(first, day - 14 * 3600000);
    while (time < day + dayMs + 14 * 3600000) {
      const at = local(time);
      const step = 30 - (at.minute % 30);
      if (at.day === day && rule.hours.has(at.hour)) {
        for (let i = 0; i < step; i++)
          if (rule.minutes.has(at.minute + i)) return new Date(time + i * minuteMs);
      }
      time += step * minuteMs;
    }
  }
  throw Error("No matching local time for this schedule.");
}
