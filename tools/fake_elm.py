"""A fake ELM327 on real (virtual-radio) Bluetooth, for testing against the Android emulator.

Usage: fake_elm.py classic|ble [transport]     default transport: android-netsim
Touch the file named in $FAKE_ELM_CTL with "off" to drop the link and stop accepting, "on" to resume,
"mute" to stay connected but stop answering.
"""
import asyncio, math, os, sys, time
from bumble.core import UUID, AdvertisingData
from bumble.device import Device, DeviceConfiguration, AdvertisingType
from bumble.gatt import Service, Characteristic, CharacteristicValue
from bumble.hci import Address
from bumble.pairing import PairingConfig, PairingDelegate
from bumble.rfcomm import Server, make_service_sdp_records
from bumble.transport import open_transport

CTL = os.environ.get("FAKE_ELM_CTL", "/tmp/fake_elm.ctl")
def ctl():
    try: return open(CTL).read().strip() or "on"
    except OSError: return "on"

T0 = time.time()
def value(p):
    t = time.time() - T0; w = lambda per, amp: amp * math.sin(2 * math.pi * t / per)
    u = lambda x: [int(x) >> 8, int(x) & 255]
    have = [4, 5, 6, 7, 8, 9, 0x0C, 0x0D, 0x13, 0x14, 0x15, 0x18, 0x19, 0x20, 0x3C, 0x3D]
    if p in (0, 0x20):
        b = [0] * 4
        for q in have:
            i = q - p - 1
            if 0 <= i < 32: b[i // 8] |= 0x80 >> (i % 8)
        return b
    return {4: [60], 5: [134], 6: [int(128 + w(3, 4))], 7: [140], 8: [int(128 + w(4, 4))], 9: [134], 0x0C: u((900 + w(5, 200)) * 4), 0x0D: [0], 0x13: [0x33],
            0x14: [int(90 + w(2, 70)), 0x80], 0x15: [130, 255], 0x18: [int(90 + w(2, 65)), 0x80], 0x19: [70, 255], 0x3C: u(5290), 0x3D: u(5200)}.get(p)

def frame(d):
    h = lambda x: "".join("%02X" % i for i in x)
    if len(d) <= 7: return "7E8" + h([len(d)] + d)
    out = ["7E8" + h([0x10, len(d)] + d[:6])]; rest = d[6:]
    for i in range(0, len(rest), 7): out.append("7E8" + h([0x21 + i // 7] + (rest[i:i + 7] + [0] * 7)[:7]))
    return "\r".join(out)

def answer(c):
    if c in ("ATZ", "ATI"): return "\r\rELM327 v1.5"
    if c == "ATDPN": return "A6"
    if c == "ATRV": return "14.1V"
    if c.startswith("AT"): return "OK"
    if c.startswith("01"):
        b = c[2:]; b = b[:-1] if len(b) % 2 else b; d = [0x41]
        for i in range(0, len(b), 2):
            v = value(int(b[i:i + 2], 16))
            if v: d += [int(b[i:i + 2], 16)] + v
        return frame(d) if len(d) > 1 else "NO DATA"
    if c == "03": return frame([0x43, 1, 4, 0x30])
    if c == "07": return frame([0x47, 1, 3, 0])
    if c == "020200": return frame([0x42, 2, 0, 4, 0x30])
    return "NO DATA"

class Elm:
    def __init__(self, write): self.buf = b""; self.echo = True; self.write = write
    def feed(self, data):
        self.buf += data
        while b"\r" in self.buf:
            line, self.buf = self.buf.split(b"\r", 1); c = line.decode("latin1").strip().upper()
            print("<", c, flush=True)
            if ctl() == "mute": continue
            asyncio.get_running_loop().call_later(0.03, self.reply, c)
    def reply(self, c):
        self.write(((c + "\r" if self.echo else "") + (answer(c) if c else "") + "\r\r>").encode()); 
        if c == "ATE0": self.echo = False

async def main():
    mode = sys.argv[1]; where = sys.argv[2] if len(sys.argv) > 2 else "android-netsim"
    async with await open_transport(where) as t:
        cfg = DeviceConfiguration(name="OBDII" if mode == "classic" else "V-LINK LE", address=Address("F0:F1:F2:F3:F4:%s" % ("01" if mode == "classic" else "02")))
        cfg.classic_enabled = mode == "classic"; cfg.le_enabled = mode == "ble"; cfg.class_of_device = 0x1F00
        dev = Device.from_config_with_hci(cfg, t.source, t.sink)
        dev.pairing_config_factory = lambda c: PairingConfig(sc=True, mitm=False, bonding=True, delegate=PairingDelegate(PairingDelegate.IoCapability.NO_OUTPUT_NO_INPUT))
        conns = set()
        dev.on("connection", lambda c: (print("connected", c.peer_address, flush=True), conns.add(c), c.on("disconnection", lambda r: (conns.discard(c), print("disconnected", r, flush=True)))))
        if mode == "classic":
            srv = Server(dev)
            def accepted(dlc): print("serial port open", flush=True); e = Elm(dlc.write); dlc.sink = e.feed
            ch = srv.listen(accepted); dev.sdp_service_records = {0x10001: make_service_sdp_records(0x10001, ch, UUID("00001101-0000-1000-8000-00805F9B34FB"))}
            await dev.power_on(); await dev.set_discoverable(True); await dev.set_connectable(True)
        else:
            n = Characteristic("FFF1", Characteristic.Properties.NOTIFY, Characteristic.READABLE, b"")
            e = Elm(lambda d: asyncio.ensure_future(chunks(d)))
            async def chunks(d):
                for i in range(0, len(d), 20): await dev.notify_subscribers(n, d[i:i + 20])
            w = Characteristic("FFF2", Characteristic.Properties.WRITE | Characteristic.Properties.WRITE_WITHOUT_RESPONSE, Characteristic.WRITEABLE, CharacteristicValue(write=lambda c, v: e.feed(bytes(v))))
            dev.add_service(Service("FFF0", [n, w])); await dev.power_on()
            dev.advertising_data = bytes(AdvertisingData([(AdvertisingData.COMPLETE_LOCAL_NAME, b"V-LINK LE"), (AdvertisingData.FLAGS, bytes([6]))]))
            dev.on("connection", lambda c: setattr(e, "echo", True)); await dev.start_advertising(auto_restart=True)
        print("ready", mode, flush=True); was = "on"
        while True:
            await asyncio.sleep(0.3); now = ctl()
            if now == was: continue
            was = now; print("control:", now, flush=True)
            if mode == "classic": await dev.set_connectable(now != "off")
            elif now == "off": await dev.stop_advertising()
            else: await dev.start_advertising(auto_restart=True)
            if now == "off":
                for c in list(conns): await c.disconnect()

asyncio.run(main())
