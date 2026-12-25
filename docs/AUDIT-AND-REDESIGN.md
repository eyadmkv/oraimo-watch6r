# Oraimo Watch 6R: what the app does, what Oraimo Health does, the gap, and a redesign

Read-only audit of `eyadmkv/oraimo-watch6r` at `9e498ed` (the tree the CI branch was cut from), plus research
on the official app and five rendered screens. No app code was changed. Work happened in a clone at
`/tmp/watch6r`; the only thing pushed is the CI branch and PR #1.

---

# A. WHAT THE APP DOES TODAY

## A.1 The four screens

The whole UI is plain Android views built in code (no XML, no Compose). `MainActivity` holds four
`Screen` subclasses, one `ScrollView` each, a bottom bar of four `TextView` tabs, and a 1 Hz render loop
(`onStart` launches a coroutine that calls `screens[current].render(AppState.data.value)` every second).

**Today** (`Screens.kt: TodayScreen`)
- Shows: a status pill (`Connected · battery 64%`, or the raw status line), a publishing line
  (`Publishing to host · last push 12 s ago`), heart rate as a big number plus age plus a 60-minute
  `Sparkline` and `min/avg/max`, steps as a `Ring` against the step goal, distance, calories, a 7-day
  `Bars` chart, and two buttons: Start/Stop and Publish now.
- Writes: nothing except the Start/Stop and Publish flags through `Config`.
- Sends to the watch: nothing (Start/Stop starts the service).
- Sends to the server: only via the Publish now button (`Cmd.PublishNow`).
- State: reads `AppState.data` (a `MutableStateFlow<WatchData>`), `Status.line`, and `HistoryDb`.

**History** (`Screens.kt: HistoryScreen`)
- Shows: heart rate for the last 24 h with min/avg/max, daily activity for 14 days, steps by bucket today
  (labelled "provisional"), sleep stages for today and yesterday, workouts (labelled "provisional times").
- Rebuilds its whole view tree every 10 s (`body.removeAllViews()`), so it is the most expensive screen.
- Writes: nothing. Reads `HistoryDb` (`hr`, `daily`, `battery`, `sleep`, `workouts` tables).

**Watch** (`Screens.kt: WatchScreen`)
- Shows: battery percent, a 14-day battery sparkline and a "days left" estimate (`ChartMath.daysLeft`,
  least-squares slope); device info (name, manufacturer, firmware, software, step goal, units, time format,
  language, dominant hand, version); watch settings read from the device (quick view, sedentary reminder,
  breathing light, DND window, move reminder, alarms); three alert toggles; tools (send text to watch,
  find my watch, sync now, ring this phone).
- Writes: the three alert flags in `Config`; the text field sends `Cmd.SendText`.
- Sends to the watch: a notification packet (`0x41`) for text and for find-my-watch; sync triggers a full read.

**Settings** (`Screens.kt: SettingsScreen`)
- Publishing: endpoint URL, publish on/off, the shared secret (write-only field; `SecretStore`, AES-GCM
  with an Android Keystore key).
- Live: keep heart-rate sensor running, pause heart rate under 20% battery, step poll interval (1/3/5/10/30 s),
  start on boot, watch media keys control the phone.
- Watch: battery-optimisation status and a shortcut to the system setting.
- Data: copy the status log, clear history.
- Diagnostics: the last 25 status lines.

## A.2 The background pieces

**`WatchService`** (foreground service, `connectedDevice` type, partial wake lock, `START_STICKY`)
- `runForever()`: scan → connect → verify the manufacturer string is `MOYOUNG-V2` → subscribe to FEE3,
  FEE1, FEA1 and 2A37 → run the session → on any failure back off 2/5/10/15/30/60 s and retry.
- `session()`: wires `GattLink.onNotify` to decoders, starts three loops (activity poll, heart-rate driver,
  a 2.5 s delayed full sync then the periodic loop) and tears them down when the link drops.
