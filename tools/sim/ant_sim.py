#!/usr/bin/env python3
"""A pretend ANT battery board on a pretend scooter, for the debug build in the emulator.

    python3 tools/sim/ant_sim.py                     # a ride with one person, GPS pushed into emulator-5554
    python3 tools/sim/ant_sim.py --people 2 --start-percent 40 --speedup 20 --log /tmp/truth.csv

In the app choose "ANT-BLE24 simulated" (address sim:10.0.2.2:5599).

The battery is 20s NMC and really holds 31 Ah, though its label and the board say 45 Ah; the percentage the board
claims is wrong and drifts. The --log file holds the truth to compare the app with. Python 3, standard library only.
"""
import argparse
import csv
import math
import random
import socket
import struct
import subprocess
import threading
import time
from pathlib import Path

ADB = str(Path.home() / "Library/Android/sdk/platform-tools/adb")

# ---------- Battery ----------

CELLS = 20
WEAK = 12                # index of the weak cell, counted from 0
TRUE_AH = 31.0           # what the weak cell, and so the battery, really holds
OTHER_AH = 32.3
LABEL_AH = 45.0
CUT_V, CUT_BACK_V, OVER_V = 3.0, 3.2, 4.25

OCV = [(0, 3.00), (2, 3.20), (5, 3.35), (10, 3.46), (20, 3.56), (30, 3.62), (40, 3.67), (50, 3.73),
       (60, 3.81), (70, 3.90), (80, 3.99), (90, 4.08), (100, 4.19)]


def ocv(percent):
    percent = min(max(percent, -3.0), 101.0)
    for (p0, v0), (p1, v1) in zip(OCV, OCV[1:]):
        if percent <= p1:
            return v0 + (percent - p0) * (v1 - v0) / (p1 - p0)
    return OCV[-1][1] + (percent - 100) * 0.011


class Battery:
    def __init__(self, percent, claimed):
        rnd = random.Random(7)
        self.capacity = [OTHER_AH + rnd.uniform(-0.2, 0.2) for _ in range(CELLS)]
        self.r0 = [0.0030 * rnd.uniform(0.95, 1.05) for _ in range(CELLS)]
        self.capacity[WEAK] = TRUE_AH
        self.r0[WEAK] = 0.0044
        # Balanced when full, so every cell has given the same Ah since then.
        self.used = TRUE_AH * (1 - percent / 100)
        self.slow = [0.0] * CELLS
        self.claimed_ah = LABEL_AH * claimed / 100
        self.total_ah = 6214.0
        self.wh_out = 0.0
        self.temp = 29.0
        self.cut = False
        self.volts = [ocv(self.percent_of(i)) for i in range(CELLS)]
        self.low_for = 0.0

    def percent_of(self, i):
        return 100 * (1 - self.used / self.capacity[i])

    @property
    def percent(self):
        return max(0.0, self.percent_of(WEAK))

    @property
    def pack_v(self):
        return sum(self.volts)

    def step(self, amps, dt, drain):
        """[amps] positive when leaving the battery. [drain] multiplies only the charge used."""
        moved = amps * dt / 3600
        self.used = max(0.0, self.used + moved * drain)
        # The board counts 3 % too much and never knew where it started.
        self.claimed_ah = min(LABEL_AH, max(0.0, self.claimed_ah - moved * drain * 1.03))
        self.total_ah += abs(moved) * drain / 2
        self.wh_out += amps * self.pack_v * dt / 3600
        for i in range(CELLS):
            percent = self.percent_of(i)
            stiff = 1 + max(0.0, 15 - percent) / 12
            r1 = self.r0[i] * 0.6 * stiff
            self.slow[i] += (amps * r1 - self.slow[i]) * dt / 25
            self.volts[i] = ocv(percent) - amps * self.r0[i] * stiff - self.slow[i]
        self.temp += (amps * amps * 0.07 / 9000 - (self.temp - 28) / 5000) * dt
        self.low_for = self.low_for + dt if min(self.volts) < CUT_V else 0.0
        if self.low_for > 1.0:
            self.cut = True
        elif self.cut and amps < -0.5 and min(self.volts) > CUT_BACK_V:
            self.cut = False


