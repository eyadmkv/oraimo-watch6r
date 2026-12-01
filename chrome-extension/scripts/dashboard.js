/* Oraimo Watch 6R new-tab dashboard.
 * Polls the local Python bridge (127.0.0.1) and renders live and historical data.
 * Data-integrity rules:
 *  - an unavailable measurement renders as "—" and is never shown as zero;
 *  - readings older than STALE_S are dimmed;
 *  - provisional interpretations are labelled as provisional;
 *  - unknown bytes appear verbatim in the raw feed only.
 */

"use strict";

const DEFAULT_PORT = 8765;
const POLL_MS = 5000;
const HISTORY_POLL_MS = 5 * 60 * 1000;
const STALE_S = 120;
const RECENT_HR_LIMIT = 4;
const HR_FLOOR = 40;
const HR_CEIL = 180;
const SLOTS = 288;      // five-minute slots in a day
const SLOT_MIN = 5;
const BAD_TOKEN = "unauthorized — check the bridge token in settings";
const SVG_NS = "http://www.w3.org/2000/svg";
const FEE1 = "0000fee1-0000-1000-8000-00805f9b34fb";
const FEA1 = "0000fea1-0000-1000-8000-00805f9b34fb";
const Archive = globalThis.Watch6RArchive;   // scripts/archive.js

const state = {
  token: "",
  port: DEFAULT_PORT,
  online: false,
  lastError: null,
  snapshot: null,
  history: null,
  recentHr: [],          // {bpm, epoch}, newest first
  dayKey: null,
  diagTimer: null,
  diagLatest: null,
  diagPackets: [],
  diagSelectedKey: null,
  scrub: {},             // per day row: { slot, pinned }, so a pin survives a redraw
  archive: {},           // "YYYY-MM-DD" -> finished-day summary, mirrored in chrome.storage.local
  battery: [],           // { t, p } samples, newest last, mirrored in chrome.storage.local
  range: 7,              // days shown in Recent days
  weather: null,         // { at, data }
  weatherBusy: false,
  sleepScrub: { minute: null, pinned: false },   // survives the 5-minute redraw while pinned
};

/* ---------- small helpers ---------- */

const $ = (id) => document.getElementById(id);
const text = (id, value) => { const node = $(id); if (node) node.textContent = value; };
const pad = (n) => String(n).padStart(2, "0");

/* 12-hour time: 0 -> 12 AM, 13 -> 1 PM. Seconds are optional. */
function fmt12(hours, minutes, seconds) {
  const suffix = hours % 24 >= 12 ? "PM" : "AM";
  const h12 = hours % 12 || 12;
  const secs = seconds === undefined ? "" : `:${pad(seconds)}`;
  return `${h12}:${pad(minutes)}${secs} ${suffix}`;
}
function fmtHourLabel(hours) {
  return `${hours % 12 || 12} ${hours % 24 >= 12 ? "PM" : "AM"}`;
}

function make(tag, className, content) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (content !== undefined) node.textContent = content;
  return node;
}

function fmtInt(value) {
  return value === null || value === undefined ? "—" : Number(value).toLocaleString("en-US");
}
function fmtKm(metres) {
  return metres === null || metres === undefined ? "—" : `${(metres / 1000).toFixed(2)} km`;
}
function fmtKcal(value) {
  return value === null || value === undefined ? "—" : `${fmtInt(value)} kcal`;
}
function fmtClock(epoch) {
  const d = new Date(epoch * 1000);
  return Number.isNaN(d.getTime()) ? "—" : fmt12(d.getHours(), d.getMinutes());
}
function fmtTime(isoOrEpoch) {
  if (!isoOrEpoch) return "—";
  const d = typeof isoOrEpoch === "number" ? new Date(isoOrEpoch * 1000) : new Date(isoOrEpoch);
  if (Number.isNaN(d.getTime())) return "—";
  return fmt12(d.getHours(), d.getMinutes(), d.getSeconds());
}
function ageSeconds(stamp) {
  if (!stamp || !stamp.epoch) return null;
  return Math.max(0, Date.now() / 1000 - stamp.epoch);
}
function slotLabel(slot) {
  const minutes = slot * SLOT_MIN;
  return fmt12(Math.floor(minutes / 60), minutes % 60);
}
function isoWeek(date) {
  const t = new Date(Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()));
  t.setUTCDate(t.getUTCDate() + 4 - (t.getUTCDay() || 7));
  const yearStart = new Date(Date.UTC(t.getUTCFullYear(), 0, 1));
  return Math.ceil(((t - yearStart) / 86400000 + 1) / 7);
}

/* A changed numeral gets a short highlighter wash: motion that reports state. */
function setNumber(id, value) {
  const node = $(id);
  if (!node) return;
  const previous = node.textContent;
  node.textContent = value;
  node.classList.toggle("is-empty", value === "—");
  if (previous !== value && previous !== "—" && value !== "—") {
    node.classList.remove("mark");
    void node.offsetWidth;
    node.classList.add("mark");
  }
}

/* ---------- bridge API ---------- */

async function api(path, options = {}) {
  const headers = { "X-Oraimo-Token": state.token, ...(options.headers || {}) };
  let response;
  try {
    response = await fetch(`http://127.0.0.1:${state.port}${path}`, { ...options, headers });
  } catch (err) {
    state.online = false;
    state.lastError = "bridge unreachable";
    throw err;
  }
  state.online = true;
  state.lastError = null;
  const payload = await response.json().catch(() => null);
  if (response.status === 401) {
    state.lastError = BAD_TOKEN;
    throw new Error(state.lastError);
  }
  if (!response.ok || !payload || payload.ok !== true) {
    state.lastError = payload && payload.error ? payload.error : `HTTP ${response.status}`;
    throw new Error(state.lastError);
  }
  return payload;
}

/* ---------- connection and status ---------- */

const STATUS_LABELS = {
  connected: ["on", "Connected"],
  connecting: ["warn", "Connecting…"],
  scanning: ["warn", "Scanning…"],
  "no-watch-found": ["off", "Watch not found"],
  reconnecting: ["warn", "Reconnecting…"],
  error: ["off", "Connection error"],
  stopped: ["off", "Bridge stopped"],
};

function setConnection(kind, label) {
  $("connection-dot").className = `dot dot-${kind}`;
  text("connection-label", label);
}

function renderStatus(status) {
  const [kind, label] = STATUS_LABELS[status.state] || ["off", String(status.state)];
  setConnection(kind, label);
  text("dv-name", status.watch_name || "—");
  text("dv-address", status.watch_address || "—");
  const detail = status.state === "error" || status.state === "no-watch-found"
    ? (status.detail || status.last_error)
    : "";
  text("dv-state", detail ? `${label}: ${detail}` : label);
  text("dv-since", status.state === "connected" && status.connected_since ? fmtClock(status.connected_since.epoch) : "—");
  text("bridge-version", status.bridge_version ? `bridge ${status.bridge_version}` : "");
  $("reconnect-btn").disabled = false;
}

/* ---------- live snapshot ---------- */

function renderSnapshot(snapshot) {
  state.snapshot = snapshot;
  const notifyAge = ageSeconds(snapshot.last_notification_at);
  const stale = notifyAge !== null && notifyAge > STALE_S;

  setNumber("ov-steps", fmtInt(snapshot.steps));
  $("ov-steps").classList.toggle("stale", snapshot.steps !== null && stale);
  text("ov-steps-src", snapshot.steps_source
    ? `${stale ? "last seen" : "live"} · ${snapshot.steps_source}`
    : "awaiting the watch");
  setNumber("ov-distance", fmtKm(snapshot.distance_m));
  setNumber("ov-calories", fmtKcal(snapshot.calories_kcal));
  $("ov-distance").classList.toggle("stale", snapshot.distance_m !== null && stale);
  $("ov-calories").classList.toggle("stale", snapshot.calories_kcal !== null && stale);

  text("dv-packet", snapshot.last_notification_at ? fmtTime(snapshot.last_notification_at.epoch) : "none yet");
  recordBattery(snapshot);
  renderSteps();
  renderBattery();
  renderHeart();
  text("last-sync", `synced ${fmtClock(Date.now() / 1000)}`);
}

/* Steps read against the goal on a measured ruler. */
function niceTick(max) {
  return max <= 4000 ? 500 : max <= 12000 ? 1000 : 2000;
}
function tickText(value) {
  if (value === 0) return "0";
  return value % 1000 === 0 ? `${value / 1000}k` : `${(value / 1000).toFixed(1)}k`;
}

function renderSteps() {
  const snap = state.snapshot || {};
  const hist = state.history || {};
  const steps = snap.steps === undefined ? null : snap.steps;
  const goal = snap.step_goal ?? hist.step_goal ?? null;
  const pastActivity = hist.past_activity || {};
  const past = [["Yesterday", pastActivity["1"]], ["2 days ago", pastActivity["2"]]]
    .filter(([, entry]) => entry && entry.steps !== null && entry.steps !== undefined);

  const values = [goal, steps, ...past.map(([, entry]) => entry.steps)]
    .filter((v) => v !== null && v !== undefined);
  const highest = values.length ? Math.max(...values) : 8000;
  const tick = niceTick(highest);
  const scale = Math.max(tick * 2, Math.ceil(highest / tick) * tick);
  const at = (v) => (Math.min(v, scale) / scale) * 100;

  $("goal-bar").style.width = steps === null ? "0%" : `${at(steps)}%`;

  const marks = $("ruler-marks");
  marks.textContent = "";
  for (let v = 0; v <= scale; v += tick) {
    const t = make("div", "tick");
    t.style.left = `${at(v)}%`;
    const label = make("div", "tick-label", tickText(v));
    label.style.left = `${at(v)}%`;
    marks.append(t, label);
  }
  if (goal) {
    const g = make("div", "goal-mark");
    g.style.left = `${at(goal)}%`;
    marks.appendChild(g);
  }
  for (const [label, entry] of past) {
    const ghost = make("div", "ghost");
    ghost.style.left = `${at(entry.steps)}%`;
    ghost.title = `${label}: ${fmtInt(entry.steps)} steps`;
    marks.appendChild(ghost);
  }
  if (steps !== null) {
    const f = at(steps) / 100;
    const flag = make("div", `flag${f < 0.06 ? " flag-start" : f > 0.94 ? " flag-end" : ""}`, "Today");
    flag.style.left = `${at(steps)}%`;
    marks.appendChild(flag);
  }

  const legend = $("ruler-legend");
  legend.textContent = "";
  if (goal) {
    const li = make("li");
    li.append(make("i", "sw sw-goal"), document.createTextNode(`Goal ${fmtInt(goal)}`));
    legend.appendChild(li);
  }
  for (const [label, entry] of past) {
    const li = make("li");
    li.append(make("i", "sw sw-ghost"), document.createTextNode(`${label} ${fmtInt(entry.steps)}`));
    legend.appendChild(li);
  }

  if (steps !== null && goal) text("ov-goal-text", `of ${fmtInt(goal)} · ${Math.round((steps / goal) * 100)}%`);
  else if (goal) text("ov-goal-text", `goal ${fmtInt(goal)} · waiting for today’s count`);
  else text("ov-goal-text", "goal unavailable");

  const parts = [steps === null ? "No step count yet today" : `${fmtInt(steps)} steps today`];
  if (goal) parts.push(`goal ${fmtInt(goal)}`);
  for (const [label, entry] of past) parts.push(`${label} ${fmtInt(entry.steps)}`);
  $("steps-ruler").setAttribute("aria-label", parts.join(", "));
}

