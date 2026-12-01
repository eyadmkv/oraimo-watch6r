# Watch6R Publisher (Android)

Android counterpart of `bridge/`. It owns the watch's BLE connection on the phone and POSTs the same
payload as `bridge/public_publisher.py` to the same endpoint (`X-Secret` header), so the website needs
no changes. Read-only apart from the same heart-rate start/stop trigger (command 109) the PC bridge uses.

## Build

1. Open this folder (`android/`) in Android Studio and let Gradle sync. Accept any offer to upgrade
   the Android Gradle Plugin / Kotlin version.
2. Run it on a phone (USB debugging) or *Build > Build APK(s)* and install the APK.

Unit tests (`ProtocolTest`) check the packet builder and decoders against the captures in the main README.

## Use

1. Turn the **PC bridge off** and disconnect the watch from the **Oraimo app** / any other phone.
   The watch accepts one BLE connection at a time.
2. Open the app, paste the same secret that is in `bridge/public_secret.txt`, tap **Save & start**,
   and grant the permissions.
3. Tap **Battery settings** and set the app to Unrestricted, or Android will eventually kill it.

The notification shows the state (scanning, connecting, connected). The secret is stored only in the
app's private storage (`allowBackup` is off).