- `activityLoop()`: reads FEE1 every `step_s` seconds (default 3 s) because the watch often pushes nothing.
- `HeartRateDriver`: re-triggers the watch's HR sensor (`0x6D 01`) when readings go quiet for 20 s, with
  exponential backoff to 120 s, and sends `0x6D 00` on the way out. Honours the battery guard at 20%.
- `periodicLoop()`: battery every 5 min, a full re-sync every 6 hours, `HistoryDb.prune` (90 days) with it.
- `disconnectWatchdog()`: one alert if the watch has been gone for 10 minutes.
- `commandLoop()`: the screen's commands (`SyncNow`, `PublishNow`, `SendText`, `PingWatch`, `RingPhone`,
  `StopFindPhone`) through a `MutableSharedFlow`.
- Alerts: goal reached (once a day), battery under 15% (re-arms above 20), disconnect, find-phone, and a
  "camera button" notification.

**`WatchSync`**: one full read per connect and every 6 h — battery, firmware, software, step goal, 15 setting
commands (`SETTING_COMMANDS = 39,42,43,46,36,40,45,136,129,130,131,41,57,164,33`), yesterday and the day
before (`51` with index 1 and 2), hourly buckets (`89`), eight 5-minute HR history blocks (`53` 0..7),
sleep today (`50`) and yesterday (`51` index 3), workouts (`55`). Every step is individually wrapped: a
command the watch does not answer is logged and skipped, never fatal.

**`Publisher`**: port of the Python `PublicPublisher`. POSTs `{heart_rate, heart_rate_age_s, steps,
steps_age_s}` to the configured URL with an `X-Secret` header every 30 s; drops heart rate older than 300 s
and steps older than 900 s; `PublisherParityTest` checks the payload against the Python implementation.

**`PhoneActions`**: what the watch can ask the phone to do — find phone (rings the alarm tone and vibrates
for 30 s), media keys (prev/next/play-pause through `AudioManager.dispatchMediaKeyEvent`), volume up/down,
and the camera button (which today only posts a notification; it does not take a photo).

**`BootReceiver`**: restarts the service after a reboot only if the user asked for it and the Bluetooth
permission is still granted.

**`SecretStore`**: the publishing secret encrypted with an Android Keystore AES-GCM key, with a one-time
migration from the old plain-text preference.

**`HistoryDb`** (SQLite, `history.db`): `hr(ts,bpm)`, `daily(day,steps,distance_m,calories,updated)`,
`battery(ts,pct)`, `sleep(day,seq,code,hour,minute)`, `workouts(start,end_ts,type,steps,distance_m,calories)`.
Heart rate is throttled to one row per 10 s. Nothing is uploaded except the two live values.

## A.3 The BLE layer

**`Ble.kt`**: `findWatch()` scans for a device whose advertised name contains "oraimo watch 6r" (12 s, then
falls back to bonded devices). `GattLink` wraps one GATT connection: connect (20 s), service discovery (15 s),
`read`, `write`, `subscribe`, all serialised through one mutex because Android allows one outstanding GATT
operation. Any timeout is treated as a dead link. API 33+ and legacy code paths both handled.

**`WatchSession`**: the request/reply layer — write a packet to FEE2, reassemble FEE3 notifications
(`Protocol.Reassembler`), hand back the payload whose command matches. Packets nobody asked for go to
`onEvent` (find phone, media keys, camera).

**`Protocol`**: framing `FE EA <len-hi> <len-lo> <command> <payload>`, plus the notification decoders:
FEE1 live activity (steps/distance/calories as three 24-bit LE fields), FEA1 compact steps (`01` + 24-bit),
2A37 heart rate, 2A19 battery, 2A29 manufacturer, 2A26 firmware, 2A28 software; and the unsolicited events
(`0x62` find phone on/off, `0x67` media keys, `0x66` camera).

**`Decoders`**: step goal, time format, units, device version, dominant hand, language + supported mask,
watch-face layout, quick view, sedentary reminder, breathing light, DND window, quick-view window, move
reminder, power-saving raw bytes, alarms, historical activity, heart-rate history blocks, sleep stages,
hourly buckets, workouts. Marked provisional in the code or README: the move-reminder layout (one capture),
hourly buckets (only the last bucket held a value), workout timestamps (assumed a static UTC+8).

