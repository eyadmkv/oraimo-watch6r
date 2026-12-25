# Watch 6R (Android)

Android counterpart of `bridge/`. It owns the watch's BLE connection on the phone, shows it in four tabs, keeps history locally, and can publish the same payload as `bridge/public_publisher.py` to the same endpoint.

## Tabs

- **Today**: heart rate with the last hour, steps ring against the goal, distance, calories, last 7 days, Publish now, Start/Stop.
- **History**: 24 h heart rate, daily activity, steps by bucket (provisional), sleep, workouts.
- **Watch**: battery with history and days-left estimate, device info, watch settings, alerts, tools (send text, find my watch, sync now, ring this phone).
- **Settings**: appearance (light / dark / follow the system), one of six accents, language (English / Arabic, full RTL), units (metric / imperial), then publishing (endpoint, encrypted secret), battery optimisation, diagnostics and about. Alert toggles stay on the Watch tab.

## What it reads and writes

Reads: battery (`2A19`), manufacturer/firmware/software, step goal, settings (time format, units, language, hand, quick view, sedentary reminder, breathing light, DND, move reminder, watch face), yesterday and day-before activity, hourly steps, 5-minute heart-rate history, sleep, workouts, alarms, live steps (`FEE1`, `FEA1`) and heart rate (`2A37`).
Writes: the clock on every connection (`0x31`, local wall clock in the band's GMT+8 frame, no reply), the heart-rate trigger (`0x6D`) and text notifications (`0x41`). Nothing else. The watch does not confirm that a text was displayed. Unsolicited frames the app does not recognise are logged as raw bytes in Settings, Diagnostics.
Sleep, alarms and workouts have not returned data on the author's watch; the app asks once per sync and skips silently.

## Publishing

Same as the PC bridge: `POST https://eyadmkv.vercel.app/api/watch`, header `X-Secret`, JSON `heart_rate`, `heart_rate_age_s`, `steps`, `steps_age_s`, every 30 s, heart rate dropped after 300 s and steps after 900 s. `PublisherParityTest` checks the payloads against values produced by the Python class. The secret is stored with an Android Keystore AES-GCM key. A plain-text secret from an older version is migrated once and deleted.

## Build

CI (`.github/workflows/android.yml`) runs the unit tests and uploads `Watch6R-<sha>.apk` as an artifact; a tag named `android-v*` also attaches it to the release. Locally: JDK 17, `cd android && ./gradlew testDebugUnitTest assembleDebug`. The screenshot test writes PNGs to `app/build/screenshots`.

## Use

1. Turn the PC bridge off and disconnect the watch from the Oraimo app and any other phone. The watch accepts one BLE connection at a time.
2. Open the app, Settings, save the endpoint and secret, then Today, Start, and grant the permissions.
3. Settings, Battery settings: set the app to Unrestricted, or Android will eventually kill it.
