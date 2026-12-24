SZ Scooter: exported data

rides.csv            one line per ride, with the name of its folder. start_v and end_v are the whole battery's
                     voltage at the start and end of the ride, start_cell_v and end_cell_v the average of its cells
learned.json         what the app has learned about each battery (a battery is named by a short code)
connection_log.txt   what the connection to the battery did: time_ms, the phone's local time, what happened
read_motion.py       turns motion.bin into tables (Python 3): python3 read_motion.py <folder>/motion.bin

Bicycle rides are exported apart from scooter rides: without learned.json, connection_log.txt and battery columns.

Each ride has a folder named by the phone's local time at its start.

Always there:
track.csv            the road: a point about every 10 m, farther apart on long rides.
                     wh_per_km is what the stretch up to the point took, below 0 where braking gave more
                     back than it took. regen_wh is what braking put back on it (empty: not known).
                     power_w is the battery's mean power over the stretch, below 0 when it was charged, and
                     moving_s the seconds of riding it is taken over. For a bicycle there is slope_percent instead,
                     above 0 uphill

Only for rides recorded with "everything" on:
gps.csv              every position from the satellites, about one a second
battery.csv          every reading from the battery, about one a second
pressure.csv         air pressure, up to ten a second, if the phone can measure it
shown.csv            what the app showed, once a second
battery_messages.csv every message to and from the battery, as hex; the password is replaced by zeros
notes.csv            when the recording started and stopped, the sensors used, and what the connection did
motion.bin           accelerometer and gyroscope (about 100 a second), magnetometer (about 25 a second), packed

Reading the tables
time_ms              milliseconds since 1970-01-01 00:00 UTC, the same clock in all files of a ride
Units                are the ends of the column names: _m metres, _m_s metres a second, _km_h, _v volts, _a amperes,
                     _ah ampere hours, _wh watt hours, _w watts, _c degrees Celsius, _hpa hectopascals, _deg degrees,
                     _s seconds. percent is 0 to 100.
Empty field          not known at that moment
0 and 1              no and yes

Good to know
current_a            above 0 leaves the battery, below 0 goes in
board_...            what the battery itself claims; percent, capacity_ah and range_km are the app's own answers
..._error            the likely error (one sigma)
altitude_ellipsoid_m the satellites' plain altitude; altitude_sea_level_m is above sea level
gps_time_ms          the satellites' own time for that position
finished             0 when the ride was still under way at the export
full_recording       1 when the ride has the files listed under "everything"
damaged_blocks       pieces of about ten seconds of one kind of data that could not be read and were left out
A gap in the recording means that it was switched off, or that the phone had stopped the app.
track.csv            time_ms is empty for rides made before the app kept it

motion.bin
Axes are the phone's: x to the right of the screen, y to its top, z out of the screen, however the phone was held.
Accelerometer in m/s2 with gravity in it, gyroscope in rad/s, magnetometer in microtesla. The format is described at
the top of read_motion.py.
