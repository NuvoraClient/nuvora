export const clockFormats = ["Automatic", "AM/PM", "24-hour"] as const;
export type ClockFormat = (typeof clockFormats)[number];
export const localZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone;

// Derive regional defaults from ICU. A UTC offset alone cannot identify a region.
const regional = new Map<string, boolean>();
function regionUses12(zone: string) {
  if (!regional.size) {
    for (const region of "AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BW BY BZ CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY HK HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU UA RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE YT ZA ZM ZW".split(
      " ",
    )) {
      const locale = new Intl.Locale("und-" + region) as Intl.Locale & {
        hourCycles?: string[];
        timeZones?: string[];
      };
      const cycle = (locale.getHourCycles?.() ?? locale.hourCycles)?.[0];
      if (!cycle) break;
      for (const name of locale.getTimeZones?.() ?? locale.timeZones ?? [])
        regional.set(name, cycle === "h12" || cycle === "h11");
    }
  }
  return regional.get(zone);
}
export function twelveHour(choice: ClockFormat, zone = localZone()) {
  if (choice !== "Automatic") return choice === "AM/PM";
  return (
    regionUses12(zone) ??
    !!new Intl.DateTimeFormat(undefined, { hour: "numeric" }).resolvedOptions().hour12
  );
}

export function clockTime(hour: number, minute: number, twelve: boolean) {
  const h = twelve ? hour % 12 || 12 : String(hour).padStart(2, "0");
  return h + ":" + String(minute).padStart(2, "0") + (twelve ? (hour < 12 ? " AM" : " PM") : "");
}
export function formatTime(value: Date, twelve: boolean, zone = localZone(), seconds = false) {
  return new Intl.DateTimeFormat("en-GB", {
    timeZone: zone,
    hourCycle: twelve ? "h12" : "h23",
    hour: twelve ? "numeric" : "2-digit",
    minute: "2-digit",
    second: seconds ? "2-digit" : undefined,
  })
    .format(value)
    .replace(/\s?(am|pm)$/i, (_, period: string) => " " + period.toUpperCase());
}

export function jobTime(value: Date, twelve: boolean, now = new Date(), zone = localZone()) {
  const calendar = new Intl.DateTimeFormat("en-GB", {
    timeZone: zone,
    year: "numeric",
    month: "numeric",
    day: "numeric",
  });
  function day(d: Date) {
    const parts = Object.fromEntries(
      calendar.formatToParts(d).map((p) => [p.type, Number(p.value)]),
    );
    return Date.UTC(Number(parts.year), Number(parts.month) - 1, Number(parts.day));
  }
  const target = day(value),
    today = day(now);
  const label =
    ["Yesterday", "Today", "Tomorrow"][(target - today) / 86400000 + 1] ??
    new Intl.DateTimeFormat("en-GB", {
      timeZone: zone,
      weekday: "short",
      day: "numeric",
      month: "short",
      year:
        new Date(target).getUTCFullYear() === new Date(today).getUTCFullYear()
          ? undefined
          : "numeric",
    })
      .format(value)
      .replaceAll(",", "");
  return label + " at " + formatTime(value, twelve, zone);
}