function renderBattery() {
  const snap = state.snapshot || {};
  const info = state.history && state.history.device_info;
  let percent = snap.battery_percent === undefined ? null : snap.battery_percent;
  let note = "";
  if (percent !== null) {
    note = snap.battery_received_at ? `read ${fmtClock(snap.battery_received_at.epoch)}` : "";
  } else if (info && info.battery_percent !== null && info.battery_percent !== undefined) {
    percent = info.battery_percent;
    note = "read when the watch connected";
  }
  setNumber("ov-battery", percent === null ? "—" : `${percent}%`);
  text("ov-battery-age", percent === null ? "never read" : note);

  const cells = $("battery-cells");
  const filled = percent === null ? 0 : Math.max(percent > 0 ? 1 : 0, Math.round(percent / 10));
  [...cells.children].forEach((cell, i) => cell.classList.toggle("on", i < filled));
  cells.classList.toggle("low", percent !== null && percent <= 20);
  cells.setAttribute("aria-label", percent === null ? "Battery level unknown" : `Battery ${percent} percent`);
  renderBatteryTrend();
}

/* ---------- heart rate ---------- */

const hrPct = (bpm) => ((Math.min(HR_CEIL, Math.max(HR_FLOOR, bpm)) - HR_FLOOR) / (HR_CEIL - HR_FLOOR)) * 100;

/* Five-minute slots for one day, from the watch's 72-sample history blocks. */
function daySamples(daysAgo) {
  const blocks = ((state.history && state.history.heart_rate_history) || []).filter((b) => b.days_ago === daysAgo);
  if (!blocks.length) return null;
  const slots = new Array(SLOTS).fill(0);
  for (const block of blocks) {
    (block.samples_bpm || []).forEach((bpm, i) => {
      const slot = block.start_hour * 12 + i;
      if (slot >= 0 && slot < SLOTS) slots[slot] = bpm;
    });
  }
  return slots;
}

function sampleStats(slots) {
  let min = Infinity, max = -Infinity, sum = 0, count = 0, last = -1;
  slots.forEach((bpm, i) => {
    if (bpm > 0) { count += 1; sum += bpm; min = Math.min(min, bpm); max = Math.max(max, bpm); last = i; }
  });
  return count ? { min, max, count, avg: sum / count, last } : null;
}

function renderHeart() {
  const snap = state.snapshot || {};
  const hr = snap.heart_rate_bpm === undefined ? null : snap.heart_rate_bpm;
  const age = ageSeconds(snap.heart_rate_received_at);
  const live = hr !== null && age !== null && age <= STALE_S;

  setNumber("hr-current", live ? String(hr) : "—");
  text("hr-status", live ? `live · ${fmtTime(snap.heart_rate_received_at.epoch)}` : "not measuring");
  if (live) {
    const epoch = snap.heart_rate_received_at.epoch;
    if (!state.recentHr.length || state.recentHr[0].epoch !== epoch) {
      state.recentHr.unshift({ bpm: hr, epoch });
      state.recentHr.length = Math.min(state.recentHr.length, RECENT_HR_LIMIT);
    }
  }

  const today = daySamples(0);
  const stats = today && sampleStats(today);
  if (live) text("hr-note", "Reading from the watch now.");
  else if (stats) text("hr-note", `Last stored reading ${today[stats.last]} bpm at ${slotLabel(stats.last)}. Start a measurement on the watch to see live values.`);
  else text("hr-note", "No stored readings today yet. Start a measurement on the watch to see live values.");

  const span = $("hr-span");
  if (stats) {
    const lo = hrPct(stats.min);
    const hi = hrPct(stats.max);
    span.style.left = `${lo}%`;
    span.style.width = `${Math.max(hi - lo, 1.5)}%`;
    span.classList.add("on");
    const line = $("hr-today");
    line.textContent = "";
    line.append(
      make("b", "", `Today ${stats.min}–${stats.max} bpm`),
      make("span", "", `average ${Math.round(stats.avg)} · ${stats.count} ${stats.count === 1 ? "reading" : "readings"}`),
    );
    $("hr-range").setAttribute("aria-label", `Today’s heart rate ranged from ${stats.min} to ${stats.max} bpm`);
  } else {
    span.classList.remove("on");
    text("hr-today", "Today: no readings yet");
    $("hr-range").setAttribute("aria-label", "No heart-rate readings yet today");
  }

  const restingNode = $("hr-resting");
  const rest = today ? Archive.resting(today) : null;
  restingNode.hidden = !rest;
  if (rest) restingNode.textContent = `Resting ≈ ${rest.bpm} bpm · derived from the lowest ${rest.basis} of today’s ${rest.of} readings`;

  const list = $("hr-recent");
  list.textContent = "";
  for (const reading of state.recentHr) {
    const li = make("li");
    li.append(make("span", "", fmtTime(reading.epoch)), make("b", "", `${reading.bpm} bpm`));
    list.appendChild(li);
  }
}

/* ---------- the ruled day ---------- */

function svgRect(x, y, w, h) {
  const rect = document.createElementNS(SVG_NS, "rect");
  rect.setAttribute("x", x.toFixed(2));
  rect.setAttribute("y", y.toFixed(2));
  rect.setAttribute("width", w);
  rect.setAttribute("height", h.toFixed(2));
  return rect;
}

/* ---------- reading the day: scrub, pin, keyboard ---------- */

const SLOTS_PER_HOUR = 60 / SLOT_MIN;
const clampSlot = (s) => Math.max(0, Math.min(SLOTS - 1, s));
const hourSpan = (h) => `${fmtHourLabel(h)}–${fmtHourLabel(h + 1)}`;

function nowSlot() {
  const n = new Date();
  return clampSlot(Math.floor((n.getHours() * 60 + n.getMinutes()) / SLOT_MIN));
}

/* The readout under a plot: idle hint, or time + heart rate + that hour's steps. */
function buildReadout() {
  const box = make("div", "day-readout");
  const values = make("p", "readout-values");
  const hint = make("span", "readout-hint", "Move across the day to read it five minutes at a time. Click to pin.");
  const time = make("b", "readout-time");
  const item = (swatch, withSub) => {
    const wrap = make("span", "readout-item");
    const main = make("b");
    wrap.append(make("i", `sw ${swatch}`), main);
    const sub = withSub ? make("span") : null;
    if (sub) wrap.appendChild(sub);
    return { wrap, main, sub };
  };
  const heart = item("sw-heart", false);
  const steps = item("sw-steps", true);
  steps.wrap.appendChild(make("span", "badge", "provisional"));
  const note = make("span", "", "Still to come");
  const pin = make("span", "badge badge-pin", "Pinned");
  values.append(hint, time, heart.wrap, steps.wrap, note, pin);
  const jumps = make("div", "readout-jumps");
  box.append(values, jumps);
  return { box, hint, time, heart, steps, note, pin, jumps };
}

