# Release signing

The app has never shipped a signed build, so this is its first key: there is no
upgrade path from an earlier signature to preserve. The package name stays
`com.eyadmkv.watch6r`, so a build signed with this key installs over an unsigned
or debug build of the same package only after that build is uninstalled.

## The key

| | |
| --- | --- |
| Alias | `watch-release` |
| Keystore | `watch-release.p12`, PKCS#12, kept outside the repository |
| Key algorithm | RSA 4096 |
| Signature algorithm | SHA384withRSA |
| Validity | 2026-12-25 to 2054-05-12 (10000 days) |
| Distinguished name | `CN=Watch, OU=Eyad, O=Eyad, L=Cairo, ST=Cairo, C=EG` |
| Certificate SHA-256 | `D1:7D:CC:67:3A:50:FD:ED:AC:EB:19:5B:42:DB:B7:3C:1A:06:9E:78:37:5A:65:0B:7B:82:6E:4B:F3:9D:3F:EA` |

The keystore and its passwords are **not** in this repository. The keystore lives
at `/workspace/watch6r-keys/watch-release.p12` on the machine that built 2.2.0,
and the password is in the vault as the entry `Watch release key`.

Back the keystore up somewhere that survives this machine. Without it no future
build can update an installed copy of the app: Android will refuse the update
because the certificate differs.

## Building a signed release

`android/app/build.gradle.kts` reads a properties file whose path comes from the
`WATCH_KEYSTORE_PROPERTIES` environment variable:

```
storeFile=/path/to/watch-release.p12
storePassword=...
keyAlias=watch-release
keyPassword=...
```

Then:

```
cd android
WATCH_KEYSTORE_PROPERTIES=/path/to/keystore.properties ./gradlew :app:assembleRelease
```

Without that variable the release build is unsigned. It is never signed with the
debug key: `signingConfig` stays null rather than falling back.

## Verifying a build

```
apksigner verify --print-certs android/app/build/outputs/apk/release/app-release.apk
```

The printed `SHA-256 digest` must equal the fingerprint in the table above. The
2.2.0 build was signed and checked this way; it printed
`d17dcc673a50fdedaceb195b42dbb73c1a069e78375a650b7b826e4bf39d3fea`.
