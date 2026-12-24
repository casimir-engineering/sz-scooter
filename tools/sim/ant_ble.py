#!/usr/bin/env python3
"""A pretend ANT battery board on the Android emulator's own Bluetooth radio (netsim).

    uv run --no-project --with bumble==0.0.220 python tools/sim/ant_ble.py
    ... python tools/sim/ant_ble.py --random --password 12345678
    ... python tools/sim/ant_ble.py --away-after 20 --away-for 60

The app's scan finds it like a real board. The battery and its answers are those of ant_sim.py; name, services,
handles' properties, 20-byte notifications, connection timing and the silence of its advertising while connected are
those of real boards in Bluetooth captures. Every emulator on this computer shares one netsim and can see it.

While it runs: kill -USR1 hangs up, kill -USR2 takes the board out of reach, or brings it back. Signal the Python
process alone: uv passes signals on, so signalling both counts twice.
"""
import argparse
import asyncio
import os
import platform
import signal
import struct
import threading
import time
from pathlib import Path

import grpc.aio
from bumble.att import Attribute
from bumble.core import AdvertisingData
from bumble.device import Device
from bumble.gatt import Characteristic, CharacteristicValue, Service
from bumble.hci import Address, OwnAddressType
from bumble.transport.common import PumpedPacketSink, PumpedPacketSource, PumpedTransport
from bumble.transport.grpc_protobuf.netsim.common_pb2 import ChipKind
from bumble.transport.grpc_protobuf.netsim.hci_packet_pb2 import HCIPacket
from bumble.transport.grpc_protobuf.netsim.packet_streamer_pb2 import PacketRequest
from bumble.transport.grpc_protobuf.netsim.packet_streamer_pb2_grpc import PacketStreamerStub
from bumble.transport.grpc_protobuf.netsim.startup_pb2 import Chip, ChipInfo, DeviceInfo

import ant_sim


def say(*words):
    print(time.strftime("%H:%M:%S.") + f"{int(time.time() * 1000) % 1000:03d}", *words, flush=True)


async def radio(port, name, address):
    """Joins the emulators' radio. Bumble's own opener cannot ask for a fixed public address, so this one does."""
    channel = grpc.aio.insecure_channel(f"localhost:{port}")
    stream = PacketStreamerStub(channel).StreamPackets()
    await stream.write(PacketRequest(initial_info=ChipInfo(
        name=name,
        # netsim takes it lowest byte first.
        chip=Chip(kind=ChipKind.BLUETOOTH, manufacturer="sim", address=":".join(reversed(address.split(":")))),
        device_info=DeviceInfo(name=name, kind="BUMBLE", arch=platform.machine()),
    )))

    async def read():
        packet = (await stream.read()).hci_packet
        return bytes([packet.packet_type]) + packet.packet

    async def write(packet):
        await stream.write(PacketRequest(hci_packet=HCIPacket(packet_type=packet[0], packet=packet[1:])))

    class Radio(PumpedTransport):
        async def close(self):
            await super().close()
            stream.cancel()
            await channel.close()

    transport = Radio(PumpedPacketSource(read), PumpedPacketSink(write))
    transport.start()
    return transport


class BleBoard:
    def __init__(self, world, args):
        self.world, self.args = world, args
        self.transport = self.device = self.connection = self.ffe1 = None
        self.conversation = None
        self.sending = asyncio.Lock()
        self.advertising = False

    @property
    def here(self):
        return self.transport is not None

    async def arrive(self):
        if self.here:
            return
        a = self.args
        self.transport = await radio(a.netsim_port, a.name, a.address)
        self.device = Device.with_hci(a.name, Address(a.address), self.transport.source, self.transport.sink)
        # As captured: 0x1c, that is write, write without response and notify; and a second one that is never used.
        write = CharacteristicValue(write=self.on_write)
        p = Characteristic.Properties
        way = p.NOTIFY if a.neighbour else p.WRITE | p.WRITE_WITHOUT_RESPONSE
        self.ffe1 = Characteristic("FFE1", way | p.NOTIFY, Attribute.WRITEABLE, write)
        ffe2 = Characteristic("FFE2", p.WRITE | p.WRITE_WITHOUT_RESPONSE, Attribute.WRITEABLE, write)
        self.device.add_service(Service("FFE0", [self.ffe1, ffe2]))
        if a.confirmed_only:
            self.device.gatt_server.on_att_write_command = lambda *_: None
        self.device.on("connection", self.on_connection)
        await self.device.power_on()
        await self.advertise()
        say("in reach as", self.device.random_address if a.random else self.device.public_address)

    async def leave(self):
        """Gone from one moment to the next: the phone hears nothing more, not even a goodbye."""
        if not self.here:
            return
        transport, self.transport, self.connection = self.transport, None, None
        await transport.close()
        say("out of reach")

    async def advertise(self):
        short = struct.pack("<H", 0xFFE0)
        name = self.args.name.encode()
        kind = AdvertisingData
        parts = [(kind.FLAGS, b"\x06"), (kind.COMPLETE_LIST_OF_16_BIT_SERVICE_CLASS_UUIDS, short)]
        name_part = [(kind.COMPLETE_LOCAL_NAME, name)]
        here, asked = (parts, name_part) if self.args.name_when_asked else (parts + name_part, [])
        await self.device.start_advertising(
            own_address_type=OwnAddressType.RANDOM if self.args.random else OwnAddressType.PUBLIC,
            advertising_data=bytes(AdvertisingData(here)), scan_response_data=bytes(AdvertisingData(asked)),
            advertising_interval_min=self.args.interval, advertising_interval_max=self.args.interval,
        )

    def on_connection(self, connection):
        say("connected by", connection.peer_address)
        self.connection = connection
        self.told = False
        self.conversation = ant_sim.Conversation(self.world, self.args)
        connection.on("disconnection", lambda reason: self.on_disconnection(connection, reason))
        connection.on("connection_att_mtu_update", lambda: say("mtu", connection.att_mtu))
        asyncio.ensure_future(self.greet(connection))

    async def greet(self, connection):
        if self.args.refuse > 0:
            self.args.refuse -= 1
            say("refusing")
            await connection.disconnect()
            return
        try:
            await connection.update_parameters(15, 25, 0, 6000, use_l2cap=True)     # as captured
        except Exception as e:
            say("connection timing:", e)

    def on_disconnection(self, connection, reason):
        say(f"disconnected, reason 0x{reason:02x}")
        if self.connection is connection:
            self.connection = None
        if self.here:
            asyncio.ensure_future(self.again())

    async def again(self):
        await asyncio.sleep(self.args.quiet_after)
        if self.here and not self.connection:
            await self.advertise()
            say("advertising again")

    async def hang_up(self):
        if self.connection:
            say("hanging up")
            await self.connection.disconnect()

    def on_write(self, connection, value):
        if self.args.verbose:
            say("<", value.hex())
        if self.args.silent:
            return
        for reply in self.conversation.feed(value):
            asyncio.ensure_future(self.reply(connection, reply))

    async def reply(self, connection, data):
        await asyncio.sleep(self.args.slow)
        async with self.sending:
            size = connection.att_mtu - 3 if self.args.big else 20
            for i in range(0, len(data), size):
                if self.connection is not connection:
                    return
                await self.device.notify_subscriber(connection, self.ffe1, data[i:i + size])
            if not self.told:
                self.told = True
                say("first answer given")


