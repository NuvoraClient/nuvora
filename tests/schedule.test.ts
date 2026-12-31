import assert from "node:assert/strict";
import { test } from "node:test";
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
    "* * * * *",
    "0 24 * * *",
    "60 0 * * *",
    "0 4 * * 7",
    "0 4 * * 1,1",
    "0 4 * * * echo",
  ]) {
    assert.equal(scheduleRule.safeParse({ cron, zone: "UTC" }).success, false);
  }
  assert.equal(scheduleRule.safeParse({ cron: "0 4 * * *", zone: "Mars/Olympus" }).success, false);
});
