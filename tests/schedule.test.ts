import assert from "node:assert/strict";
import { test } from "node:test";
import { jobTime, twelveHour } from "../core/clock.ts";
import { nextRun, scheduleRule } from "../core/schedule.ts";

test("clock schedules follow local weekdays and skip a missing daylight-saving hour", () => {
  const next = (cron: string, zone: string, after: string) =>
    nextRun(scheduleRule.parse({ cron, zone }), Date.parse(after)).toISOString();
  assert.equal(
    next("15 4 * * 1,2,3,4,5", "Europe/Berlin", "2026-03-27T03:15:00Z"),
    "2026-03-30T02:15:00.000Z",
  );
  assert.equal(
    next("30 2 * * 0", "Europe/Berlin", "2026-03-28T00:00:00Z"),
    "2026-04-05T00:30:00.000Z",
  );
  assert.equal(
    next("15 * * * *", "Asia/Kathmandu", "2026-01-01T04:30:10Z"),
    "2026-01-01T05:30:00.000Z",
  );
  assert.equal(
    next("45 2 * * *", "Australia/Lord_Howe", "2026-10-03T15:15:00Z"),
    "2026-10-03T15:45:00.000Z",
  );
  assert.equal(
    next("45 1 * * *", "Australia/Lord_Howe", "2026-04-04T14:45:00Z"),
    "2026-04-04T15:15:00.000Z",
  );
  assert.equal(next("0 0 * * *", "UTC", "2026-12-31T23:59:59Z"), "2027-01-01T00:00:00.000Z");
});

test("reject invalid clock values, duplicate days, commands and unknown zones", () => {
  for (const cron of [
    "*/0 * * * *",
    "0 24 * * *",
    "60 0 * * *",
    "0 4 * * 8",
    "0 4 * * 1,1",
    "0 4 * * * echo",
  ]) {
    assert.equal(scheduleRule.safeParse({ cron, zone: "UTC" }).success, false);
  }
  assert.equal(scheduleRule.safeParse({ cron: "0 4 * * *", zone: "Mars/Olympus" }).success, false);
});

test("multiple clock times respect each day and both DST transitions", () => {
  const next = (minute: number, after: string) =>
    nextRun(
      scheduleRule.parse({
        zone: "Australia/Lord_Howe",
        slots: [
          { minute, days: [0, 1] },
          { minute: 900, days: [6] },
        ],
      }),
      Date.parse(after),
    ).toISOString();
  assert.equal(next(165, "2026-10-03T15:15:00Z"), "2026-10-03T15:45:00.000Z");
  assert.equal(next(105, "2026-04-04T14:45:00Z"), "2026-04-04T15:15:00.000Z");
  const oslo = {
    zone: "Europe/Oslo",
    slots: [
      { minute: 150, days: [0] },
      { minute: 480, days: [1] },
    ],
  };
  assert.equal(
    nextRun(oslo, Date.parse("2026-03-28T00:00:00Z")).toISOString(),
    "2026-03-30T06:00:00.000Z",
  );
  assert.equal(
    nextRun(oslo, Date.parse("2026-10-25T00:30:00Z")).toISOString(),
    "2026-10-25T01:30:00.000Z",
  );
  for (const intervalMinutes of [15, 25, 1441, 43200])
    assert.equal(
      nextRun(scheduleRule.parse({ intervalMinutes }), 1000).getTime(),
      intervalMinutes * 60000 + 1000,
    );
  for (const intervalMinutes of [14, 43201, 20.1])
    assert.equal(scheduleRule.safeParse({ intervalMinutes }).success, false);
  for (const [minute, days] of [
    [1439, [6]],
    [0, [0]],
    [5, [0]],
    [30, [1, 1]],
    [1440, [2]],
  ] as const) {
    assert.equal(
      scheduleRule.safeParse({
        zone: "UTC",
        slots: [
          { minute: 0, days: [0] },
          { minute, days },
        ],
      }).success,
      false,
    );
  }
  assert.ok(
    scheduleRule.safeParse({
      zone: "UTC",
      slots: [
        { minute: 0, days: [0] },
        { minute: 1425, days: [6] },
      ],
    }).success,
  );
});

test("clock display follows the zone and local calendar, including year boundaries", () => {
  assert.equal(twelveHour("Automatic", "Europe/Oslo"), false);
  assert.equal(twelveHour("Automatic", "America/New_York"), true);
  assert.equal(twelveHour("AM/PM", "Europe/Oslo"), true);
  assert.equal(twelveHour("24-hour", "America/New_York"), false);
  const now = new Date("2027-01-01T22:59:00Z");
  const label = (value: string, twelve = false) =>
    jobTime(new Date(value), twelve, now, "Europe/Oslo");
  assert.equal(label("2027-01-01T13:30:00Z"), "Today at 14:30");
  assert.equal(label("2027-01-01T23:00:00Z", true), "Tomorrow at 12:00 AM");
  assert.equal(label("2026-12-31T11:00:00Z", true), "Yesterday at 12:00 PM");
  assert.equal(label("2027-01-09T07:00:00Z"), "Sat 9 Jan at 08:00");
  assert.equal(label("2028-01-09T07:00:00Z"), "Sun 9 Jan 2028 at 08:00");
});

test("five-field cron matches calendar dates, lists, steps, aliases and clock transitions", () => {
  for (const [cron, zone, after, expected] of [
    ["* * * * *", "UTC", "2027-01-01T23:59:42Z", "2027-01-02T00:00:00Z"],
    ["*/10 8-18/2 * JAN,MAR MON-FRI", "UTC", "2027-01-01T08:50:00Z", "2027-01-01T10:00:00Z"],
    ["0 8,18 * * mon-fri", "Europe/Oslo", "2027-01-01T18:00:00Z", "2027-01-04T07:00:00Z"],
    ["0 0 29 FEB */7", "UTC", "2032-03-01T00:00:00Z", "2060-02-29T00:00:00Z"],
    ["0 0 29 2 *", "UTC", "2096-03-01T00:00:00Z", "2104-02-29T00:00:00Z"],
    ["0 0 15 * 7", "UTC", "2027-01-01T00:00:00Z", "2027-01-03T00:00:00Z"],
    ["0 0 15 * 7", "UTC", "2027-01-14T00:00:00Z", "2027-01-15T00:00:00Z"],
    ["@monthly", "Asia/Kathmandu", "2027-01-14T00:00:00Z", "2027-01-31T18:15:00Z"],
    ["30 2 * * SUN", "Europe/Oslo", "2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z"],
    ["30 2 * * Sun", "Europe/Oslo", "2026-03-28T00:00:00Z", "2026-04-05T00:30:00Z"],
  ] as const)
    assert.equal(
      nextRun(scheduleRule.parse({ cron, zone }), Date.parse(after)).getTime(),
      Date.parse(expected),
      cron,
    );
  for (const cron of [
    "0 0 31 FEB *",
    "0 0 31 APR,JUN *",
    "0 0 * foo *",
    "* 5-2 * * *",
    "* * * * FRI-MO",
    "@reboot",
    "*/5 * * * * echo",
    "*/30 * * * *\n",
    "0 0 * * * *",
    "1,,2 * * * *",
  ])
    assert.equal(scheduleRule.safeParse({ cron, zone: "UTC" }).success, false, cron);
});