**Commands it can actually send**: reads only — `0x26` (38) step goal, `0x21` (33) alarms, `0x24` (36)
dominant hand, `0x27` (39) time format, `0x28` (40) quick view, `0x29` (41) active watch face, `0x2A` (42)
units, `0x2B` (43) language, `0x2D` (45) sedentary, `0x2E` (46) device version, `0x32` (50) sleep today,
`0x33` (51) activity/sleep history, `0x35` (53) HR history, `0x37` (55) workouts, `0x39` (57) face layout,
`0x59` (89) hourly, `0x81` (129) DND, `0x82` (130) quick-view window, `0x83` (131) move reminder, `0x88`
(136) breathing light, `0xA4` (164) power saving — plus two writes: `0x6D` HR sensor on/off and `0x41` a
text notification. No settings writes, no alarms writes, no watch faces, no firmware.

## A.4 The FEE1/FEA1 bug, exactly

The README calls it "connects but shows nothing". In code terms: the live activity and compact-step
notifications are subscribed in `WatchService.session()`, but the watch frequently sends nothing on them
while worn, which is why `activityLoop()` exists — it polls FEE1 by GATT read every 3 s instead. So today:

- steps still update, but at the poll interval and only while the app is connected and awake;
- the FEE1 field interpretation (steps / distance / calories plus three unexplained trailing bytes) is
  unconfirmed against a known step count, so distance and calories may be wrong by a scale factor;
- FEA1 is effectively dead weight: `compactSteps` only accepts exactly `01 + 24-bit`, and no capture has
  confirmed that shape on this device.

What it does not break: heart rate (2A37 is a standard characteristic and works), battery, the full sync,
sleep, workouts, and the publisher.

## A.5 State it keeps

`SharedPreferences("watch6r")`: url, publish, keep_hr, hr_guard, step_s, boot, want_running, alert_goal,
alert_batt, alert_disc, goal_day, media_keys. `SharedPreferences("watch6r_secure")`: the encrypted secret.
`history.db`: the five tables above, 90-day retention on hr and battery.

---

# B. WHAT ORAIMO HEALTH DOES

Sources: the Play Store listing (`com.transsion.oraimohealth`, 1M+ installs, 3.9 stars from 19.3K reviews,
updated 5 Nov 2026), the App Store listing, oraimo's own product and FAQ pages for the 6R (OSW-823), a
2026 review of the Watch 6/6N/6R, and the six screenshots supplied.

| Area | What Oraimo Health does | Needs |
| --- | --- | --- |
| Pairing / reconnection | Device tab: pairs, shows the watch and its MAC, a Reconnect button; one watch at a time; also manages several oraimo models | phone BLE + their app |
| Steps, calories, distance, active minutes | Three rings with goals, distance card, 7-day and hourly history | watch → app |
| Heart rate | Live, resting, all-day curve, alerts for abnormal readings | watch sensor + app |
| Blood oxygen (SpO2) | Spot and all-day readings with a chart | watch sensor |
| Stress | A number plus a word ("57 Normal") and a bar chart; the reviewer calls it hit or miss | watch + algorithm |
| Sleep | Duration, stage bars, night history; "Sleep M..." shortcut | watch → app |
| Workouts / sport modes | 100+ modes, GPS track, pace, splits, a live workout screen with a big GO button; sessions stored on the watch and uploaded to the app | watch (GPS is phone-assisted for outdoor) + app |
| Women's health | Cycle tracking inside the app | app only |
| ActiveLife index, fitness value, level, points | Gamified daily score and a profile level | their cloud |
| Notifications on the wrist | Call push with caller name, SMS/WhatsApp/other app notifications, quick replies (SMS only per the review) | phone → watch |
| Bluetooth calling | The watch pairs as a headset with its own mic and speaker; the app is not in the audio path | watch ↔ phone OS |
| Voice assistant | Talk to the phone's assistant through the watch's mic and speaker | phone OS |
| Alarms, reminders, sedentary, DND | Set from the app and pushed to the watch | app → watch |
| Watch faces | Dial market with 120+ designs, custom photo dials, AI-generated faces | their cloud + app → watch |
| Music control, camera remote | Watch controls phone playback; watch triggers the phone camera shutter | phone → watch |
| Find my watch | Vibrates the watch from the app | app → watch |
| Watch settings | Language, units, raise-to-wake, brightness, etc., written from the app | app → watch |
| Firmware update (OTA) | Pushed by the app | their cloud → watch |
| Data sync and history | Everything syncs to an oraimo account in their cloud; the app is the only way to see more than the watch holds; no third-party export (the reviewer confirms no Strava / MyFitnessPal / Health Connect) | their cloud |
| Weather | Pushed to the watch | their cloud |

