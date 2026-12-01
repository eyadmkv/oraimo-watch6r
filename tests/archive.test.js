"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

const source = fs.readFileSync(
  path.join(__dirname, "..", "chrome-extension", "scripts", "archive.js"),
  "utf8",
);
const context = { Date };
vm.runInNewContext(source, context);
const A = context.Watch6RArchive;

// Noon avoids any midnight edge; the date is 14 Nov 2026.
const NOW = new Date(2026, 10, 14, 12, 0, 0);

test("date keys are local calendar days, including across a month end", () => {
  assert.equal(A.dateKey(1, NOW), "2026-11-13");
  assert.equal(A.dateKey(14, NOW), "2026-10-31");
});

test("merging fills fields, ignores missing ones and reports real changes only", () => {
  const archive = {};
  assert.equal(A.mergeDay(archive, "2026-11-13", { steps: 5000, goal: 8000, hr: null }, 1), true);
  assert.equal(A.mergeDay(archive, "2026-11-13", { steps: 5000, hr: null }, 2), false);
  assert.equal(A.mergeDay(archive, "2026-11-13", { steps: undefined, goal: null }, 3), false);
  assert.equal(archive["2026-11-13"].steps, 5000);
  assert.equal(archive["2026-11-13"].goal, 8000);
  assert.equal(archive["2026-11-13"].saved, 1);
  assert.equal(A.mergeDay(archive, "2026-11-13", { hr: { min: 50 } }, 4), true);
  assert.equal(archive["2026-11-13"].steps, 5000);
});

test("pruning keeps the newest days", () => {
  const archive = { "2026-01-01": {}, "2026-01-02": {}, "2026-01-03": {} };
  A.prune(archive, 2);
  assert.equal(Object.keys(archive).sort().join(","), "2026-01-02,2026-01-03");
});

test("resting heart rate needs enough readings and uses the lowest tenth", () => {
  assert.equal(A.resting([60, 62, 0, 0, 70]), null);
  const slots = [];
  for (let i = 0; i < 40; i++) slots.push(60 + i);   // 60..99
  slots.push(0, 0, 0);
  const result = A.resting(slots);
  assert.equal(result.of, 40);
  assert.equal(result.basis, 4);
  assert.equal(result.bpm, 62);   // mean of 60,61,62,63 = 61.5 -> 62
});

test("recent lists captured days only, newest first", () => {
  const archive = {
    "2026-11-13": { steps: 9000, goal: 8000 },
    "2026-11-11": { steps: 4000, goal: 8000 },
    "2026-10-01": { steps: 1, goal: 8000 },
  };
  const rows = A.recent(archive, 7, NOW);
  assert.equal(rows.map((row) => row.key).join(","), "2026-11-13,2026-11-11");
  assert.equal(rows[0].daysAgo, 1);
  assert.equal(rows[1].daysAgo, 3);
});

test("summary counts goal days, averages steps and walks the streak", () => {
  const archive = {
    "2026-11-13": { steps: 9000, goal: 8000 },
    "2026-11-12": { steps: 8000, goal: 8000 },
    "2026-11-11": { steps: 4000, goal: 8000 },
  };
  const sum = A.summarize(A.recent(archive, 7, NOW), archive, NOW);
  assert.equal(sum.captured, 3);
  assert.equal(sum.hit, 2);
  assert.equal(sum.judged, 3);
  assert.equal(sum.avg, 7000);
  assert.equal(sum.streak, 2);
});

test("the streak is unknown, not zero, when yesterday was not captured", () => {
  const archive = { "2026-11-12": { steps: 9000, goal: 8000 } };
  assert.equal(A.summarize(A.recent(archive, 7, NOW), archive, NOW).streak, null);
  assert.equal(A.summarize([], {}, NOW).avg, null);
});

test("battery estimate follows the latest discharge run and ignores earlier charging", () => {
  const h = 3600;
  const samples = [
    { t: 0, p: 30 },
    { t: 1 * h, p: 100 },          // charged
    { t: 25 * h, p: 88 },          // 12 points in 24 h = 12 %/day
    { t: 49 * h, p: 76 },
  ];
  const est = A.batteryEstimate(samples, 49 * h);
  assert.equal(Math.round(est.perDay * 10) / 10, 12);
  assert.equal(Math.round(est.hoursLeft / 24 * 10) / 10, 6.3);   // 76 / 12 = 6.33 days
});

test("battery estimate time passes since the last reading and refuses thin data", () => {
  const h = 3600;
  const samples = [{ t: 0, p: 90 }, { t: 24 * h, p: 78 }];
  const later = A.batteryEstimate(samples, 48 * h);
  assert.equal(Math.round(later.hoursLeft), 132);   // 78 / 0.5 per hour = 156 h, minus 24 h elapsed
  assert.equal(A.batteryEstimate([{ t: 0, p: 90 }], 0), null);
  assert.equal(A.batteryEstimate([{ t: 0, p: 90 }, { t: 1 * h, p: 90 }], h), null);   // under 3 hours
  assert.equal(A.batteryEstimate([{ t: 0, p: 90 }, { t: 10 * h, p: 90 }], 10 * h), null);   // no drop yet
});

test("a night is the gaps between stage markers, and the last marker is the wake-up boundary", () => {
  const night = A.sleepNight([
    { hour: 3, minute: 16, stage_name: "light" },
    { hour: 4, minute: 3, stage_name: "restful" },
    { hour: 4, minute: 50, stage_name: "rem" },
    { hour: 5, minute: 0, stage_name: "light" },
    { hour: 11, minute: 32, stage_name: "sober" },
  ]);
  assert.equal(night.total, 496);
  assert.equal(night.totals.light, 47 + 392);
  assert.equal(night.totals.restful, 47);
  assert.equal(night.totals.rem, 10);
  assert.equal(night.totals.awake, 0);
  assert.equal(night.segments[4].minutes, 0);
  assert.equal(night.segments[1].start, 47);
});

test("a night that crosses midnight keeps counting forward", () => {
  const night = A.sleepNight([
    { hour: 23, minute: 30, stage_name: "light" },
    { hour: 0, minute: 30, stage_name: "restful" },
    { hour: 6, minute: 0, stage_name: "sober" },
  ]);
  assert.equal(night.total, 390);
  assert.equal(night.totals.light, 60);
  assert.equal(night.endMinute, 1440 + 360);
});

test("one marker, or no span, is not a chartable night", () => {
  assert.equal(A.sleepNight([{ hour: 3, minute: 0, stage_name: "light" }]), null);
  assert.equal(A.sleepNight(null), null);
  assert.equal(A.sleepNight([{ hour: 3, minute: 0, stage_name: "light" }, { hour: 3, minute: 0, stage_name: "sober" }]), null);
});