function attachScrub({ daysAgo, plot, ui, slots, hourly, bars, laneBars, stats }) {
  const hasLane = Array.isArray(hourly) && hourly.length === 24;
  const mem = state.scrub[daysAgo] || (state.scrub[daysAgo] = { slot: null, pinned: false });
  if (!mem.pinned) mem.slot = null;      // a hover does not survive a redraw; a pin does
  let litBar = null;
  let litLane = null;
  let down = null;

  const startSlot = () => (stats ? stats.last : daysAgo === 0 ? nowSlot() : 0);
  const slotAt = (clientX) => {
    const rect = plot.getBoundingClientRect();
    return clampSlot(Math.floor(((clientX - rect.left - plot.clientLeft) / plot.clientWidth) * SLOTS));
  };

  function moveTo(slot, pinned) {
    if (slot === mem.slot && pinned === mem.pinned) return;
    mem.slot = slot;
    mem.pinned = pinned;
    paint();
  }

  function paint() {
    const { slot, pinned } = mem;
    const active = slot !== null;
    if (litBar) litBar.classList.remove("on");
    if (litLane) litLane.classList.remove("on");
    litBar = litLane = null;

    plot.classList.toggle("scrubbing", active);
    plot.classList.toggle("pinned", active && pinned);
    ui.box.setAttribute("aria-live", active && pinned ? "polite" : "off");
    ui.hint.hidden = active;
    for (const el of [ui.time, ui.heart.wrap, ui.steps.wrap, ui.note, ui.pin]) el.hidden = true;

    if (!active) {
      plot.classList.remove("has-reading");
      plot.setAttribute("aria-valuenow", String(startSlot()));
      plot.setAttribute("aria-valuetext", "Nothing selected. Press an arrow key to read the day.");
      return;
    }

    const hour = Math.floor(slot / SLOTS_PER_HOUR);
    const bpm = slots ? slots[slot] : 0;
    const future = daysAgo === 0 && slot > nowSlot();
    const when = slotLabel(slot);
    const spoken = [when];

    plot.style.setProperty("--cur", ((slot + 0.5) / SLOTS).toFixed(5));
    plot.style.setProperty("--hour", String(hour));
    ui.time.hidden = false;
    ui.time.textContent = when;
    ui.pin.hidden = !pinned;

    if (future) {
      ui.note.hidden = false;
      plot.classList.remove("has-reading");
      spoken.push("still to come");
    } else {
      const reading = bpm > 0;
      ui.heart.wrap.hidden = false;
      ui.heart.main.textContent = reading ? `${bpm} bpm` : "no reading";
      ui.heart.main.classList.toggle("is-empty", !reading);
      plot.classList.toggle("has-reading", reading);
      spoken.push(reading ? `${bpm} bpm` : "no heart rate reading");
      if (reading) {
        plot.style.setProperty("--y", ((4 + (hrPct(bpm) / 100) * 96) / 100).toFixed(4));
        litBar = bars[slot] || null;
      }
      if (hasLane) {
        const value = hourly[hour];
        const known = value !== null && value !== undefined;
        ui.steps.wrap.hidden = false;
        ui.steps.main.textContent = known ? `${fmtInt(value)} steps` : "—";
        ui.steps.main.classList.toggle("is-empty", !known);
        ui.steps.sub.textContent = hourSpan(hour);
        spoken.push(known ? `${fmtInt(value)} steps, ${hourSpan(hour)}, provisional` : `no step count for ${hourSpan(hour)}`);
      }
    }
    if (hasLane) litLane = laneBars[hour] || null;
    if (litBar) litBar.classList.add("on");
    if (litLane) litLane.classList.add("on");

    plot.setAttribute("aria-valuenow", String(slot));
    plot.setAttribute("aria-valuetext", spoken.join(", "));
  }

  /* Jump buttons pin the cursor on the moments worth reading. */
  const addJump = (key, label, slot, title) => {
    const btn = make("button", "btn btn-sm", label);
    btn.type = "button";
    btn.title = title;
    btn.dataset.focusKey = `jump-${daysAgo}-${key}`;
    btn.addEventListener("click", () => moveTo(slot, true));
    ui.jumps.appendChild(btn);
  };
  if (stats && slots) {
    const at = slots.indexOf(stats.max);
    addJump("hr", "Highest heart rate", at, `Pin ${stats.max} bpm at ${slotLabel(at)}`);
  }
  if (hasLane) {
    const peak = Math.max(...hourly);
    if (peak > 0) {
      const h = hourly.indexOf(peak);
      addJump("steps", "Busiest hour", h * SLOTS_PER_HOUR, `Pin ${hourSpan(h)}: ${fmtInt(peak)} steps (provisional)`);
    }
  }

  /* Pointer and touch: hover scrubs, press or drag moves, release pins, pressing the pin again lets go. */
  plot.addEventListener("pointermove", (e) => {
    if (down || !mem.pinned) moveTo(slotAt(e.clientX), mem.pinned);
  });
  plot.addEventListener("pointerleave", () => {
    if (!down && !mem.pinned) moveTo(null, false);
  });
  plot.addEventListener("pointerdown", (e) => {
    if (e.button !== 0) return;
    const slot = slotAt(e.clientX);
    down = { slot, wasPinned: mem.pinned && mem.slot === slot };
    plot.setPointerCapture(e.pointerId);
    moveTo(slot, mem.pinned);
  });
  plot.addEventListener("pointerup", (e) => {
    if (!down) return;
    const slot = slotAt(e.clientX);
    const letGo = down.wasPinned && slot === down.slot;
    down = null;
    moveTo(slot, !letGo);
  });
  plot.addEventListener("pointercancel", () => { down = null; });

  /* Keyboard: arrows read five minutes, Shift reads an hour, Home and End go to the ends, Esc clears. */
  plot.addEventListener("keydown", (e) => {
    if (e.altKey || e.ctrlKey || e.metaKey) return;
    if (e.key === "Escape") {
      if (mem.slot === null) return;
      e.preventDefault();
      moveTo(null, false);
      return;
    }
    const step = e.shiftKey ? SLOTS_PER_HOUR : 1;
    let next;
    if (e.key === "ArrowRight") next = mem.slot === null ? startSlot() : mem.slot + step;
    else if (e.key === "ArrowLeft") next = mem.slot === null ? startSlot() : mem.slot - step;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = daysAgo === 0 ? nowSlot() : SLOTS - 1;
    else return;
    e.preventDefault();
    moveTo(clampSlot(next), true);
  });
  plot.addEventListener("focus", () => {
    if (mem.slot === null && plot.matches(":focus-visible")) moveTo(startSlot(), true);
  });

  paint();
}

function buildDayRow(label, daysAgo, hourly) {
  const slots = daySamples(daysAgo);
  const stats = slots && sampleStats(slots);
  const row = make("div", "day-row");

  const gutter = make("div", "day-gutter");
  gutter.append(make("h3", "", label));
  gutter.append(make("p", "", stats ? `${stats.min}–${stats.max} bpm` : "no readings"));
  if (stats) gutter.append(make("p", "", `${stats.count} readings`));

  const hasLane = Array.isArray(hourly) && hourly.length === 24;
  const main = make("div", "day-main");
  const plot = make("div", `day-plot${daysAgo > 0 ? " past" : ""}${hasLane ? " has-steps" : ""}`);
  plot.dataset.daysAgo = String(daysAgo);
  const summary = stats
    ? `${label}: heart rate between ${stats.min} and ${stats.max} bpm across ${stats.count} readings`
    : `${label}: no heart-rate readings`;
  plot.setAttribute("role", "img");
  plot.setAttribute("aria-label", summary);

  const bars = [];       // heart-rate rect by five-minute slot
  const laneBars = [];   // steps bar by hour
  plot.appendChild(make("div", "hour-band"));   // first, so it sits behind the bars

  if (!slots) {
    plot.appendChild(make("div", "plot-empty", "No heart-rate history came back for this day."));
  } else {
    const svg = document.createElementNS(SVG_NS, "svg");
    svg.setAttribute("class", "hr-bars");
    svg.setAttribute("viewBox", "0 0 288 100");
    svg.setAttribute("preserveAspectRatio", "none");
    slots.forEach((bpm, i) => {
      if (bpm <= 0) return;
      const h = 4 + (hrPct(bpm) / 100) * 96;
      const rect = svgRect(i + 0.14, 100 - h, 0.72, h);
      bars[i] = rect;
      svg.appendChild(rect);
    });
    plot.appendChild(svg);
  }

  if (hasLane) {
    const lane = make("div", "steps-lane");
    const peak = Math.max(...hourly);
    hourly.forEach((value, hour) => {
      const bar = make("i");
      bar.style.height = value > 0 && peak > 0 ? `${Math.max(8, (value / peak) * 100)}%` : "0";
      laneBars[hour] = bar;
      lane.appendChild(bar);
    });
    plot.appendChild(lane);
  }

  if (daysAgo === 0) {
    plot.append(make("div", "future"), make("div", "now-line"), make("div", "now-flag"));
  }
  plot.append(make("div", "cursor"), make("div", "cursor-dot"));
  main.appendChild(plot);

  if (slots || hasLane) {
    const ui = buildReadout();
    main.appendChild(ui.box);
    plot.setAttribute("role", "slider");
    plot.setAttribute("tabindex", "0");
    plot.setAttribute("aria-orientation", "horizontal");
    plot.setAttribute("aria-valuemin", "0");
    plot.setAttribute("aria-valuemax", String(SLOTS - 1));
    plot.setAttribute("aria-label", `${summary}. Left and right arrows read five minutes, Shift moves by the hour, Escape clears.`);
    plot.dataset.focusKey = `plot-${daysAgo}`;
    attachScrub({ daysAgo, plot, ui, slots, hourly, bars, laneBars, stats });
  }

  row.append(gutter, main);
  return row;
}

function renderDay() {
  const axis = $("day-axis");
  if (!axis.childElementCount) {
    for (let h = 0; h <= 24; h += 3) {
      const mark = make("span", "", fmtHourLabel(h));
      mark.style.setProperty("--h", h);
      axis.appendChild(mark);
    }
  }
  const hist = state.history || {};
  const hourly = hist.hourly_activity && hist.hourly_activity.day_index === 0
    ? hist.hourly_activity.steps_by_bucket
    : null;
  const rows = $("day-rows");
  // A redraw (every history poll) must not drop keyboard focus or a pinned cursor.
  const focusKey = document.activeElement && document.activeElement.dataset
    ? document.activeElement.dataset.focusKey
    : null;
  rows.textContent = "";
  rows.append(buildDayRow("Today", 0, hourly), buildDayRow("Yesterday", 1, null));
  if (focusKey) {
    const again = [...rows.querySelectorAll("[data-focus-key]")].find((n) => n.dataset.focusKey === focusKey);
    if (again) again.focus({ preventScroll: true });
  }
  updateNow();
}

function updateNow() {
  const plot = document.querySelector(".day-plot:not(.past)");
  if (!plot) return;
  const now = new Date();
  const fraction = (now.getHours() * 60 + now.getMinutes()) / 1440;
  plot.style.setProperty("--now", fraction.toFixed(4));
  const flag = plot.querySelector(".now-flag");
  if (flag) {
    flag.textContent = `now ${fmt12(now.getHours(), now.getMinutes())}`;
    flag.classList.toggle("end", fraction > 0.82);
  }
}

/* ---------- history ---------- */

function goalCell(steps, goal) {
  const cell = make("td");
  if (!goal || steps === null || steps === undefined) {
    cell.textContent = "—";
    return cell;
  }
  const wrap = make("div", "gcell");
  const bar = make("span", "gbar");
  const fill = make("i");
  fill.style.width = `${Math.min(100, (steps / goal) * 100)}%`;
  bar.appendChild(fill);
  wrap.append(bar, make("span", "gpct", `${Math.round((steps / goal) * 100)}%`));
  cell.appendChild(wrap);
  return cell;
}

function dayLabel(row) {
  if (row.daysAgo === 1) return "Yesterday";
  if (row.daysAgo === 2) return "2 days ago";
  return Archive.parseKey(row.key).toLocaleDateString([], { weekday: "short", day: "numeric", month: "short" });
}