Two things worth saying plainly about the official app: it truncates its own labels ("AI Meeti…",
"Sleep M…", "Breathin…", "Health c…", "Blood oxygen s…", "To be colle…"), its Reconnect button overflows
its card, and its empty state is the words "No data for today".

---

# C. THE GAP, RANKED

Ranked by what a person switching away from Oraimo Health would miss first, not by what is cheap to build.
"Unproven" means it cannot be settled without the watch in hand and a BLE capture.

1. **Notifications on the wrist** — calls, messages, other apps. Oraimo pushes them; this app has no
   `NotificationListenerService`, no call-state listener and no command for it. *Unproven*: the vendor
   command that writes a notification is the same family as `0x41` (text) but the format for a caller name,
   app icon or quick reply is not captured. Effort: a phone-side listener is a day; the watch side needs a
   capture session.
2. **Sleep as a night, not a list of stages.** Oraimo shows a night with a stage bar and history. This app
   stores stages and renders them as text rows, and on this watch the sleep command has never returned
   data, so History says "no data from the watch". What is missing is a night view (bedtime, wake, stage
   bar, 7-night trend) and, if the watch truly returns nothing, saying so once instead of per row.
3. **Workouts as sessions.** Oraimo starts a session, shows live HR and distance, saves it. This app only
   reads whatever the watch recorded, with a provisional UTC+8 time assumption. There is no start, no live
   workout screen, no map. *Unproven*: whether the watch can be told to start a workout over BLE at all.
4. **SpO2 and stress.** The watch measures both; the app decodes neither. *Unproven*: command IDs. This is
   the cheapest "feels like the real app" win if a capture shows the commands.
5. **Writing to the watch.** Alarms, DND windows, reminders, language, units and watch faces are read-only
   here; Oraimo writes all of them. The read commands are already known, and the write commands are almost
   certainly the same IDs with a payload — *unproven* which payload.
6. **Watch faces.** Oraimo has a dial market and photo dials. This app reads the active face index and its
   layout only. Uploading a face needs the face protocol, which is a bigger capture project than anything
   else on this list.
7. **Find my watch that actually finds it.** Today it writes a text notification and says the watch does
   not confirm it. Oraimo vibrates the watch. *Unproven*: whether there is a dedicated vibrate command.
8. **Camera shutter.** The watch's camera button posts a notification here; Oraimo takes the photo. This is
   a phone-side job with `MediaStore` / `Camera2` and no new protocol — a few hours, and it removes a
   control that currently does nothing.
9. **Health Connect export.** Oraimo has no working third-party sync; this app could have one. Writing
   steps, HR, sleep and workouts to Health Connect would be a genuine advantage over the app it replaces.
10. **Firmware update.** Oraimo pushes OTA. Out of reach without the DFU protocol; I would not promise it.

Not gaps, worth saying: nothing here needs their cloud, and nothing here uploads history. The publishing
endpoint is the only network call, it carries two numbers, and it is opt-in.

---

# D. THE REDESIGN

## D.1 What the app is, in one sentence

*The app that tells you how today is going and whether you can trust the number, without asking you to
manage a watch.*

## D.2 The home screen's one thing

The hero is **today's steps against the goal, and whether that number is live**. Not steps alone, and not
steps because steps are special: because it is the only figure on the screen with a target, and a target is
what makes a glance actionable. Heart rate is a sample, sleep is last night's, battery is the watch's
problem. Steps-against-goal is "how is today going".

