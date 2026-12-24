#!/usr/bin/env python3
"""Turns the motion.bin of a ride into tables.

    python3 read_motion.py 2026-12-24_20-10/motion.bin

writes accelerometer.csv, gyroscope.csv and magnetometer.csv next to it, or into the folder given as a second argument.
Python 3, nothing to install.

motion.bin is a row of blocks of about ten seconds, each complete in itself. All numbers little endian:

     0  "SZRB"
     4  u8  version, 1
     5  u8  sensor: 1 accelerometer (m/s2), 2 gyroscope (rad/s), 3 magnetometer (uT)
     6  u8  kind, 1 = samples
     7  u8  channels, 3 = x, y, z
     8  u32 count of samples
    12  i64 time of the first sample, nanoseconds since 1970 UTC
    20  i64 time of the last sample
    28  u32 nanoseconds in one time step
    32  f64 scale: stored number * scale = value
    40  u32 length of the content unpacked
    44  u32 length of the content as it follows, zlib
    48  u32 CRC-32 of the content as it follows
    52  u32 CRC-32 of bytes 0 to 51
    56  the content

The content is a list of whole numbers, 7 bits a byte, lowest first, the high bit set when more follows; 0 1 2 3 4
stand for 0 -1 1 -2 2. First count - 1 of them for the times: the change of the gap to the sample before, in time steps,
starting from a gap of 0. Then for x, y and z in turn count of them: the difference to the value before, starting from 0.
"""
import os
import struct
import sys
import zlib

HEADER = struct.Struct("<4s4BI2qId4I")
SENSORS = {1: ("accelerometer.csv", "m_s2"), 2: ("gyroscope.csv", "rad_s"), 3: ("magnetometer.csv", "ut")}


def blocks(file):
    """Yields (header fields, content). Skips what is damaged and goes on at the next block."""
    data, at, damaged, lost = b"", 0, 0, False
    while True:
        if len(data) - at < 1 << 20:
            more = file.read(1 << 22)
            data, at = data[at:] + more, 0
        if len(data) - at < HEADER.size:
            break
        head = data[at:at + HEADER.size]
        fields = HEADER.unpack(head)
        length = fields[11]
        end = at + HEADER.size + length
        if fields[0] == b"SZRB" and zlib.crc32(head[:52]) == fields[13]:
            if end > len(data):
                data, at = data[at:] + file.read(length), 0
                end = HEADER.size + length
                if end > len(data):
                    damaged += 1
                    break
            content = data[at + HEADER.size:end]
            if zlib.crc32(content) == fields[12]:
                yield fields, zlib.decompress(content)
                at, lost = end, False
                continue
            lost = False
        if not lost:
            damaged, lost = damaged + 1, True
        found = data.find(b"SZRB", at + 1)
        at = found if found >= 0 else max(at + 1, len(data) - 3)
    if damaged:
        print(f"{damaged} damaged blocks left out", file=sys.stderr)


def numbers(content):
    value = shift = 0
    for byte in content:
        value |= (byte & 0x7F) << shift
        if byte & 0x80:
            shift += 7
        else:
            yield (value >> 1) ^ -(value & 1)
            value = shift = 0


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    source = sys.argv[1]
    folder = sys.argv[2] if len(sys.argv) > 2 else os.path.dirname(os.path.abspath(source))
    outputs, counts, spans = {}, {}, {}
    with open(source, "rb") as file:
        for fields, content in blocks(file):
            _, version, sensor, kind, channels, count, start, last, step, scale = fields[:10]
            if version != 1 or kind != 1 or sensor not in SENSORS:
                continue
            n = numbers(content)
            times, gap = [0], 0
            for _ in range(count - 1):
                gap += next(n)
                times.append(times[-1] + gap)
            columns = []
            for _ in range(channels):
                value, column = 0, []
                for _ in range(count):
                    value += next(n)
                    column.append(value * scale)
                columns.append(column)
            name, unit = SENSORS[sensor]
            if sensor not in outputs:
                outputs[sensor] = open(os.path.join(folder, name), "w", newline="\n")
                outputs[sensor].write(f"time_ms,x_{unit},y_{unit},z_{unit}\n")
                counts[sensor], spans[sensor] = 0, [start, last]
            outputs[sensor].writelines(
                "%.2f,%.5f,%.5f,%.5f\n" % ((start + t * step) / 1e6, *row) for t, *row in zip(times, *columns))
            counts[sensor] += count
            spans[sensor][1] = last
    for sensor, out in sorted(outputs.items()):
        out.close()
        seconds = (spans[sensor][1] - spans[sensor][0]) / 1e9
        print(f"{SENSORS[sensor][0]}: {counts[sensor]} samples over {seconds:.1f} s")


if __name__ == "__main__":
    main()