/* Recent days come from the local archive, so the table can reach back further than the watch can. */
function renderRecentDays() {
  const body = $("history-activity");
  body.textContent = "";
  const rows = Archive.recent(state.archive, state.range);
  const sum = Archive.summarize(rows, state.archive);

  const set = (id, value) => { text(id, value); $(id).classList.toggle("is-empty", value === "—"); };
  set("sum-goal", sum.judged ? `${sum.hit} of ${sum.judged} days` : "—");
  set("sum-streak", sum.streak === null ? "—" : `${sum.streak} ${sum.streak === 1 ? "day" : "days"}`);
  set("sum-avg", sum.avg === null ? "—" : `${fmtInt(sum.avg)} steps`);

  for (const row of rows) {
    const resting = row.hr && row.hr.resting !== null && row.hr.resting !== undefined ? `${row.hr.resting} bpm` : "—";
    const tr = make("tr");
    tr.append(
      make("td", "", dayLabel(row)),
      make("td", "r", fmtInt(row.steps)),
      make("td", "r", fmtKm(row.distance_m)),
      make("td", "r", fmtKcal(row.calories_kcal)),
      make("td", "r", resting),
      goalCell(row.steps, row.goal),
    );
    body.appendChild(tr);
  }
  if (!rows.length) {
    const tr = make("tr", "empty");
    const td = make("td", "", "No finished day has been saved yet.");
    td.colSpan = 6;
    tr.appendChild(td);
    body.appendChild(tr);
  }
  text("archive-note", rows.length >= state.range
    ? `All ${state.range} days are saved.`
    : `${rows.length} of ${state.range} days saved. Open a tab at least every two days so none are missed.`);
}

/* ---------- local archive, battery samples, weather ---------- */

const WEATHER_TTL_MS = 15 * 60 * 1000;
const BATTERY_KEEP_S = 21 * 86400;

const hasStore = () => typeof chrome !== "undefined" && chrome.storage && chrome.storage.local;
const storeGet = (defaults) => new Promise((resolve) => (hasStore() ? chrome.storage.local.get(defaults, resolve) : resolve(defaults)));
const storeSet = (items) => new Promise((resolve) => (hasStore() ? chrome.storage.local.set(items, resolve) : resolve()));

async function loadLocalData() {
  const items = await storeGet({ archiveDays: {}, batterySamples: [] });
  state.archive = items.archiveDays || {};
  state.battery = Array.isArray(items.batterySamples) ? items.batterySamples : [];
}

/* Finished days (yesterday and the day before) are saved the first time the watch reports them.
 * Today is never archived: its live numbers are provisional. The goal is kept as it was that day. */
function archiveHistory() {
  const hist = state.history || {};
  const goal = (state.snapshot && state.snapshot.step_goal) ?? hist.step_goal ?? null;
  const past = hist.past_activity || {};
  let changed = false;
  for (const daysAgo of [1, 2]) {
    const key = Archive.dateKey(daysAgo);
    const entry = past[String(daysAgo)];
    const slots = daySamples(daysAgo);
    const stats = slots && sampleStats(slots);
    const fields = {};
    if (entry && entry.steps !== null && entry.steps !== undefined) {
      fields.steps = entry.steps;
      fields.distance_m = entry.distance_m;
      fields.calories_kcal = entry.calories_kcal;
      if (!(state.archive[key] && state.archive[key].goal)) fields.goal = goal;
    }
    if (stats) {
      const rest = Archive.resting(slots);
      fields.hr = { min: stats.min, max: stats.max, avg: Math.round(stats.avg), count: stats.count, resting: rest ? rest.bpm : null };
    }
    if (Archive.mergeDay(state.archive, key, fields, Math.floor(Date.now() / 1000))) changed = true;
  }
  if (changed) {
    Archive.prune(state.archive);
    storeSet({ archiveDays: state.archive });
  }
}

function recordBattery(snapshot) {
  const percent = snapshot.battery_percent;
  const at = snapshot.battery_received_at && snapshot.battery_received_at.epoch;
  if (percent === null || percent === undefined || !at) return;
  const last = state.battery[state.battery.length - 1];
  if (last && (at <= last.t || (percent === last.p && at - last.t < 1800))) return;
  state.battery.push({ t: at, p: percent });
  const cutoff = Date.now() / 1000 - BATTERY_KEEP_S;
  state.battery = state.battery.filter((sample) => sample.t >= cutoff).slice(-800);
  storeSet({ batterySamples: state.battery });
}

function renderBatteryTrend() {
  const estimate = Archive.batteryEstimate(state.battery);
  if (!estimate) {
    text("batt-trend", "Drain estimate needs a few hours of readings.");
    return;
  }
  const days = estimate.hoursLeft / 24;
  const left = days > 60 ? "more than 60 days" : days >= 2 ? `${days.toFixed(1)} days` : `${Math.round(estimate.hoursLeft)} hours`;
  text("batt-trend", `About ${left} left at ${estimate.perDay.toFixed(1)}% a day · estimate`);
}

function weatherConfig() {
  const local = globalThis.WATCH6R_LOCAL || {};
  return {
    key: local.weatherKey || "",
    query: local.weatherQuery || "27.7311,30.8419",
    place: local.weatherPlace || "Mallawi, Minya",
  };
}

function renderWeather(data, problem) {
  const round = (value) => (value === null || value === undefined ? "—" : String(Math.round(value)));
  setNumber("wx-temp", round(data.tempC));
  $("wx-temp").classList.toggle("stale", Boolean(problem));
  const wind = `wind ${round(data.windKph)} km/h ${data.windDir || ""}`.trim();
  text("wx-text", `${data.text || "—"} · feels like ${round(data.feelsC)}° · humidity ${data.humidity ?? "—"}% · ${wind}`);
  const list = $("wx-days");
  list.textContent = "";
  data.days.forEach((day, i) => {
    const name = i === 0 ? "Today" : i === 1 ? "Tomorrow" : Archive.parseKey(day.date).toLocaleDateString([], { weekday: "long" });
    const li = make("li");
    li.append(make("span", "", name), make("b", "", `${round(day.minC)}–${round(day.maxC)}° · ${day.rainChance ?? "—"}% rain`));
    list.appendChild(li);
  });
  text("wx-updated", problem
    ? `Last updated ${fmtClock(data.updatedEpoch)}. Couldn’t refresh: ${problem}`
    : `Updated ${fmtClock(data.updatedEpoch)} · weatherapi.com`);
}

/* One forecast request at most every 15 minutes; the last answer is cached so a new tab paints at once. */
async function refreshWeather() {
  const { key, query, place } = weatherConfig();
  text("wx-place", place);
  if (!key) {
    text("wx-text", "Add weatherKey to scripts/local-config.js to show the forecast.");
    return;
  }
  if (state.weatherBusy) return;
  state.weatherBusy = true;
  try {
    const cached = (await storeGet({ weatherCache: null })).weatherCache;
    if (cached && !state.weather) { state.weather = cached; renderWeather(cached.data, null); }
    if (cached && Date.now() - cached.at < WEATHER_TTL_MS) return;
    try {
      const data = await globalThis.Watch6RWeather.load(key, query);
      state.weather = { at: Date.now(), data };
      renderWeather(data, null);
      storeSet({ weatherCache: state.weather });
    } catch (err) {
      const reason = err.message || "request failed";
      if (state.weather) renderWeather(state.weather.data, reason);
      else { setNumber("wx-temp", "—"); text("wx-text", `Weather unavailable: ${reason}`); }
    }
  } finally {
    state.weatherBusy = false;
  }
}

const SLEEP_LANES = ["awake", "rem", "light", "restful"];   // top to bottom on the chart
const SLEEP_NAMES = { awake: "Awake", light: "Light", restful: "Restful", rem: "REM" };

function fmtDuration(minutes) {
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h ? `${h} h ${m} min` : `${m} min`;
}