It carries its own provenance inside the same card: a green dot and "Live · 12 s ago", or an amber dot and
"Not connected since 9:14" with a Reconnect button in the card. That is the difference from Oraimo's eight
equal cards: one number, with its own honesty attached, and everything else subordinate.

## D.3 Navigation: three places, not five

**Today · History · Watch.** Oraimo's five tabs are four screens of content (Preview, Exercise, Device,
User) plus one that duplicates a settings list. Exercise and Preview are both "today", and User is a
settings page with a gamified header.

- **Today**: the day, now.
- **History**: the same data over time, with a 7/30/90 range.
- **Watch**: the device and the app — connection, alerts, tools, publishing, diagnostics. Settings is not a
  destination of its own; every setting either belongs to the watch or to what the app does with it.

The bottom bar is a floating capsule (64 dp, radius 32, 8 dp inset) with three 48 dp targets, icons from the
same set the rest of the app uses.

## D.4 The screens

**Today, connected** (`today-connected.png`)
- Large title, date under it. No greeting, no avatar, no illustration.
- Hero card: a 132 dp ring with steps in the centre and "of 6,000" under it; distance, calories and active
  minutes as three right-aligned rows beside it; a live line under the ring.
- Heart rate card: the number, its age, a 60-minute sparkline, and min/avg/max in one line.
- Sleep card: last night's duration, a stage bar, and the window it covers.
- Workouts: one row, "None yet. Start one on the watch."
- The empty state for any card says what would fill it, never "No data".

**Today, watch away** (`today-offline.png`)
- The same layout. The ring keeps the last known numbers but its arc goes grey; the live line turns amber and
  names the time: "Not connected since 9:14". A Reconnect button sits inside the hero card, where the problem
  is.
- Heart rate becomes an em dash with "waiting for the watch", and the sparkline stays but dimmed and labelled
  "up to 9:14".
- Sleep still shows, with the reason: it is stored, so it is still here.
- No red banner, no toast, no dialog. The state is in the card that depends on it.

**History** (`history.png`)
- A 40 dp segmented control: 7 days / 30 / 90.
- Steps: seven bars, today in the accent, the week's total and best day in one line.
- Heart rate: a 24-hour sparkline and min/avg/max with the sample count.
- Sleep: one row per night, duration and stage bar; a night the watch did not send says so in words.
- Workouts: rows with duration, distance and calories; a workout opens its own screen.

**Watch** (`watch.png`)
- Connection card: the state in words ("Connected", with its age), battery with a days-left estimate,
  firmware, and two buttons, Sync now and Disconnect.
- Alerts: three switches, each a sentence about this phone.
- Tools: Find my watch, Ring this phone, Send a text. Each opens a sheet.
- App: Publishing (URL + secret), Battery optimisation, Diagnostics. Same card shape as the rest.

**Arabic at 1.5x** (`today-ar.png`)
- The same Today screen in Arabic with Almarai by name, western digits, RTL, and every text size at 1.5x.
- At that size the hero cannot stay two-column: the ring goes above the figures and the figures take the
  full width. That is the layout rule, not a compromise: when the two columns stop fitting, the pair stacks.
- Nothing truncates, nothing is clipped, and the status bar stays LTR.

## D.5 How the visual language carries over from Pantry Loop

- Spacing: 4/8/12/16/20/24/32/40 only. Card padding 20, card gap 12, screen inset 16.
- Cards: white on a warm grey canvas, radius 24, no elevation, no ripple. Text #15181A on white, #6C7176 for
  secondary. One accent per screen: green #256548 for today and the connection, red only for heart rate,
  amber only for a state that needs attention.
- Controls: 40 dp segmented control with a 20 dp inner pill (concentric: 20 − 3), 48 dp minimum touch,
  sheets rather than menus, rows that press and settle.
- Charts: the sparkline and the bars the app already has, redrawn with a 2.5 dp stroke, no gridlines, no
  legend, values labelled in the caption line.