# ---------- Ride ----------

# A made-up loop with a hill in it. WGS-84.
ROUTE = [  # lat, lon, metres above the sea, km/h
    (22.5470, 88.3610, 6, 38), (22.5535, 88.3560, 14, 40), (22.5580, 88.3525, 33, 35),
    (22.5610, 88.3510, 47, 30), (22.5685, 88.3520, 72, 38), (22.5720, 88.3545, 58, 45),
    (22.5750, 88.3580, 34, 45), (22.5800, 88.3670, 12, 48), (22.5790, 88.3780, 8, 42),
    (22.5700, 88.3830, 6, 45), (22.5650, 88.3815, 21, 38), (22.5610, 88.3790, 28, 35),
    (22.5530, 88.3720, 10, 42), (22.5470, 88.3610, 6, 40),
]


def metres(a, b):
    dy = math.radians(b[0] - a[0]) * 6371000
    dx = math.radians(b[1] - a[1]) * 6371000 * math.cos(math.radians(a[0]))
    return math.hypot(dx, dy)


class Scooter:
    def __init__(self, people):
        self.mass = 100 + 72 * people
        self.drag = 0.5 * 1.18 * (0.58 + 0.08 * (people - 1))
        self.at = [0.0]
        for a, b in zip(ROUTE, ROUTE[1:]):
            self.at.append(self.at[-1] + metres(a, b))
        self.length = self.at[-1]
        self.rnd = random.Random()
        self.distance = 0.0
        self.v = 0.0
        self.wait = 5.0
        self.plan_stop()

    def plan_stop(self):
        self.stop_at = self.distance + self.rnd.uniform(250, 900)

    def place(self, distance):
        d = distance % self.length
        i = next(k for k in range(1, len(self.at)) if d <= self.at[k])
        t = (d - self.at[i - 1]) / (self.at[i] - self.at[i - 1])
        a, b = ROUTE[i - 1], ROUTE[i]
        smooth = (1 - math.cos(math.pi * t)) / 2
        return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * smooth, b[3] / 3.6)

    def step(self, dt, volts, cut):
        """Moves on and returns the current the motor takes from the battery."""
        lights = 22 / volts
        lat, lon, height, limit = self.place(self.distance)
        slope = (self.place(self.distance + 5)[2] - self.place(self.distance - 5)[2]) / 10
        left = self.stop_at - self.distance
        if self.wait > 0:
            self.wait -= dt
            self.v = 0.0
            return 0.0 if cut else lights
        if left < 1.5:
            self.v = 0.0
            self.wait = self.rnd.uniform(6, 25)
            self.plan_stop()
            return 0.0 if cut else lights
        limit *= 1 + 0.06 * math.sin(self.distance / 70)
        target = min(limit, math.sqrt(2 * 1.3 * max(left - 1, 0.1)))
        wish = max(-2.2, min(1.4, (target - self.v) / 1.2))
        v = max(self.v, 0.5)
        road = 9.81 * self.mass * (0.013 + slope) + self.drag * v * v
        wheel = (self.mass * wish + road) * v
        if wheel > 0:
            electric = min(wheel / 0.82, 3000)
            if cut:
                electric = 0.0
            pull = electric * 0.82 / v - road
        else:
            electric = -min(-wheel * 0.45, 420) if v > 2.5 and not cut else 0.0
            pull = self.mass * wish                      # the brakes do the rest
        self.v = max(0.0, self.v + pull / self.mass * dt)
        self.distance += self.v * dt
        return 0.0 if cut else electric / volts + lights


# ---------- The board's bytes ----------

def crc(data):
    c = 0xFFFF
    for x in data:
        c ^= x
        for _ in range(8):
            c = (c >> 1) ^ 0xA001 if c & 1 else c >> 1
    return struct.pack("<H", c)


def frame(function, address, data, extra=False):
    body = bytes([0xA1, function]) + struct.pack("<HB", address, len(data)) + data
    marker = b"\xff\x0b\x00\x00"
    return b"\x7e" + body + crc(body) + (marker + crc(marker) if extra else b"") + b"\xaa\x55"