/* The night as a stepped chart: one lane per stage, each block as wide as the stage lasted. */
function renderSleep(stages) {
  const box = $("history-sleep");
  const hadFocus = document.activeElement && document.activeElement.dataset
    && document.activeElement.dataset.focusKey === "sleep-chart";
  box.textContent = "";
  const night = Archive.sleepNight(stages);

  if (!night) {
    if (stages && stages.length) {
      for (const stage of stages) {
        const row = make("div", "stage-row");
        row.append(make("span", "", fmt12(stage.hour, stage.minute)), make("b", "", stage.stage_name));
        box.appendChild(row);
      }
      return;
    }
    box.append(
      make("p", "empty-title", "Not recorded"),
      make("p", "fine", "The watch has reported no sleep. Nothing is estimated."),
    );
    return;
  }

  const lanes = [...SLEEP_LANES];
  for (const segment of night.segments) if (!lanes.includes(segment.stage)) lanes.push(segment.stage);
  const cls = (stage) => (SLEEP_NAMES[stage] ? `st-${stage}` : "st-other");
  const label = (stage) => SLEEP_NAMES[stage] || stage;
  const clock = (minutes) => fmt12(Math.floor(minutes / 60) % 24, minutes % 60);
  const span = `${clock(night.startMinute)} to ${clock(night.endMinute)}`;

  const order = ["light", "restful", "rem", "awake", ...lanes.filter((l) => !SLEEP_NAMES[l])]
    .filter((stage) => night.totals[stage] > 0);
  const percent = (minutes) => Math.round((minutes / night.total) * 100);

  const total = make("div", "batt-read");
  total.append(make("span", "num num-md", fmtDuration(night.total)), make("span", "meta", span));

  const W = 1000;
  const PITCH = 16;
  const svg = document.createElementNS(SVG_NS, "svg");
  svg.setAttribute("class", "sleep-plot");
  svg.setAttribute("viewBox", `0 0 ${W} ${lanes.length * PITCH - 4}`);
  svg.setAttribute("preserveAspectRatio", "none");
  svg.setAttribute("aria-hidden", "true");
  const summary = `Night of ${fmtDuration(night.total)}, ${span}. ${order.map((s) => `${label(s)} ${fmtDuration(night.totals[s])}`).join(", ")}`;
  lanes.forEach((_, i) => {
    const track = svgRect(0, i * PITCH, W, 12);
    track.setAttribute("class", "track");
    svg.appendChild(track);
  });
  const rects = [];   // one block per stage marker, in order, so the active one can be lit
  for (const segment of night.segments) {
    const width = Math.max((segment.minutes / night.total) * W, 5);   // a short stage stays visible
    const x = Math.min((segment.start / night.total) * W, W - width);
    const rect = svgRect(x, lanes.indexOf(segment.stage) * PITCH, width, 12);
    rect.setAttribute("class", `st ${cls(segment.stage)}`);
    rects.push(rect);
    svg.appendChild(rect);
  }

  const axis = make("div", "sleep-axis");
  axis.setAttribute("aria-hidden", "true");
  const step = night.total <= 300 ? 60 : night.total <= 600 ? 120 : 180;
  for (let t = Math.ceil(night.startMinute / 60) * 60; t < night.endMinute; t += step) {
    const at = (t - night.startMinute) / night.total;
    if (at < 0.05 || at > 0.95) continue;
    const mark = make("span", "", fmtHourLabel(Math.floor(t / 60) % 24));
    mark.style.left = `${(at * 100).toFixed(2)}%`;
    axis.appendChild(mark);
  }

  const list = make("ul", "sleep-stats");
  for (const stage of order) {
    const li = make("li");
    li.append(
      make("i", `sw st ${cls(stage)}`),
      make("span", "", label(stage)),
      make("b", "", fmtDuration(night.totals[stage])),
      make("span", "pct", `${percent(night.totals[stage])}%`),
    );
    list.appendChild(li);
  }

  /* Reading the night: hover or drag to scrub, click to pin, arrow keys step between stages. */
  const chart = make("div", "sleep-chart");
  chart.append(svg, make("div", "sleep-cursor"));
  chart.dataset.focusKey = "sleep-chart";
  chart.setAttribute("role", "slider");
  chart.setAttribute("tabindex", "0");
  chart.setAttribute("aria-orientation", "horizontal");
  chart.setAttribute("aria-valuemin", "0");
  chart.setAttribute("aria-valuemax", String(night.segments.length - 1));
  chart.setAttribute("aria-label", `${summary}. Left and right arrows move between stages, Escape clears.`);

  const hint = make("span", "readout-hint", "Move across the night to read each stage. Click to pin.");
  const swatch = make("i", "sw st");
  const rTime = make("b");
  const rName = make("span");
  const rPin = make("span", "badge badge-pin", "Pinned");
  const rMain = make("p", "sleep-r-main");
  rMain.append(swatch, rTime, rName, rPin);
  const rSub = make("p", "fine");
  const readout = make("div", "sleep-readout");
  readout.append(hint, rMain, rSub);

  const mem = state.sleepScrub;
  if (mem.minute !== null && (!mem.pinned || mem.minute > night.total)) { mem.minute = null; mem.pinned = false; }
  let down = null;

  const segmentAt = (minute) => {
    if (minute >= night.total * 0.99) return night.segments.length - 1;   // the wake-up marker
    let index = 0;
    night.segments.forEach((segment, i) => { if (segment.start <= minute) index = i; });
    return index;
  };
  const minuteAt = (clientX) => {
    const bounds = chart.getBoundingClientRect();
    const fraction = Math.max(0, Math.min(1, (clientX - bounds.left) / bounds.width));
    return Math.round(fraction * night.total);
  };

  function paint() {
    const active = mem.minute !== null;
    const index = active ? segmentAt(mem.minute) : -1;
    rects.forEach((rect, i) => rect.classList.toggle("on", i === index));
    chart.classList.toggle("scrubbing", active);
    chart.classList.toggle("pinned", active && mem.pinned);
    readout.setAttribute("aria-live", active && mem.pinned ? "polite" : "off");
    hint.hidden = active;
    rMain.hidden = !active;
    rSub.hidden = !active;
    if (!active) {
      chart.setAttribute("aria-valuenow", "0");
      chart.setAttribute("aria-valuetext", "Nothing selected. Press an arrow key to read the night.");
      return;
    }
    const segment = night.segments[index];
    const from = clock(night.startMinute + segment.start);
    const at = clock(night.startMinute + mem.minute);
    swatch.className = `sw st ${cls(segment.stage)}`;
    rTime.textContent = at;
    rName.textContent = label(segment.stage);
    rPin.hidden = !mem.pinned;
    rSub.textContent = segment.minutes
      ? `${from} to ${clock(night.startMinute + segment.start + segment.minutes)} · ${fmtDuration(segment.minutes)}`
      : `From ${from}. The watch’s record ends here.`;
    chart.style.setProperty("--cur", (mem.minute / night.total).toFixed(5));
    chart.setAttribute("aria-valuenow", String(index));
    chart.setAttribute("aria-valuetext", `${at}, ${label(segment.stage)}, ${rSub.textContent}`);
  }

  function moveTo(minute, pinned) {
    if (minute === mem.minute && pinned === mem.pinned) return;
    mem.minute = minute;
    mem.pinned = pinned;
    paint();
  }

  chart.addEventListener("pointermove", (e) => {
    if (down || !mem.pinned) moveTo(minuteAt(e.clientX), mem.pinned);
  });
  chart.addEventListener("pointerleave", () => {
    if (!down && !mem.pinned) moveTo(null, false);
  });
  chart.addEventListener("pointerdown", (e) => {
    if (e.button !== 0) return;
    const minute = minuteAt(e.clientX);
    const segment = segmentAt(minute);
    down = { segment, wasPinned: mem.pinned && mem.minute !== null && segmentAt(mem.minute) === segment };
    chart.setPointerCapture(e.pointerId);
    moveTo(minute, mem.pinned);
  });
  chart.addEventListener("pointerup", (e) => {
    if (!down) return;
    const minute = minuteAt(e.clientX);
    const letGo = down.wasPinned && segmentAt(minute) === down.segment;
    down = null;
    moveTo(minute, !letGo);
  });
  chart.addEventListener("pointercancel", () => { down = null; });

  chart.addEventListener("keydown", (e) => {
    if (e.altKey || e.ctrlKey || e.metaKey) return;
    const last = night.segments.length - 1;
    const current = mem.minute === null ? -1 : segmentAt(mem.minute);
    let next;
    if (e.key === "Escape") {
      if (mem.minute === null) return;
      e.preventDefault();
      moveTo(null, false);
      return;
    }
    if (e.key === "ArrowRight") next = current + 1;
    else if (e.key === "ArrowLeft") next = current < 0 ? 0 : current - 1;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = last;
    else return;
    e.preventDefault();
    moveTo(night.segments[Math.max(0, Math.min(last, next))].start, true);   // snap to the stage's start
  });
  chart.addEventListener("focus", () => {
    if (mem.minute === null && chart.matches(":focus-visible")) moveTo(night.segments[0].start, true);
  });

  paint();
  box.append(
    total, chart, axis, readout, list,
    make("p", "fine", "Stages are the watch’s own markers. Each lasts until the next one, so nothing here is estimated."),
  );
  if (hadFocus) chart.focus({ preventScroll: true });
}

function renderHistory(data) {
  state.history = data;
  const info = data.device_info;
  if (info) {
    text("dv-manufacturer", info.manufacturer || "—");
    text("dv-firmware", info.firmware || "—");
    text("dv-software", info.software || "—");
    if (info.connected_name && $("dv-name").textContent === "—") text("dv-name", info.connected_name);
  }
  renderSteps();
  renderBattery();
  renderHeart();
  renderDay();
  archiveHistory();
  renderRecentDays();
  renderSleep(data.sleep_today);
}


/* ---------- protocol lab ---------- */

const PROTOCOL_CHARACTERISTICS = {
  "0000fee1-0000-1000-8000-00805f9b34fb": "FEE1",
  "0000fee2-0000-1000-8000-00805f9b34fb": "FEE2",
  "0000fee3-0000-1000-8000-00805f9b34fb": "FEE3",
  "0000fea1-0000-1000-8000-00805f9b34fb": "FEA1",
  "00002a37-0000-1000-8000-00805f9b34fb": "2A37",
};

const PROTOCOL_COMMANDS = {
  33: "Alarm data",
  36: "Dominant hand",
  38: "Step goal",
  39: "Time format",
  40: "Quick view",
  41: "Active watch face",
  42: "Measurement units",
  43: "Language",
  45: "Sedentary reminder",
  46: "Device version",
  50: "Today's sleep",
  51: "Historical data",
  53: "Heart-rate history",
  55: "Workout summaries",
  57: "Watch-face layout",
  89: "Hourly activity",
  109: "Heart-rate measurement trigger",
  129: "DND schedule",
  130: "Quick-view schedule",
  131: "Move reminder",
  136: "Breathing light",
  164: "Power-saving data",
};

function diagnosticPacketKey(entry) {
  return [
    entry.received_at?.epoch ?? "",
    entry.uuid || "",
    entry.direction || "",
    entry.payload_hex || "",
  ].join("|");
}

function protocolHexBytes(hex) {
  const parts = String(hex || "").trim().split(/\s+/).filter(Boolean);
  if (!parts.length) return null;

  const bytes = parts.map((part) => {
    if (!/^[0-9a-f]{2}$/i.test(part)) return NaN;
    return Number.parseInt(part, 16);
  });

  return bytes.every(Number.isFinite) ? bytes : null;
}

