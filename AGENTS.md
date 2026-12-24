# SZ Scooter

Android app for electric scooters whose battery has an ANT board. It reads the board over Bluetooth LE, follows speed
and altitude by GPS, and works out what the board's own percentage gets wrong: the real charge left, the real
capacity, the real consumption and the real range, with one or two people aboard. It keeps showing the essentials in a
floating window over other apps (picture-in-picture).

## Rules

- `core/.../Api.kt` and `app/.../Contract.kt` are the contract between the parts.
- Never write anything to the battery board. Only the read requests and the password login are allowed.
- No network permission in release builds. No Google Play services: `LocationManager`, framework picture-in-picture,
  `android.bluetooth`. Plain Kotlin and Views, no Compose, no new dependencies.
- No unit tests or suites. Check changes by running the app against a pretend battery (below).
- Text is written for the rider and the question they have at that spot; never describe the mechanism. If nothing
  needs saying, say nothing. English in `values/`, Simplified Chinese in `values-zh-rCN/`.
- Kilometres, metres, Wh/km. Never the word "applet", "overlay", "SoC" or "BMS" in what the rider reads: say
  "battery", and "ANT app" when comparing with the ANT app's number.
- The battery's password never goes into a log, a recording or an export.

## Building and trying

JDK 17, then `./gradlew -q :app:assembleDebug` or `:app:assembleRelease`.

`tools/sim/ant_ble.py` is a battery on the emulator's own Bluetooth radio, found by the app's scan like a real one, and
also moves the emulator along a road. `tools/sim/ant_sim.py` is the same battery over TCP, for the debug build only.
The battery really holds 31 Ah, although its label says 45 Ah.
