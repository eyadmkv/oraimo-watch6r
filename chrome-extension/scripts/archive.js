"use strict";

/* Pure helpers for the local day archive, the battery estimate and the resting heart-rate estimate.
 * Storage lives in dashboard.js; nothing here touches the browser. */

(function exposeArchive(global) {
  const pad = (n) => String(n).padStart(2, "0");

  /* Local calendar date "YYYY-MM-DD" for N days ago (calendar arithmetic, so DST cannot shift it). */
  function dateKey(daysAgo, now = new Date()) {
    const d = new Date(now.getFullYear(), now.getMonth(), now.getDate() - daysAgo);
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  }

  function parseKey(key) {
    const [y, m, d] = key.split("-").map(Number);
    return new Date(y, m - 1, d);
  }

  /* Merge known fields into one day. Missing values never overwrite saved ones.
   * Returns true only when something actually changed. */
  function mergeDay(archive, key, fields, savedEpoch) {
    const current = archive[key] || {};
    const next = { ...current };
    let changed = false;
    for (const [name, value] of Object.entries(fields)) {
      if (value === undefined || value === null) continue;
      if (JSON.stringify(current[name]) === JSON.stringify(value)) continue;
      next[name] = value;
      changed = true;
    }
    if (changed) {
      next.saved = savedEpoch;
      archive[key] = next;
    }
    return changed;
  }

  function prune(archive, keep = 120) {
    const keys = Object.keys(archive).sort().reverse();
    for (const key of keys.slice(keep)) delete archive[key];
  }

  /* Derived resting heart rate: the mean of the lowest 10% of the day's readings (at least 3),
   * and only when there are at least 12 readings. Returns { bpm, basis, of } or null. */
  function resting(slots, floor = 30) {
    const values = slots.filter((bpm) => bpm >= floor).sort((a, b) => a - b);
    if (values.length < 12) return null;
    const basis = Math.max(3, Math.ceil(values.length * 0.1));
    const sum = values.slice(0, basis).reduce((total, bpm) => total + bpm, 0);
    return { bpm: Math.round(sum / basis), basis, of: values.length };
  }

  /* Captured days within the last `range` days, newest first. Yesterday is 1; today is never archived. */
  function recent(archive, range, now = new Date()) {
    const rows = [];
    for (let ago = 1; ago <= range; ago++) {
      const key = dateKey(ago, now);
      if (archive[key]) rows.push({ key, daysAgo: ago, ...archive[key] });
    }
    return rows;
  }

  /* Goal hit-rate and average over captured days; the streak counts back from yesterday and
   * is null when yesterday was not captured (unknown is not zero). */
  function summarize(rows, archive, now = new Date()) {
    const withSteps = rows.filter((row) => row.steps !== undefined && row.steps !== null);
    const judged = withSteps.filter((row) => row.goal);
    const hit = judged.filter((row) => row.steps >= row.goal).length;
    const avg = withSteps.length
      ? Math.round(withSteps.reduce((total, row) => total + row.steps, 0) / withSteps.length)
      : null;

    let streak = null;
    const first = archive[dateKey(1, now)];
    if (first && first.steps != null && first.goal) {
      streak = 0;
      for (let ago = 1; ; ago++) {
        const entry = archive[dateKey(ago, now)];
        if (!entry || entry.steps == null || !entry.goal || entry.steps < entry.goal) break;
        streak += 1;
      }
    }
    return { captured: withSteps.length, judged: judged.length, hit, avg, streak };
  }

  /* Battery drain estimate from the latest discharge run (a rise in charge starts a new run).
   * Needs at least 3 hours and a 2-point drop. Returns { perDay, hoursLeft, lastT } or null. */
  function batteryEstimate(samples, nowEpoch = Date.now() / 1000) {
    if (!Array.isArray(samples) || samples.length < 2) return null;
    const sorted = samples.slice().sort((a, b) => a.t - b.t);
    let start = sorted.length - 1;
    while (start > 0 && sorted[start - 1].p >= sorted[start].p) start -= 1;
    const first = sorted[start];
    const last = sorted[sorted.length - 1];
    const hours = (last.t - first.t) / 3600;
    const drop = first.p - last.p;
    if (hours < 3 || drop < 2) return null;
    const perHour = drop / hours;
    const elapsed = Math.max(0, (nowEpoch - last.t) / 3600);
    return { perDay: perHour * 24, hoursLeft: Math.max(0, last.p / perHour - elapsed), lastT: last.t };
  }

  /* Sleep stages are start-of-stage markers { hour, minute, stage_name }. Each lasts until the next one;
   * the last marker has no end, so it is a boundary (the wake-up) and counts for no time.
   * Times past midnight roll over. Returns null when there is no span to chart. */
  function sleepNight(stages) {
    if (!Array.isArray(stages) || stages.length < 2) return null;
    const known = { sober: "awake", light: "light", restful: "restful", rem: "rem" };
    const marks = [];
    let offset = 0;
    let previous = -1;
    for (const stage of stages) {
      let minutes = stage.hour * 60 + stage.minute + offset;
      if (minutes < previous) { offset += 1440; minutes += 1440; }
      previous = minutes;
      marks.push({ stage: known[stage.stage_name] || String(stage.stage_name), start: minutes });
    }
    const startMinute = marks[0].start;
    const endMinute = marks[marks.length - 1].start;
    const total = endMinute - startMinute;
    if (total <= 0) return null;
    const segments = marks.map((mark, i) => ({
      stage: mark.stage,
      start: mark.start - startMinute,
      minutes: i + 1 < marks.length ? marks[i + 1].start - mark.start : 0,
    }));
    const totals = {};
    for (const segment of segments) totals[segment.stage] = (totals[segment.stage] || 0) + segment.minutes;
    return { startMinute, endMinute, total, segments, totals };
  }

  global.Watch6RArchive = { dateKey, parseKey, mergeDay, prune, resting, recent, summarize, batteryEstimate, sleepNight };
})(globalThis);