function decodeProtocolPacket(entry) {
  const bytes = protocolHexBytes(entry.payload_hex);
  if (!bytes) return { valid: false, reason: "Invalid HEX data." };

  if (bytes.length < 5 || bytes[0] !== 0xFE || bytes[1] !== 0xEA) {
    return {
      valid: false,
      reason: "This characteristic payload does not contain a complete MOYOUNG-V2 header.",
      bytes,
    };
  }

  let high;
  if (bytes[2] === 0x10) high = 0;
  else if (bytes[2] >= 0x20) high = bytes[2] - 0x20;
  else return { valid: false, reason: "Unrecognized MOYOUNG length encoding.", bytes };

  const declaredLength = (high << 8) | bytes[3];
  const command = bytes[4];
  const payload = bytes.slice(5);
  const valid = declaredLength === bytes.length && declaredLength >= 5;

  let interpretation = null;
  let confidence = null;

  if (entry.uuid === "0000fee2-0000-1000-8000-00805f9b34fb" && entry.direction === "out") {
    interpretation = PROTOCOL_COMMANDS[command] || null;
    if (interpretation) confidence = "Known SDK command";
  }

  if (entry.uuid === "0000fee3-0000-1000-8000-00805f9b34fb" && entry.direction === "in") {
    if (command === 0x67 && payload.length) {
      const mediaEvents = {
        0x01: "Previous track",
        0x02: "Next track",
        0x04: "Volume up (experimental mapping)",
        0x05: "Volume down (experimental mapping)",
        0x06: "Play / Pause",
      };
      interpretation = mediaEvents[payload[0]] || null;
      if (interpretation) {
        confidence = payload[0] === 0x04 || payload[0] === 0x05
          ? "Experimental mapping"
          : "Known local event mapping";
      }
    } else if (command === 0x62 && payload.length) {
      if (payload[0] === 0x00) interpretation = "Find phone";
      if (payload[0] === 0xFF) interpretation = "Stop find phone";
      if (interpretation) confidence = "Known local event mapping";
    } else if (command === 0x66) {
      interpretation = "Remote camera event";
      confidence = "Known local event mapping";
    }
  }

  return {
    valid,
    reason: valid ? null : `Declared packet length is ${declaredLength}, but ${bytes.length} bytes were captured.`,
    bytes,
    declaredLength,
    command,
    payload,
    interpretation,
    confidence,
  };
}

function protocolField(container, label, value) {
  const row = make("div", "protocol-field");
  row.append(make("span", "protocol-field-label", label));
  row.append(make("span", "protocol-field-value", String(value)));
  container.appendChild(row);
}

function renderPacketDetails(entry) {
  const detail = $("diag-packet-detail");
  detail.textContent = "";

  if (!entry) {
    detail.appendChild(make("p", "gatt-empty", "Select a captured packet to inspect it."));
    return;
  }

  const uuid = (entry.uuid || "").toLowerCase();
  const name = PROTOCOL_CHARACTERISTICS[uuid] || uuid.slice(4, 8).toUpperCase() || "Unknown";
  const decoded = decodeProtocolPacket(entry);

  protocolField(detail, "Characteristic", name);
  protocolField(detail, "Direction", entry.direction === "out" ? "Outgoing" : "Incoming");
  protocolField(detail, "Timestamp", fmtTime(entry.received_at?.epoch));
  protocolField(detail, "Payload size", `${decoded.bytes?.length ?? 0} bytes`);

  const raw = make("pre", "protocol-hex", entry.payload_hex || "No payload");
  raw.setAttribute("aria-label", "Raw packet bytes");
  detail.appendChild(raw);

  if (!decoded.bytes || decoded.bytes.length < 5 || decoded.bytes[0] !== 0xFE || decoded.bytes[1] !== 0xEA) {
    detail.appendChild(make("p", "fine", decoded.reason || "Raw characteristic data. No MOYOUNG header detected."));
    return;
  }

  protocolField(detail, "Header", "FE EA");
  protocolField(detail, "Declared length", `${decoded.declaredLength} bytes`);
  protocolField(detail, "Command ID", `0x${decoded.command.toString(16).padStart(2, "0").toUpperCase()} (${decoded.command})`);
  protocolField(detail, "Payload", decoded.payload.length
    ? decoded.payload.map((byte) => byte.toString(16).padStart(2, "0").toUpperCase()).join(" ")
    : "(empty)");

  if (decoded.interpretation) {
    const note = make("div", "protocol-interpretation");
    note.appendChild(make("strong", "", decoded.interpretation));
    note.appendChild(make("span", "protocol-evidence", decoded.confidence));
    detail.appendChild(note);
  }

  if (!decoded.valid) {
    detail.appendChild(make("p", "protocol-warning", decoded.reason));
  }
}

function renderDiagnostics(data) {
  state.diagLatest = data;
  state.diagPackets = (data.packets || []).slice().reverse();

  const counters = data.counters || {};
  const total = data.packets_total || 0;
  text(
    "diag-counters",
    `${total} captured · ${counters.notifications_total || 0} notifications · ${counters.decoded_total || 0} decoded · ${counters.rejected_total || 0} rejected`
  );

  const uuidFilter = $("diag-filter-uuid").value;
  const directionFilter = $("diag-filter-direction").value;
  const search = $("diag-search").value.trim().toLowerCase();

  const filtered = state.diagPackets
    .map((entry, index) => ({ entry, index }))
    .filter(({ entry }) => {
      const uuid = (entry.uuid || "").toLowerCase();
      const direction = entry.direction || "in";
      const haystack = `${uuid} ${direction} ${entry.payload_hex || ""}`.toLowerCase();

      return (uuidFilter === "all" || uuid === uuidFilter)
        && (directionFilter === "all" || direction === directionFilter)
        && (!search || haystack.includes(search));
    });

  text("diag-visible", `${filtered.length} shown`);

  const packetList = $("diag-packets");
  packetList.textContent = "";

  if (!filtered.length) {
    packetList.appendChild(make("li", "gatt-empty", state.diagPackets.length
      ? "No packets match these filters."
      : "No packets captured yet."));
  }

  for (const { entry, index } of filtered) {
    const li = make("li", "protocol-packet-item");
    const button = make("button", "protocol-packet");
    button.type = "button";
    button.dataset.packetIndex = String(index);

    const key = diagnosticPacketKey(entry);
    if (key === state.diagSelectedKey) button.classList.add("is-selected");

    const direction = entry.direction === "out" ? "OUT" : "IN";
    const uuid = PROTOCOL_CHARACTERISTICS[(entry.uuid || "").toLowerCase()]
      || (entry.uuid || "").slice(4, 8).toUpperCase()
      || "????";

    button.append(
      make("span", `protocol-direction direction-${direction.toLowerCase()}`, direction),
      make("span", "protocol-uuid", uuid),
      make("span", "protocol-payload", entry.payload_hex || ""),
      make("span", "protocol-time", fmtTime(entry.received_at?.epoch)),
    );
    li.appendChild(button);
    packetList.appendChild(li);
  }

  if (state.diagSelectedKey && !state.diagPackets.some(
    (entry) => diagnosticPacketKey(entry) === state.diagSelectedKey
  )) {
    state.diagSelectedKey = null;
  }

  if (!state.diagSelectedKey && state.diagPackets.length) {
    state.diagSelectedKey = diagnosticPacketKey(state.diagPackets[0]);
  }

  const selected = state.diagPackets.find(
    (entry) => diagnosticPacketKey(entry) === state.diagSelectedKey
  );
  renderPacketDetails(selected);

  const notifications = $("diag-notifications");
  notifications.textContent = "";
  const recent = (data.notifications || []).slice().reverse().slice(0, 40);

  for (const entry of recent) {
    const li = make("li");
    const uuid = (entry.uuid || "").slice(4, 8).toUpperCase() || "????";
    const left = make("span", `status-${entry.status}`, `${uuid} ${entry.status}: ${entry.payload_hex}`);
    if (entry.error) left.appendChild(make("span", "err", `↳ ${entry.error}`));
    li.append(left, make("span", "t", fmtTime(entry.received_at?.epoch)));
    notifications.appendChild(li);
  }

  if (!recent.length) notifications.appendChild(make("li", "", "No notifications received yet."));

  const connections = $("diag-connection");
  connections.textContent = "";
  const events = (data.connection_events || []).slice().reverse().slice(0, 25);

  for (const entry of events) {
    const li = make("li");
    li.append(
      make("span", "", entry.event + (entry.detail ? `: ${entry.detail}` : "")),
      make("span", "t", fmtTime(entry.received_at?.epoch))
    );
    connections.appendChild(li);
  }

  if (!events.length) connections.appendChild(make("li", "", "No connection events yet."));
}

/* ---------- banners and offline handling ---------- */

function showBanner(kind, message) {
  const banner = $("banner");
  banner.className = `banner banner-${kind}`;
  banner.textContent = message;
}
function hideBanner() {
  $("banner").className = "banner hidden";
}

function renderBridgeState() {
  if (!state.online) {
    showBanner("error", "The bridge is offline. Start it with “python -m bridge” from the project folder. The values below may be out of date.");
    setConnection("off", "Bridge offline");
    return;
  }
  if (state.lastError === BAD_TOKEN) {
    showBanner("warn", "The bridge rejected the token. Open settings and paste the token it printed.");
    return;
  }
  hideBanner();
}

/* ---------- polling ---------- */

async function pollStatusAndSnapshot() {
  const [statusPayload, snapshotPayload] = await Promise.all([api("/api/status"), api("/api/snapshot")]);
  // /api/status returns its fields at the top level; the other endpoints wrap them in "data".
  renderStatus(statusPayload.data || statusPayload);
  renderSnapshot(snapshotPayload.data);
  renderBridgeState();
}
async function pollHistory() {
  renderHistory((await api("/api/history")).data);
}
async function pollDiagnostics() {
  renderDiagnostics((await api("/api/diagnostics")).data);
}
async function safePoll(fn) {
  try {
    await fn();
  } catch (err) {
    renderBridgeState();
  }
}

/* ---------- clock ---------- */

function tickClock() {
  const now = new Date();
  text("clock-time", fmt12(now.getHours(), now.getMinutes()));
  text("clock-date", now.toLocaleDateString([], { weekday: "long", day: "numeric", month: "long" }));
  text("clock-year", `${now.getFullYear()} · week ${isoWeek(now)}`);
  const key = now.toDateString();
  if (state.dayKey && state.dayKey !== key) safePoll(pollHistory);   // midnight: today becomes yesterday
  state.dayKey = key;
  updateNow();
}

/* ---------- settings ---------- */

function loadSettings() {
  return new Promise((resolve) => {
    if (typeof chrome === "undefined" || !chrome.storage) { resolve(); return; }
    chrome.storage.local.get({ token: "", port: DEFAULT_PORT }, (items) => {
      state.token = items.token;
      state.port = items.port || DEFAULT_PORT;
      resolve();
    });
  });
}

function saveToken() {
  const value = $("token-input").value.trim();
  if (!value) {
    text("settings-feedback", "The token is empty. Paste the value the bridge printed.");
    return;
  }
  chrome.storage.local.set({ token: value }, () => {
    state.token = value;
    text("settings-feedback", "Token saved.");
    safePoll(pollStatusAndSnapshot);
    safePoll(pollHistory);
  });
}

/* ---------- GATT Explorer ---------- */

