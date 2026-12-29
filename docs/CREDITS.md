# Credits

The battery board's protocol was learned from two open-source projects. SZ Scooter's own code for it was written
from scratch.

- [aiobmsble](https://github.com/patman15/aiobmsble) by Patrick Loschmidt, Apache License 2.0: both generations of
  the ANT protocol, the login.
- [esphome-ant-bms](https://github.com/syssi/esphome-ant-bms) by Sebastian Muszynski (syssi), Apache License 2.0: how
  replies are framed, the settings and state codes, and captures from real boards.

The typeface is [Barlow Semi Condensed](https://github.com/jpt/barlow) by Jeremy Tribby, SIL Open Font License 1.1
([text](BARLOW-OFL.txt)).

The map is drawn by [MapLibre Native](https://github.com/maplibre/maplibre-native), BSD 2-Clause License, with streets
from [OpenFreeMap](https://openfreemap.org) in the [OpenMapTiles](https://openmaptiles.org) schema. The map data, and the
border in `Directions.kt`, are © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, ODbL.

The rest voltages of particular cells come from the parameter sets collected in
[PyBaMM](https://github.com/pybamm-team/PyBaMM), BSD 3-Clause License: Mohtat 2020, Chen 2020, O'Regan 2022, Kim 2011 and
Ecker 2015.
