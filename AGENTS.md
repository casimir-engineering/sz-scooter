# SZ Scooter

Android app for electric scooters whose battery has an ANT board. It reads the board over Bluetooth LE, follows speed
and altitude by GPS, and works out what the board's own percentage gets wrong: the real charge left, the real
capacity, the real consumption and the real range, with one or two people aboard. It keeps showing the essentials in a
floating window over other apps (picture-in-picture).

## Rules

- The board's percentage and remaining Ah are guesses that jump, also at rest. Its lifetime counters (Ah out, Ah in) are
  exact: they carry the estimate over the time the app was away (`ChargeFilter.bridge`).
- `RestLog` compares the battery's rest voltages with measured cell curves (`CellCurve.kinds`) and sets charge and capacity.
- GPS altitude is unreliable when a ride starts; `StartHeight` corrects it from the last parking place and the road after.
- When learning changes, raise `LEARNING` in `RideController`: the app then learns again from the recorded rides, once.
- `core/.../Api.kt` and `app/.../Contract.kt` are the contract between the parts.
- Never write anything to the battery board. Only the read requests and the password login are allowed.
- The network is for the map (OpenFreeMap, `ui/RoadMap.kt` and `PlaceFinder.kt`) and updates (`update/`) only. Nothing about a ride, a place
  or the battery is ever sent. No Google Play services: `LocationManager`, framework picture-in-picture,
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

## Releasing

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, then `./gradlew :app:assembleRelease`.
2. `tools/release.py app/build/outputs/apk/release/app-release.apk out/ --notes "What is new"` packs `SZScooter.apk` and
   its signed description `SZScooter-android.json`. The key is outside the repository; without it no installed app
   accepts the update.
3. Both files go into one GitHub release `v<version>`, marked latest. A release without the description leaves every
   installed app unable to check for updates.

To try the updater, build with `-PupdateBase=http://10.0.2.2:8099/ -PtestBuild=5`, a second one with a higher number,
pack that with `--test` and serve the folder on port 8099.