function renderGatt(services) {
  const container = document.getElementById("gatt-services");
  if (!container) return;

  container.replaceChildren();

  if (services.length === 0) {
    const empty = document.createElement("p");
    empty.className = "gatt-empty";
    empty.textContent = "The connected watch reported no GATT services.";
    container.append(empty);
    return;
  }

  const fragment = document.createDocumentFragment();

  for (const service of services) {
    const serviceDetails = document.createElement("details");
    serviceDetails.className = "gatt-service";

    const serviceSummary = document.createElement("summary");
    const serviceName = document.createElement("span");
    serviceName.className = "gatt-name";
    serviceName.textContent = service.description || "Unknown service";

    const serviceUuid = document.createElement("code");
    serviceUuid.className = "gatt-uuid";
    serviceUuid.textContent = service.uuid || "UUID unavailable";

    const serviceHandle = document.createElement("span");
    serviceHandle.className = "gatt-handle";
    serviceHandle.textContent = service.handle == null ? "" : `Handle ${service.handle}`;

    serviceSummary.append(serviceName, serviceUuid, serviceHandle);
    serviceDetails.append(serviceSummary);

    const body = document.createElement("div");
    body.className = "gatt-service-body";

    const characteristics = Array.isArray(service.characteristics)
      ? service.characteristics
      : [];

    if (characteristics.length === 0) {
      const empty = document.createElement("p");
      empty.className = "gatt-empty";
      empty.textContent = "No characteristics reported.";
      body.append(empty);
    }

    for (const characteristic of characteristics) {
      const characteristicDetails = document.createElement("details");
      characteristicDetails.className = "gatt-characteristic";

      const characteristicSummary = document.createElement("summary");
      const characteristicName = document.createElement("span");
      characteristicName.className = "gatt-name";
      characteristicName.textContent = characteristic.description || "Unknown characteristic";

      const characteristicUuid = document.createElement("code");
      characteristicUuid.className = "gatt-uuid";
      characteristicUuid.textContent = characteristic.uuid || "UUID unavailable";

      const characteristicHandle = document.createElement("span");
      characteristicHandle.className = "gatt-handle";
      characteristicHandle.textContent = characteristic.handle == null
        ? ""
        : `Handle ${characteristic.handle}`;

      const properties = document.createElement("span");
      properties.className = "gatt-properties";

      for (const property of Array.isArray(characteristic.properties)
        ? characteristic.properties
        : []) {
        const badge = document.createElement("span");
        badge.className = "gatt-property";
        badge.textContent = String(property);
        properties.append(badge);
      }

      characteristicSummary.append(
        characteristicName,
        characteristicUuid,
        characteristicHandle,
        properties,
      );
      characteristicDetails.append(characteristicSummary);

      const characteristicBody = document.createElement("div");
      characteristicBody.className = "gatt-characteristic-body";

      const descriptors = Array.isArray(characteristic.descriptors)
        ? characteristic.descriptors
        : [];

      if (descriptors.length > 0) {
        const heading = document.createElement("h3");
        heading.textContent = "Descriptors";
        characteristicBody.append(heading);

        const descriptorList = document.createElement("ul");
        descriptorList.className = "gatt-descriptors";

        for (const descriptor of descriptors) {
          const item = document.createElement("li");
          const uuid = document.createElement("code");
          uuid.className = "gatt-uuid";
          uuid.textContent = descriptor.uuid || "UUID unavailable";

          const handle = document.createElement("span");
          handle.className = "gatt-handle";
          handle.textContent = descriptor.handle == null
            ? ""
            : `Handle ${descriptor.handle}`;

          item.append(uuid, handle);
          descriptorList.append(item);
        }

        characteristicBody.append(descriptorList);
      } else {
        const empty = document.createElement("p");
        empty.className = "gatt-empty";
        empty.textContent = "No descriptors reported.";
        characteristicBody.append(empty);
      }

      characteristicDetails.append(characteristicBody);
      body.append(characteristicDetails);
    }

    serviceDetails.append(body);
    fragment.append(serviceDetails);
  }

  container.append(fragment);
}

async function refreshGatt() {
  const button = document.getElementById("gatt-refresh");
  const status = document.getElementById("gatt-status");
  const count = document.getElementById("gatt-count");

  if (!button || !status || !count) return;

  button.disabled = true;
  button.textContent = "Discovering…";
  status.textContent = "Reading the discovered GATT profile…";

  try {
    const response = await api("/api/gatt");
    const services = response.data?.services;

    if (!Array.isArray(services)) {
      throw new Error("The bridge returned an invalid GATT profile.");
    }

    renderGatt(services);
    count.textContent = `${services.length} services`;
    status.textContent = `Discovered ${services.length} services and ${
      services.reduce(
        (total, service) => total + (Array.isArray(service.characteristics)
          ? service.characteristics.length
          : 0),
        0,
      )
    } characteristics.`;
    document.getElementById("gatt-details")?.setAttribute("data-loaded", "true");
  } catch (error) {
    status.textContent = `Inspection failed: ${error.message}`;
    count.textContent = "unavailable";

    const container = document.getElementById("gatt-services");
    if (container) {
      const message = document.createElement("p");
      message.className = "gatt-empty";
      message.textContent = error.message || "Could not inspect the GATT profile.";
      container.replaceChildren(message);
    }
  } finally {
    button.disabled = false;
    button.textContent = "Discover services";
  }
}

/* ---------- on-demand steps ---------- */

async function fetchSteps() {
  const button = document.getElementById("fetch-steps-btn");
  const status = document.getElementById("fetch-steps-status");
  const measuredAt = document.getElementById("fetch-steps-measured-at");

  if (!button || !status || !measuredAt) {
    console.error("Fetch Steps UI elements are missing.");
    return;
  }

  button.disabled = true;
  button.textContent = "Fetching…";
  status.textContent = "Requesting a fresh reading from the watch…";
  measuredAt.textContent = "Waiting for the watch.";

  try {
    const submitted = await api("/api/commands?wait=20", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ type: "FETCH_STEPS" }),
    });

    let command = submitted.data;

    if (!command?.command_id) {
      throw new Error("The bridge did not return a command ID.");
    }

    const deadline = Date.now() + 25000;

    while (!["succeeded", "failed"].includes(command.state)) {
      if (Date.now() >= deadline) {
        throw new Error("Timed out waiting for the watch.");
      }

      await new Promise((resolve) => setTimeout(resolve, 400));

      command = (
        await api(`/api/commands/${encodeURIComponent(command.command_id)}`)
      ).data;
    }

    if (command.state === "failed") {
      throw new Error(command.error || "The watch could not return a steps reading.");
    }

    const result = command.result;

    if (result?.steps == null) {
      throw new Error("The command succeeded but returned no step count.");
    }

    status.textContent = `Fetched ${Number(result.steps).toLocaleString()} steps.`;

    const measuredDate = result.measured_at ? new Date(result.measured_at) : null;
    measuredAt.textContent = measuredDate && !Number.isNaN(measuredDate.getTime())
      ? `Measured at ${measuredDate.toLocaleString([], { hour12: true })} · ${result.source_characteristic || "FEE1"}`
      : `Measurement received · ${result.source_characteristic || "FEE1"}`;

    try {
      const snapshot = await api("/api/snapshot");
      renderSnapshot(snapshot.data);
    } catch (refreshError) {
      console.warn("Could not refresh the dashboard snapshot:", refreshError);
    }
  } catch (error) {
    status.textContent = `Fetch failed: ${error.message}`;
    measuredAt.textContent = "No new measurement confirmed.";
    console.error("Fetch Steps failed:", error);
  } finally {
    button.disabled = false;
    button.textContent = "Fetch Steps";
  }
}
/* ---------- watch message sender ---------- */

function updateWatchMessageCounter() {
  const input = $("watch-message-text");
  const button = $("watch-message-send");
  const counter = $("watch-message-counter");
  if (!input || !button || !counter) return;

  const value = input.value;
  const printableAscii = /^[\x20-\x7E]*$/.test(value);
  counter.textContent = `${value.length} / 120 characters`;

  button.disabled = !value.trim() || !printableAscii || value.length > 120;

  if (!printableAscii) {
    text("watch-message-status", "Only printable ASCII characters are supported in this first version. Arabic and other Unicode text are not enabled yet.");
  } else if (value.length > 120) {
    text("watch-message-status", "Message is too long.");
  }
}

async function sendWatchMessage(event) {
  event.preventDefault();

  const input = $("watch-message-text");
  const icon = $("watch-message-icon");
  const button = $("watch-message-send");
  const status = $("watch-message-status");
  if (!input || !icon || !button || !status) return;

  const message = input.value;
  const iconType = Number(icon.value);

  if (!message.trim() || !/^[\x20-\x7E]{1,120}$/.test(message)) {
    status.textContent = "Enter 1-120 printable ASCII characters.";
    return;
  }

  button.disabled = true;
  button.textContent = "Sending…";
  status.className = "watch-message-status";
  status.textContent = "Writing the notification packet to the watch…";

  try {
    const submitted = await api("/api/commands?wait=20", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        type: "SEND_MESSAGE",
        message,
        icon_type: iconType,
      }),
    });

    let command = submitted.data;
    if (!command?.command_id) {
      throw new Error("The bridge did not return a command ID.");
    }

    const deadline = Date.now() + 25000;

    while (!["succeeded", "failed"].includes(command.state)) {
      if (Date.now() >= deadline) {
        throw new Error("Timed out waiting for the BLE write.");
      }

      await new Promise((resolve) => setTimeout(resolve, 350));
      command = (
        await api(`/api/commands/${encodeURIComponent(command.command_id)}`)
      ).data;
    }

    if (command.state === "failed") {
      throw new Error(command.error || "The watch rejected the message write.");
    }

    status.className = "watch-message-status message-success";
    status.textContent = "BLE write completed. The watch display itself has not been independently confirmed.";

    input.value = "";
    updateWatchMessageCounter();

    if ($("diag-details")?.open) {
      await safePoll(pollDiagnostics);
    }
  } catch (error) {
    status.className = "watch-message-status message-error";
    status.textContent = `Send failed: ${error.message}`;
    console.error("Watch message failed:", error);
  } finally {
    button.textContent = "Send to watch";
    updateWatchMessageCounter();
  }
}