def millivolts(volts):
    return [max(0, min(65535, round(v * 1000 + random.uniform(-1, 1)))) for v in volts]


class World:
    def __init__(self, args):
        self.args = args
        start = 4.0 if args.cutoff else args.start_percent
        self.battery = Battery(start, min(100.0, start + 14))
        self.scooter = Scooter(args.people)
        self.lock = threading.Lock()
        self.began = time.monotonic()
        self.amps = 0.0          # as the board shows it, a little smoothed
        self.flat_out = 0.0

    def elapsed(self):
        return time.monotonic() - self.began

    def step(self, dt):
        with self.lock:
            b = self.battery
            if self.args.charge:
                amps = -8.0
                over = max(b.volts) - 4.19
                if over > 0:
                    amps = min(0.0, amps + 300 * over)
                if b.used <= 0:
                    amps = 0.0
            else:
                amps = self.scooter.step(dt, b.pack_v, b.cut)
            b.step(amps, dt, self.args.speedup)
            self.amps += (amps - self.amps) * min(1.0, dt / 0.4)

    def switches(self):
        """State codes of the outgoing and the incoming switch."""
        b = self.battery
        return (0x02 if b.cut else 0x01), (0x04 if self.args.charge and b.used <= 0 else 0x01)

    def status(self):
        with self.lock:
            b = self.battery
            mv = millivolts(b.volts)
            out, into = self.switches()
            state = 2 if self.amps < -0.3 else 4 if self.amps > 0.3 else 1
            t = round(b.temp)
            hi, lo = max(mv), min(mv)
            amps = round(self.amps * 10)
            watts = round(self.amps * b.pack_v)
            data = bytes([5, state, 4, CELLS]) + bytes(24)
            data += struct.pack(f"<{CELLS}H", *mv)
            data += struct.pack("<6h", t, t + 1, t, t - 1, t + 4, t + 2)
            data += struct.pack("<HhHH", round(sum(mv) / 10), amps, round(b.claimed_ah / LABEL_AH * 100), 100)
            data += bytes([out, into, 0, 0])
            data += struct.pack("<IIIiI", round(LABEL_AH * 1e6), round(b.claimed_ah * 1e6), round(b.total_ah * 1e3),
                                watts, 9_000_000 + int(self.elapsed()))
            data += struct.pack("<I6H", 0, hi, mv.index(hi) + 1, lo, mv.index(lo) + 1, hi - lo, sum(mv) // CELLS)
            data += struct.pack("<4HH", 2, 129, 124, 683, 0xFAF1)
            data += struct.pack("<4I", round(b.total_ah * 1e3), round(b.total_ah * 1e3), 3_000_000, 2_000_000)
            return frame(0x11, 0, data)

    def legacy_status(self):
        with self.lock:
            b = self.battery
            mv = millivolts(b.volts)
            out, into = self.switches()
            t = round(b.temp)
            hi, lo = max(mv), min(mv)
            data = struct.pack(">H", round(sum(mv) / 100)) + struct.pack(">32H", *(mv + [0] * (32 - CELLS)))
            data += struct.pack(">iBIII", round(self.amps * 10), round(b.claimed_ah / LABEL_AH * 100),
                                round(LABEL_AH * 1e6), round(b.claimed_ah * 1e6), round(b.total_ah * 1e3))
            data += struct.pack(">I6h", 9_000_000 + int(self.elapsed()), t + 4, t + 2, t, t, t, t)
            data += bytes([into, out, 0]) + struct.pack(">HHB", 1000, 23, 0)
            data += struct.pack(">iBHBHHB", round(self.amps * b.pack_v), mv.index(hi) + 1, hi, mv.index(lo) + 1, lo,
                                sum(mv) // CELLS, CELLS)
            data += struct.pack(">4HIH", 2, 129, 124, 683, 0, 0)
            return b"\xaa\x55\xaa\xff" + data + struct.pack(">H", sum(data) & 0xFFFF)


def settings_memory():
    memory = bytearray(0x400)
    for address, value in {0x00: OVER_V * 1000, 0x02: 4180, 0x04: 4300, 0x06: 4250, 0x08: 850, 0x0A: 836,
                           0x0C: CUT_V * 1000, 0x0E: CUT_BACK_V * 1000, 0x10: 2800, 0x12: 3000, 0x14: 600, 0x16: 640,
                           0x18: 500, 0x1A: 300, 0x98: 0xFAF1, 0x9A: CELLS}.items():
        struct.pack_into("<H", memory, address, round(value))
    struct.pack_into("<I", memory, 0xA2, round(LABEL_AH * 1e6))
    memory[0x26C:0x28C] = b"24BH".ljust(16, b"\0") + b"24BHUB00-211026A"
    return bytes(memory)


SETTINGS = settings_memory()


class Conversation:
    """What the board says over one connection, whatever carries the bytes: this file's socket or ant_ble.py's radio."""

    def __init__(self, world, args):
        self.world, self.args = world, args
        self.open = args.password is None
        self.buffer = b""

    def feed(self, got):
        """Takes bytes from the app and returns the replies to send."""
        self.buffer += got
        replies = []
        while True:
            request, self.buffer = self.take(self.buffer)
            if request is None:
                return replies
            reply = self.answer(request)
            if reply:
                replies.append(reply)

    @staticmethod
    def take(buffer):
        while buffer:
            if buffer[0] == 0xDB:
                return (buffer[:6], buffer[6:]) if len(buffer) >= 6 else (None, buffer)
            if buffer[0] == 0x7E:
                if len(buffer) < 6:
                    return None, buffer
                size = 10 + (buffer[5] if buffer[2] == 0x23 else 0)
                if len(buffer) < size:
                    return None, buffer
                request, rest = buffer[:size], buffer[size:]
                if crc(request[1:-4]) == request[-4:-2] and request[-2:] == b"\xaa\x55":
                    return request, rest
            buffer = buffer[1:]
        return None, buffer

    def answer(self, request):
        if self.args.legacy:
            return self.world.legacy_status() if self.open and request == b"\xdb\xdb\0\0\0\0" else None
        if request[0] != 0x7E:
            return None
        function, address, size = request[2], request[3] | request[4] << 8, request[5]
        if function == 0x23:
            if address != 0x014A or len(request) != 18:
                return None
            self.open = self.open or request[6:-4] == self.args.password.encode()[:8].ljust(8, b"\0")
            print("login", "accepted" if self.open else "refused", flush=True)
            return frame(0x43, 0x014A, b"\x05\x00") if self.open else None
        if function not in (0x01, 0x02):
            print(f"REFUSED: the app asked for function 0x{function:02x}, which could change the board", flush=True)
            return None
        if not self.open:
            return None
        if function == 0x01:
            return self.world.status()
        return frame(0x12, address, SETTINGS[address:address + size], extra=True)


class Board:
    def __init__(self, world, args):
        self.world, self.args = world, args
        self.server = socket.create_server(("127.0.0.1", args.port))
        self.client = None

    def away(self):
        t = self.args.drop_after
        return t is not None and t <= self.world.elapsed() < t + 20

    def run(self):
        while True:
            client, _ = self.server.accept()
            if self.away():
                client.close()
                continue
            # Like the real one, it talks to one app at a time.
            if self.client:
                self.hang_up()
            self.client = client
            threading.Thread(target=self.talk, args=(client,), daemon=True).start()

    def hang_up(self):
        client, self.client = self.client, None
        if client:
            try:
                client.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

    def talk(self, client):
        print("connected", flush=True)
        client.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        conversation = Conversation(self.world, self.args)
        try:
            while got := client.recv(256):
                for reply in conversation.feed(got):
                    self.send(client, reply)
        except OSError:
            pass
        print("disconnected", flush=True)
        client.close()

    @staticmethod
    def send(client, data):
        for i in range(0, len(data), 20):
            client.sendall(data[i:i + 20])
            time.sleep(0.008)


def push_gps(world, serial):
    warned = False
    while True:
        began = time.monotonic()
        with world.lock:
            s = world.scooter
            lat, lon, height, _ = s.place(s.distance)
            knots = s.v * 1.943844
        moving = knots > 0.5
        noise = 1.5 / 111000 if moving else 0.4 / 111000
        command = [ADB, "-s", serial, "emu", "geo", "fix", f"{lon + random.gauss(0, noise):.7f}",
                   f"{lat + random.gauss(0, noise):.7f}", f"{height + random.gauss(0, 1.5):.1f}", "11", f"{knots:.2f}"]
        try:
            done = subprocess.run(command, capture_output=True, text=True, timeout=5)
            failed = (done.stdout + done.stderr).strip() if done.returncode or "KO" in done.stdout else ""
        except (OSError, subprocess.TimeoutExpired) as e:
            failed = str(e)
        if failed and not warned:
            print("GPS not delivered:", failed, flush=True)
        warned = bool(failed)
        time.sleep(max(0.0, 1.0 - (time.monotonic() - began)))


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--people", type=int, choices=(1, 2), default=1)
    p.add_argument("--start-percent", type=float, default=74.0, help="the true percentage; the board claims 14 more")
    p.add_argument("--speedup", type=float, default=1.0, help="drain (or fill) the battery this many times faster")
    p.add_argument("--legacy", action="store_true", help="answer like the older boards")
    p.add_argument("--charge", action="store_true", help="stand still on the charger")
    p.add_argument("--cutoff", action="store_true", help="start almost empty, so that the board cuts off soon")
    p.add_argument("--drop-after", type=float, metavar="S", help="lose the link after S seconds, for 20 seconds")
    p.add_argument("--password", help="stay silent until this password is given")
    p.add_argument("--no-gps", action="store_true")
    p.add_argument("--serial", default="emulator-5554")
    p.add_argument("--port", type=int, default=5599)
    p.add_argument("--log", metavar="FILE", help="write the truth here, one line a second")
    args = p.parse_args()

    world = World(args)
    board = Board(world, args)
    threading.Thread(target=board.run, daemon=True).start()
    if not args.no_gps:
        threading.Thread(target=push_gps, args=(world, args.serial), daemon=True).start()
    log = open(args.log, "w", newline="") if args.log else None
    out = csv.writer(log) if log else None
    if out:
        out.writerow("time_ms true_percent board_percent true_ah_left speed_kmh altitude_m km wh_out amps volts "
                     "weakest_v cut".split())
    print(f"battery on 127.0.0.1:{args.port}, true {world.battery.percent:.0f} %, "
          f"board claims {world.battery.claimed_ah / LABEL_AH * 100:.0f} %", flush=True)

    last = time.monotonic()
    second = 0
    was_away = was_cut = False
    try:
        while True:
            time.sleep(0.1)
            now = time.monotonic()
            for _ in range(max(1, min(50, round((now - last) / 0.1)))):
                world.step(0.1)
            last = now
            if board.away() and not was_away:
                print("link lost for 20 s", flush=True)
                board.hang_up()
            was_away = board.away()
            if world.battery.cut and not was_cut:
                print("battery cut off", flush=True)
            was_cut = world.battery.cut
            if int(world.elapsed()) == second:
                continue
            second = int(world.elapsed())
            with world.lock:
                b, s = world.battery, world.scooter
                row = [round(time.time() * 1000), f"{b.percent:.2f}", f"{b.claimed_ah / LABEL_AH * 100:.1f}",
                       f"{max(0.0, TRUE_AH - b.used):.3f}", f"{s.v * 3.6:.1f}", f"{s.place(s.distance)[2]:.1f}",
                       f"{s.distance / 1000:.3f}", f"{b.wh_out:.2f}", f"{world.amps:.1f}", f"{b.pack_v:.2f}",
                       f"{min(b.volts):.3f}", int(b.cut)]
            if out:
                out.writerow(row)
                log.flush()
            if second % 30 == 0:
                print(f"{second:5d} s  true {row[1]} %  board {row[2]} %  {row[4]} km/h  {row[6]} km  {row[7]} Wh",
                      flush=True)
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