- States: skeletons instead of spinners (the app has no spinner today and should not gain one), and every
  empty state a sentence.
- Corners: card 24; a control inside a card is a pill (half its height), not a rounded rectangle, so no
  nested corner can drift out of concentric.

## D.6 What I cannot tell without the watch in hand

Whether notifications, SpO2, stress, watch-face upload, workout start or firmware update are reachable at
all, and in what packet shape. Everything in section C marked *unproven* needs one capture session with the
official app running next to a BLE sniffer; no amount of reading the code settles it.

---

# Revisions after review (three fixes, and the numbers)

**1. The range control reads the same in all three segments.** "7 days / 30 days / 90 days", and in Arabic
"7 أيام / 30 يومًا / 90 يومًا" — which is not a translation of the same word three times: Arabic takes the
plural (أيام) for 3–10 and the singular accusative (يومًا) for 11–99, so 7 and 30 cannot share a form. The
Arabic History screen is rendered at 1.5x to prove it (`history-ar.png`).

**2. Contrast, measured** (WCAG 2.1 relative luminance, normal text needs 4.5:1):

| Pair | Ratio | Verdict |
| --- | --- | --- |
| Amber #855800 on white (the offline state line) | 6.19:1 | passes, unchanged |
| Amber #855800 on canvas #F2F2F7 | 5.55:1 | passes |
| Secondary #6C7176 on canvas (the date line, card subtitles) | 4.42:1 | **failed**, darkened |
| Secondary #63686D on canvas (new) | 5.04:1 | passes |
| Secondary #63686D on white | 5.63:1 | passes |
| Bar day labels #AEAEB2 at 12px on white | 2.21:1 | **failed**, changed to the secondary grey, 5.63:1 |
| Green #256548 on white | 6.92:1 | passes |
| Red #C4291C on white | 5.70:1 | passes |
| Body #15181A on white | 17.84:1 | passes |

So the amber was already compliant and did not need darkening; the greys were the ones failing, and both are
fixed. The amber is still the only amber on the screen.

**3. The bar overlap was the render frame, not missing padding.** The mockup is a fixed 390x844 frame with
`overflow:hidden`, so content taller than the viewport is clipped at the bottom edge — it cannot scroll the
way a real screen does. The evidence is that removing one card made the same screen end cleanly with nothing
else changed. What the real layout does need is bottom padding of **102 dp** (64 dp bar + 22 dp inset + 16 dp
gap) so the last card can scroll clear of the floating bar; the mockups now carry exactly that.

**4. A finding that came out of fix 1.** A 40 dp segmented control does not survive 1.5x text: 22.5 px labels
do not fit a fixed 40 dp track, and the labels clip. The control has to grow with its text (56 dp at 1.5x,
radius 28, inner pill 25 so it stays concentric). Pantry Loop's `CapsuleSegmented` is `.height(40.dp)` with a
fixed height, so it has the same defect at 1.5x and should be fixed there too.

---

## Settings and accent palettes

### Where it lives

A gear at the trailing edge of the Today header, opening a pushed screen with a back arrow. No fourth tab: the bottom bar stays Today / History / Watch, because Settings is somewhere you go once and leave, not a place you live.

### What is in it, in order

1. **Appearance** — Light / Dark / System, a three-part segmented control.
2. **Accent** — six swatches, 3 x 2 grid, selected one carries a 2 dp ring and a check gap.
3. **Language** — English / العربية.
4. **Units** — Metric / Imperial.
5. **Publishing** — a row, not a card, opening the endpoint screen. Summary line reads the live state ("Live to eyadmkv.vercel.app" or "Off").
6. **Battery optimisation** — a row. Summary reads "Unrestricted" or "Restricted - the watch drops when the screen sleeps".
7. **Diagnostics** — a row. Last sync, packets, firmware, and a copy-log action.
8. **About** — version, licence, source.

Three things stay off this screen:

- **Alert toggles** (high heart rate, low battery, disconnect) stay on the Watch screen. They are properties of the watch, and the watch screen is where you are already looking at its state.
- **The two open decisions** (tab structure, gamification) are untouched here.
- No account row: this app has no account.