/* ---------- search ---------- */

/* Bang logic lives in search.js. This wires the field: the label says where Enter will go,
 * typing "!" lists bangs, and nothing leaves the page until Enter is pressed. */
function initSearch() {
  const engines = globalThis.Watch6RSearch;
  const form = $("search");
  const input = $("search-input");
  const list = $("search-list");
  const label = $("search-engine");
  if (!engines || !form || !input || !list || !label) return;

  let options = [];
  let active = -1;

  function showEngine() {
    const target = engines.resolve(input.value);
    const next = target ? target.label : engines.DEFAULT_ENGINE.name;
    if (label.textContent !== next) label.textContent = next;
    label.classList.toggle("is-bang", Boolean(target) && target.kind !== "default");
    form.classList.toggle("has-value", input.value.length > 0);
  }

  function closeList() {
    options = [];
    active = -1;
    list.hidden = true;
    list.textContent = "";
    input.setAttribute("aria-expanded", "false");
    input.removeAttribute("aria-activedescendant");
  }

  function highlight(index) {
    active = index;
    [...list.children].forEach((li, i) => {
      li.classList.toggle("is-active", i === index);
      li.setAttribute("aria-selected", String(i === index));
    });
    if (index >= 0) {
      input.setAttribute("aria-activedescendant", list.children[index].id);
      list.children[index].scrollIntoView({ block: "nearest" });
    } else {
      input.removeAttribute("aria-activedescendant");
    }
  }

  function accept(index) {
    const option = options[index];
    if (!option) return;
    input.value = engines.complete(input.value, option.key);
    const caret = option.key.length + 2;   // just after "!key "
    input.setSelectionRange(caret, caret);
    closeList();
    showEngine();
    input.focus();
  }

  function openList() {
    options = engines.suggest(input.value, input.selectionStart);
    list.textContent = "";
    if (!options.length) { closeList(); return; }
    options.forEach((option, i) => {
      const li = make("li");
      li.id = `search-opt-${i}`;
      li.setAttribute("role", "option");
      li.setAttribute("aria-selected", "false");
      li.append(make("b", "", `!${option.key}`), make("span", "opt-name", option.name), make("span", "opt-host", option.host));
      li.addEventListener("mousedown", (event) => event.preventDefault());   // keep focus in the field
      li.addEventListener("click", () => accept(i));
      list.appendChild(li);
    });
    list.hidden = false;
    input.setAttribute("aria-expanded", "true");
    highlight(-1);
  }

  function go(inNewTab) {
    const target = engines.resolve(input.value);
    if (!target) return;
    if (inNewTab) window.open(target.url, "_blank", "noopener,noreferrer");
    else window.location.assign(target.url);
  }

  input.addEventListener("input", () => { showEngine(); openList(); });
  input.addEventListener("focus", () => { if (input.value.startsWith("!")) openList(); });
  input.addEventListener("blur", closeList);
  input.addEventListener("keydown", (event) => {
    if (event.isComposing) return;   // Enter inside an IME composition belongs to the IME
    const open = !list.hidden;
    if (event.key === "ArrowDown" && open) {
      event.preventDefault();
      highlight((active + 1) % options.length);
    } else if (event.key === "ArrowUp" && open) {
      event.preventDefault();
      highlight(active <= 0 ? options.length - 1 : active - 1);
    } else if (event.key === "Tab" && open && !event.shiftKey) {
      event.preventDefault();
      accept(active >= 0 ? active : 0);
    } else if (event.key === "Enter") {
      event.preventDefault();
      if (open && active >= 0) accept(active);
      else go(event.ctrlKey || event.metaKey);   // Ctrl/Cmd+Enter opens a new tab
    } else if (event.key === "Escape") {
      if (open) { event.preventDefault(); closeList(); }
      else if (input.value) { event.preventDefault(); input.value = ""; showEngine(); }
      else input.blur();
    }
  });
  form.addEventListener("submit", (event) => { event.preventDefault(); go(false); });

  // "/" jumps to the field from anywhere that is not already a text field.
  document.addEventListener("keydown", (event) => {
    if (event.key !== "/" || event.ctrlKey || event.metaKey || event.altKey || event.defaultPrevented) return;
    const el = document.activeElement;
    if (el && (el.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(el.tagName))) return;
    event.preventDefault();
    input.focus();
    input.select();
  });

  showEngine();
}

/* ---------- wiring ---------- */

/* Restart the bridge program, then wait for the new one to answer (it reports a new boot_id). */
async function restartBridge() {
  const button = $("restart-btn");
  if (!state.token || button.disabled) return;
  button.disabled = true;
  text("restart-label", "Restarting…");
  try {
    const before = (await api("/api/status")).boot_id;
    await api("/api/restart", { method: "POST" });
    for (let attempt = 0; attempt < 30; attempt++) {   // up to a minute
      await new Promise((resolve) => setTimeout(resolve, 2000));
      try {
        const now = (await api("/api/status")).boot_id;
        if (now && now !== before) {
          text("restart-label", "Restart bridge");
          button.disabled = false;
          safePoll(pollStatusAndSnapshot);
          safePoll(pollHistory);
          return;
        }
      } catch { /* still down */ }
    }
    throw new Error("The bridge did not come back");
  } catch {
    text("restart-label", "Restart failed");
    setTimeout(() => { text("restart-label", "Restart bridge"); button.disabled = false; }, 4000);
  }
}

function wireUi() {
  initSearch();
  $("restart-btn")?.addEventListener("click", restartBridge);
  document.getElementById("fetch-steps-btn")?.addEventListener("click", fetchSteps);

  $("watch-message-form")?.addEventListener("submit", sendWatchMessage);
  $("watch-message-text")?.addEventListener("input", updateWatchMessageCounter);
  updateWatchMessageCounter();
  document.getElementById("gatt-refresh")?.addEventListener("click", refreshGatt);
  document.getElementById("gatt-details")?.addEventListener("toggle", (event) => {
    const details = event.currentTarget;
    if (details.open && details.dataset.loaded !== "true") {
      refreshGatt();
    }
  });
  $("reconnect-btn").addEventListener("click", async () => {
    $("reconnect-btn").disabled = true;
    try {
      await api("/api/reconnect", { method: "POST" });
      text("last-sync", "reconnect requested");
      setTimeout(() => safePoll(pollStatusAndSnapshot), 1000);
    } catch (err) {
      renderBridgeState();
    } finally {
      setTimeout(() => { $("reconnect-btn").disabled = false; }, 1500);
    }
  });

  $("settings-btn").addEventListener("click", () => {
    const open = $("settings-panel").classList.toggle("hidden") === false;
    $("settings-btn").setAttribute("aria-expanded", String(open));
    if (open) $("token-input").focus();
  });

  $("token-save").addEventListener("click", saveToken);
  $("token-input").addEventListener("keydown", (event) => {
    if (event.key === "Enter") saveToken();
  });


  $("diag-refresh").addEventListener("click", () => safePoll(pollDiagnostics));

  $("diag-filter-uuid").addEventListener("change", () => {
    if (state.diagLatest) renderDiagnostics(state.diagLatest);
    else safePoll(pollDiagnostics);
  });

  $("diag-filter-direction").addEventListener("change", () => {
    if (state.diagLatest) renderDiagnostics(state.diagLatest);
    else safePoll(pollDiagnostics);
  });

  $("diag-search").addEventListener("input", () => {
    if (state.diagLatest) renderDiagnostics(state.diagLatest);
  });

  $("diag-packets").addEventListener("click", (event) => {
    const button = event.target.closest("button[data-packet-index]");
    if (!button) return;

    const index = Number(button.dataset.packetIndex);
    const entry = state.diagPackets[index];
    if (!entry) return;

    state.diagSelectedKey = diagnosticPacketKey(entry);
    if (state.diagLatest) renderDiagnostics(state.diagLatest);
  });

  $("diag-export").addEventListener("click", async () => {
    try {
      const data = (await api("/api/diagnostics")).data;
      const session = {
        format: "oraimo-watch6r-protocol-capture",
        schema_version: 1,
        exported_at: new Date().toISOString(),
        packet_count: data.packets_total || 0,
        packets: data.packets || [],
        notifications: data.notifications || [],
        connection_events: data.connection_events || [],
        counters: data.counters || {},
      };

      const blob = new Blob([JSON.stringify(session, null, 2)], {
        type: "application/json",
      });
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = `oraimo-protocol-${new Date().toISOString().replace(/[:.]/g, "-")}.json`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (err) {
      renderBridgeState();
    }
  });

  $("diag-details").addEventListener("toggle", (event) => {
    if (event.target.open) {
      safePoll(pollDiagnostics);
      if (state.diagTimer) clearInterval(state.diagTimer);
      state.diagTimer = setInterval(() => safePoll(pollDiagnostics), POLL_MS);
    } else if (state.diagTimer) {
      clearInterval(state.diagTimer);
      state.diagTimer = null;
    }
  });

  document.querySelectorAll(".num").forEach((node) => {
    node.addEventListener("animationend", () => node.classList.remove("mark"));
  });
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) return;
    refreshWeather();
    if (state.token) {
      safePoll(pollStatusAndSnapshot);
      safePoll(pollHistory);
    }
  });
  document.querySelectorAll("#range-seg button").forEach((button) => {
    button.addEventListener("click", () => {
      state.range = Number(button.dataset.range);
      document.querySelectorAll("#range-seg button").forEach((b) => b.setAttribute("aria-pressed", String(b === button)));
      renderRecentDays();
    });
  });
}

async function init() {
  wireUi();
  tickClock();
  setInterval(tickClock, 10000);

  await loadSettings();
  await loadLocalData();
  if (state.token) $("token-input").value = state.token;
  else showBanner("warn", "First run: open settings and paste the token the bridge printed when it started.");

  renderSteps();
  renderHeart();
  renderDay();
  renderRecentDays();
  renderBattery();
  refreshWeather();
  setInterval(refreshWeather, WEATHER_TTL_MS);
  setInterval(() => safePoll(pollStatusAndSnapshot), POLL_MS);
  setInterval(() => safePoll(pollHistory), HISTORY_POLL_MS);
  await Promise.all([safePoll(pollStatusAndSnapshot), safePoll(pollHistory)]);
}

init();