def netsim_port():
    ini = Path(os.environ.get("TMPDIR", "/tmp")) / "netsim.ini"
    return int(dict(line.split("=") for line in ini.read_text().split())["grpc.port"])


async def run(args):
    world = ant_sim.World(args)
    if not args.no_gps:
        threading.Thread(target=ant_sim.push_gps, args=(world, args.serial), daemon=True).start()
    board = BleBoard(world, args)
    await board.arrive()
    loop = asyncio.get_running_loop()
    done = asyncio.Event()

    def toggle():
        asyncio.ensure_future(board.leave() if board.here else board.arrive())

    loop.add_signal_handler(signal.SIGUSR1, lambda: asyncio.ensure_future(board.hang_up()))
    loop.add_signal_handler(signal.SIGUSR2, toggle)
    for s in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(s, done.set)

    async def events():
        if args.drop_after:
            await asyncio.sleep(args.drop_after)
            await board.hang_up()
        if args.away_after:
            await asyncio.sleep(args.away_after)
            await board.leave()
            await asyncio.sleep(args.away_for)
            await board.arrive()

    asyncio.ensure_future(events())
    last = time.monotonic()
    while not done.is_set():
        await asyncio.sleep(0.1)
        now = time.monotonic()
        for _ in range(max(1, min(50, round((now - last) / 0.1)))):
            world.step(0.1)
        last = now
    await board.leave()


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--name", default="ANT-BLE24BHUB-0042")
    p.add_argument("--random", action="store_true", help="a random static address instead of a public one")
    p.add_argument("--address", help="another address than the usual one")
    p.add_argument("--legacy", action="store_true", help="answer like the older boards")
    p.add_argument("--confirmed-only", action="store_true", help="ignore requests sent without asking for a confirmation")
    p.add_argument("--neighbour", action="store_true", help="take requests on FFE2 only")
    p.add_argument("--password", help="stay silent until this password is given")
    p.add_argument("--silent", action="store_true", help="never answer anything")
    p.add_argument("--slow", type=float, default=0.06, metavar="S", help="time before each answer (real boards: 0.06)")
    p.add_argument("--big", action="store_true", help="notifications as large as the MTU allows, instead of 20 bytes")
    p.add_argument("--refuse", type=int, default=0, metavar="N", help="hang up on the first N connections at once")
    p.add_argument("--drop-after", type=float, metavar="S", help="hang up after S seconds")
    p.add_argument("--away-after", type=float, metavar="S", help="go out of reach after S seconds")
    p.add_argument("--away-for", type=float, default=60, metavar="S")
    p.add_argument("--quiet-after", type=float, default=0.3, metavar="S", help="pause before advertising again")
    p.add_argument("--interval", type=float, default=100, metavar="MS", help="time between advertisements")
    p.add_argument("--name-when-asked", action="store_true", help="the name only in the scan response")
    p.add_argument("--verbose", action="store_true", help="print what the app sends")
    p.add_argument("--people", type=int, choices=(1, 2), default=1)
    p.add_argument("--start-percent", type=float, default=74.0)
    p.add_argument("--speedup", type=float, default=1.0)
    p.add_argument("--charge", action="store_true")
    p.add_argument("--no-gps", action="store_true")
    p.add_argument("--serial", default="emulator-5554", help="where the GPS goes")
    p.add_argument("--netsim-port", type=int, default=0)
    args = p.parse_args()
    args.cutoff = False
    # A random static address has its two highest bits set.
    args.address = args.address or ("C4:11:0A:17:24:42" if args.random else "20:22:11:17:24:42")
    args.netsim_port = args.netsim_port or netsim_port()
    asyncio.run(run(args))


if __name__ == "__main__":
    main()