### The six accents, measured

WCAG relative luminance, contrast against the card surface (light `#FFFFFF`, dark `#16191A`). Every value is text-safe at 4.5:1; all clear 6:1.

| Name | Light | on card | on canvas | Dark | on card | on canvas |
| --- | --- | --- | --- | --- | --- | --- |
| Forest | `#256548` | 6.92 | 6.19 | `#86C7A2` | 9.01 | 9.65 |
| Teal | `#0B5F63` | 7.42 | 6.63 | `#5FD0CE` | 9.60 | 10.28 |
| Indigo | `#3B3F9E` | 8.78 | 7.86 | `#A7B4FF` | 8.94 | 9.57 |
| Plum | `#6E2A6E` | 9.46 | 8.46 | `#E0A6E0` | 9.01 | 9.65 |
| Clay | `#8C3A1E` | 7.67 | 6.86 | `#F0A184` | 8.53 | 9.14 |
| Slate | `#3D4E5F` | 8.56 | 7.66 | `#AFC0D2` | 9.51 | 10.18 |

Separation as a fill: the closest pair in light is Forest/Teal at 38 RGB units apart, in dark Indigo/Slate at 47. Every other pair is further. Six is the cap: a seventh would put two of them within the range where they read as the same colour on a small ring.

White on any light accent: 6.92 to 9.46, so a filled primary button is always legible. Dark-mode accents are fills only, never text on a light surface.

### What the accent touches

Buttons, tabs and switches. That is the whole list: a filled button, the selected tab's label, and a toggle's track. The selected swatch and the segmented control's pill are surfaces, not accents; their labels are TEXT.

The scope was narrowed on the user's instruction. Earlier drafts had the accent on the ring, the live dot, the segmented selected label and the focus ring. All four are gone: they are meanings or they are structure, and a preference should not repaint them.

### What it never touches

- **Heart rate** stays `#C4291C` (5.70:1 on white). Red is the heart, not a preference.
- **Amber** stays `#855800` (6.19:1). Amber means "something needs you"; it cannot be a colour you picked for fun.
- **Sleep stages** stay indigo. They are a scale, not decoration.
- **Steps and the connection** stay green (`#256548` light, `#4CC38A` dark). The ring, the live dot and the weekly bars are steps, so they do not follow the accent either.
- Zone and stage charts keep their own ramps.

### Sleep blues, corrected

The stage ramp failed as a graphic: the lightest stage sat at 2.30:1 against white, below the 3:1 floor for a meaningful mark. Replaced.

- Light: `#3343B4` (8.4:1), `#5A69E0` (4.9:1), `#7C8AE8` (3.15:1).
- Dark: `#5B6BFF` (4.2:1), `#7F8EFF` (6.07:1), `#B3BCFF` (9.72:1 on `#16191A`).

### At 1.5x

`settings-ar.png` is Arabic at 1.5x. Nothing truncates. Two layout changes carry it:

- The swatch grid goes from 3 columns to 2 at 1.5x in Arabic (3 in English at 1.5x still fits), labels wrap under their swatch, never clipped.
- Segmented controls grow from 40 dp to 56 dp with a 28 dp radius and a 25 dp inner pill, so a 22.5 px label sits inside without clipping. The fixed 40 dp control clips its own label at 1.5x; this is the same defect found in Pantry Loop's `CapsuleSegmented` (`.height(40.dp)`).

The one element that does not scale to 1.5x is the screen title, which autosizes to 42 px to stay on one line. Every label, value, and control scales fully.

Below the fold at 1.5x in Arabic: Units, Publishing, Battery, Diagnostics, About. The screen scrolls; the render shows the top four groups ending on a whole card.

### Renders

`settings.png`, `settings-dark.png`, `settings-ar.png`, and Today in Forest, Teal and Indigo, light and dark: `today-{forest,teal,indigo}-{light,dark}.png`. In all six, only the ring, live dot, and active tab change. Heart rate, sleep, and the tab bar's inactive state are identical across all of them.
