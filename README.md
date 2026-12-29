# SZ Scooter

Shows how far your electric scooter can really go. SZ Scooter reads your ANT battery over Bluetooth, follows your
speed and the hills by GPS, and works out the real charge, the real capacity and the kilometres left, with one or two
people aboard. It keeps showing them in a small window over your map or music. It rides along on a bicycle too.

<a href="https://github.com/casimir-engineering/sz-scooter/releases/latest/download/SZScooter.apk"><img src="https://img.shields.io/badge/Download%20for-Android-2ea44f?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android" height="46"></a>

Android 12 or later, for batteries that work with the ANT app

<p>
<img src="docs/screenshots/ride.png" width="24%" alt="Riding: speed, charge and kilometres left">
<img src="docs/screenshots/float.png" width="24%" alt="The small window over the home screen">
<img src="docs/screenshots/start.png" width="24%" alt="Before a ride: choose one or two people">
<img src="docs/screenshots/summary.png" width="24%" alt="After a ride: hills, consumption and distance">
</p>

> This is an early version. It has been ridden with one real battery so far, and tried with many simulated ones. Until it has proved itself on your scooter, don't count on its last kilometres.

## Install

1. Open this page on your phone and tap **Download for Android**.
2. Open `SZScooter.apk` when it finishes. If Android asks, allow your browser to install apps, then tap **Install**.
3. Close the ANT app, stand next to the scooter with it switched on, and open SZ Scooter. The battery only talks to
   one app at a time.

## Scooter or bicycle

The app asks what you are riding when it opens. The two small drawings at the top of the main page switch later. Each has
its own rides, parking spot, recordings and exports.

<p>
<img src="docs/screenshots/choose.png" width="24%" alt="Choosing scooter or bicycle">
<img src="docs/screenshots/bicycle.png" width="24%" alt="On a bicycle: speed, slope and climbing">
</p>

On a bicycle there is no battery to connect: tap **Start ride** and go. You see your speed, distance, altitude, the climbed
metres and how steep the road is. The colors of the road show its slope: yellow to red uphill, green to light blue downhill.

## Riding

Choose **1 person** or **2 people** and tap **Start ride**, or just ride off: it starts by itself. The big number is
your speed by GPS. Leave the app and the small window takes over; tap **Float** to get it at any time. The voltage of the whole
battery and of its lowest cell stand small beside the speed, and each ride keeps the voltage it began and ended with.

The ride goes on with the screen off. If the battery drops out or the phone stops the app, the ride picks up where it
was.

## Finding your scooter

The app remembers where you left the scooter, also when you forgot to end the ride. The map shows it with the road you
came by. **Directions** opens the spot in the map app you like: Amap, Baidu Maps, Google Maps, Waze, Organic Maps and
others. Each finished ride has its own map; its colors give the battery's power on every stretch on a fixed scale
in kW, and green to light blue is where braking charged the battery.

In English, places in China carry both names, such as 石厦村 (Shixia Village). Tap a name to copy it.

## Updates

From version 0.3 on, the app downloads new versions by itself on Wi-Fi and tells you when one is ready. You decide when
to install it, never during a ride.

## Why its percentage differs from the ANT app's

The ANT app counts from the capacity written in the battery's settings, which is often more than the battery holds.
SZ Scooter compares what goes out with how the voltage behaves, and learns the capacity from that. The first minutes
are a rough estimate, and the light part of the bar shows how rough. Every charge and every longer ride makes it more
exact, also a charge while the app was closed: the battery itself counts what goes in and out. After a few days its
resting voltages also show which kind of cells it is made of, and the size and the percentage become more exact.

The kilometres left come from what your own rides used, uphill and downhill, alone and with a passenger.

## Your data

Your rides and battery data stay on your phone. The app goes online for two things only: the streets of the map, which
come from [OpenFreeMap](https://openfreemap.org) and tell it which area you are looking at, and new versions of the app,
which it asks GitHub for once a day.

Turn on **Record everything** to keep the full data of your rides: motion (accelerometer, gyroscope, magnetometer),
GPS, air pressure and every message from the battery, about 5 MB an hour. **Export this ride** and **Export all data**
save a zip with tables you can open in any spreadsheet. A `README.txt` inside explains each one, and `read_motion.py`
unpacks the motion data.

## Safe for the battery

SZ Scooter only reads. It never changes a setting on the battery.

If it can't connect to yours, tap **Export a report** and attach the file to an
[issue](https://github.com/casimir-engineering/sz-scooter/issues). It holds your phone's model, the battery's
Bluetooth name, what the app and the battery said to each other and what was learned about the battery, but no password,
no ride and no place.

## Building

JDK 17 and the Android SDK, then `./gradlew :app:assembleDebug`.

- `core`: battery, consumption, altitude and ride maths, and the ANT protocol. Plain Kotlin.
- `app`: Bluetooth, GPS, recording, screens and the small window.
- `tools/sim`: two pretend batteries to try the app without a scooter. `ant_ble.py` is a real Bluetooth device on the
  Android emulator's radio; `ant_sim.py` works over the network with the debug build.

[AGENTS.md](AGENTS.md) has the rules for working on it, [docs/DESIGN.md](docs/DESIGN.md) the look.

## License

[GPL-3.0](LICENSE). The battery protocol was learned from two open-source projects, and the typeface is Barlow: see
[docs/CREDITS.md](docs/CREDITS.md).
