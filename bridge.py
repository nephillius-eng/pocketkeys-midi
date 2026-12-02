#!/usr/bin/env python3
"""
PocketKeys bridge
=================
Phone browser  --(Wi-Fi or USB, WebSocket)-->  this script  -->  virtual MIDI port  -->  FL Studio

It does two things on ONE port (default 8000):
  * serves the controller page (index.html) at  http://<your-pc-ip>:8000
  * receives raw MIDI bytes from the phone at  ws://<your-pc-ip>:8000/ws  and writes
    them to a MIDI output port (on Windows: a loopMIDI port that FL Studio listens to).

Usage:
  python bridge.py                 # auto-picks a loopMIDI / loopback port
  python bridge.py --list          # list MIDI output ports
  python bridge.py --port "loopMIDI Port"
  python bridge.py --port "GS Wavetable"   # quick test: phone plays Windows' built-in synth, no DAW needed
  python bridge.py --https         # self-signed HTTPS (unlocks tilt sensors + screen wake-lock on phones)
"""
from __future__ import annotations

import argparse
import asyncio
import datetime
import functools
import ipaddress
import re
import socket
import ssl
import sys
from pathlib import Path

try:
    import rtmidi
except ImportError:
    sys.exit("Missing 'python-rtmidi'.  Run:  pip install -r requirements.txt")
try:
    from websockets.asyncio.server import serve
    from websockets.datastructures import Headers
    from websockets.exceptions import ConnectionClosed
    from websockets.http11 import Response
except ImportError:
    sys.exit("Missing/old 'websockets' (need >= 13).  Run:  pip install -r requirements.txt")

HERE = Path(__file__).resolve().parent
INDEX = HERE / "index.html"
PREFERRED = ("pocketkeys", "loopmidi", "loopback", "phone", "virtual")
NEVER_AUTO = ("wavetable", "microsoft gs", "midi through")


# --------------------------------------------------------------------------- MIDI
class MidiOut:
    def __init__(self, want: str | None, virtual_name: str = "PocketKeys"):
        self.out = rtmidi.MidiOut()
        ports = self.out.get_ports()
        idx = None
        if want:
            for i, p in enumerate(ports):
                if want.lower() in p.lower():
                    idx = i
                    break
            if idx is None:
                self._fail(f"No MIDI output port matches '{want}'.", ports)
        else:
            for key in PREFERRED:
                for i, p in enumerate(ports):
                    pl = p.lower()
                    if key in pl and not any(n in pl for n in NEVER_AUTO):
                        idx = i
                        break
                if idx is not None:
                    break

        if idx is not None:
            self.out.open_port(idx)
            self.name = ports[idx]
        elif sys.platform != "win32":
            # macOS / Linux can create a virtual port directly - no extra software.
            self.out.open_virtual_port(virtual_name)
            self.name = f"{virtual_name} (virtual)"
        else:
            self._fail("No virtual MIDI port found.", ports)

    @staticmethod
    def _fail(reason: str, ports: list[str]):
        print(f"\n  !! {reason}")
        print("     Windows can't create a virtual MIDI cable by itself. Fix in 1 minute:")
        print("     1. Install loopMIDI (free):  https://www.tobias-erichsen.de/software/loopmidi.html")
        print("     2. Open it, type a name like  PocketKeys  and press  +")
        print("     3. Run this bridge again.")
        print("\n     MIDI outputs I can see right now:")
        for p in ports or ["(none)"]:
            print(f"       - {p}")
        sys.exit(1)

    def send(self, msg):
        self.out.send_message(msg)


def msg_len(status: int) -> int:
    if status >= 0xF0:
        return {0xF1: 2, 0xF2: 3, 0xF3: 2}.get(status, 1)
    return 2 if (status & 0xF0) in (0xC0, 0xD0) else 3


# --------------------------------------------------------------------------- HTTP + WS
def process_request(connection, request):
    path = request.path.split("?", 1)[0]
    if path == "/ws":
        return None  # continue with the WebSocket handshake
    if path in ("/", "/index.html"):
        body = INDEX.read_bytes()
        return Response(200, "OK", Headers([
            ("Content-Type", "text/html; charset=utf-8"),
            ("Content-Length", str(len(body))),
            ("Cache-Control", "no-store"),
            ("Connection", "close"),
        ]), body)
    if re.fullmatch(r"/sounds/(index\.json|[a-z0-9_]+/\d+\.mp3)", path):
        f = HERE / path.lstrip("/")
        if f.is_file():
            body = f.read_bytes()
            return Response(200, "OK", Headers([
                ("Content-Type", "audio/mpeg" if path.endswith(".mp3") else "application/json"), ("Content-Length", str(len(body))),
                ("Cache-Control", "max-age=86400" if path.endswith(".mp3") else "no-store"), ("Connection", "close"),
            ]), body)
    if path.startswith("/fonts/") and path.endswith(".woff2") and "/" not in path[7:] and ".." not in path:
        f = HERE / "fonts" / path[7:]
        if f.is_file():
            body = f.read_bytes()
            return Response(200, "OK", Headers([("Content-Type", "font/woff2"), ("Content-Length", str(len(body))), ("Connection", "close")]), body)
    body = b"Not found"
    return Response(404, "Not Found", Headers([
        ("Content-Type", "text/plain"), ("Content-Length", str(len(body))), ("Connection", "close"),
    ]), body)


async def handler(ws, midi: MidiOut, verbose: bool):
    peer = ws.remote_address[0] if ws.remote_address else "?"
    print(f"  + phone connected: {peer}")
    sounding: set[tuple[int, int]] = set()
    channels: set[int] = set()
    count = 0
    try:
        async for data in ws:
            if isinstance(data, str):
                if data.startswith("p"):          # latency ping -> echo back
                    await ws.send(data)
                continue
            i, n = 0, len(data)
            while i < n:
                st = data[i]
                if st < 0x80:                     # stray data byte, skip
                    i += 1
                    continue
                ln = msg_len(st)
                m = data[i:i + ln]
                if len(m) < ln:
                    break
                midi.send(list(m))
                count += 1
                hi, ch = st & 0xF0, st & 0x0F
                if st < 0xF0:
                    channels.add(ch)
                if hi == 0x90 and m[2] > 0:
                    sounding.add((ch, m[1]))
                elif hi == 0x80 or (hi == 0x90 and m[2] == 0):
                    sounding.discard((ch, m[1]))
                if verbose:
                    print("    ", " ".join(f"{b:02X}" for b in m))
                i += ln
    except ConnectionClosed:
        pass
    finally:
        # Never leave stuck notes / held sustain if Wi-Fi drops mid-chord.
        for ch, note in sounding:
            midi.send([0x80 | ch, note, 0])
        for ch in channels:
            midi.send([0xB0 | ch, 64, 0])
        print(f"  - phone disconnected: {peer}  ({count} MIDI messages)")


# --------------------------------------------------------------------------- helpers
def lan_ips() -> list[str]:
    ips = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))     # no packet is sent; just picks the LAN interface
        ips.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in ips and not ip.startswith("127."):
                ips.append(ip)
    except OSError:
        pass
    return ips or ["127.0.0.1"]


def make_ssl(ips: list[str]) -> ssl.SSLContext:
    cert_dir = HERE / "certs"
    cert, key = cert_dir / "cert.pem", cert_dir / "key.pem"
    if not (cert.exists() and key.exists()):
        try:
            from cryptography import x509
            from cryptography.hazmat.primitives import hashes, serialization
            from cryptography.hazmat.primitives.asymmetric import rsa
            from cryptography.x509.oid import NameOID
        except ImportError:
            sys.exit("--https needs 'cryptography':  pip install cryptography")
        cert_dir.mkdir(exist_ok=True)
        k = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "PocketKeys")])
        sans = [x509.DNSName("localhost")] + [x509.IPAddress(ipaddress.ip_address(i)) for i in ips + ["127.0.0.1"]]
        now = datetime.datetime.now(datetime.timezone.utc)
        c = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(k.public_key())
             .serial_number(x509.random_serial_number())
             .not_valid_before(now - datetime.timedelta(days=1))
             .not_valid_after(now + datetime.timedelta(days=3650))
             .add_extension(x509.SubjectAlternativeName(sans), critical=False)
             .sign(k, hashes.SHA256()))
        key.write_bytes(k.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL,
                                        serialization.NoEncryption()))
        cert.write_bytes(c.public_bytes(serialization.Encoding.PEM))
        print(f"  generated self-signed certificate in {cert_dir}  (delete it if your PC's IP changes)")
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert, key)
    return ctx


def print_qr(url: str):
    try:
        import qrcode
        qr = qrcode.QRCode(border=1)
        qr.add_data(url)
        qr.make(fit=True)
        qr.print_ascii(invert=True)
    except Exception:
        pass


async def run(args, midi: MidiOut, ssl_ctx):
    h = functools.partial(handler, midi=midi, verbose=args.verbose)
    async with serve(h, args.host, args.http_port, process_request=process_request, ssl=ssl_ctx,
                     compression=None, max_size=1 << 16, ping_interval=10, ping_timeout=10):
        await asyncio.Future()


def main():
    ap = argparse.ArgumentParser(description="PocketKeys phone-to-PC MIDI bridge")
    ap.add_argument("--port", help="MIDI output port name (substring match), e.g. 'loopMIDI'")
    ap.add_argument("--list", action="store_true", help="list MIDI output ports and exit")
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--http-port", dest="http_port", type=int, default=8000)
    ap.add_argument("--https", action="store_true", help="serve over self-signed HTTPS")
    ap.add_argument("-v", "--verbose", action="store_true", help="print every MIDI message")
    args = ap.parse_args()

    if args.list:
        for p in rtmidi.MidiOut().get_ports():
            print(" -", p)
        return
    if not INDEX.exists():
        sys.exit(f"index.html not found next to bridge.py ({INDEX})")

    midi = MidiOut(args.port)
    ips = lan_ips()
    ssl_ctx = make_ssl(ips) if args.https else None
    scheme = "https" if args.https else "http"
    url = f"{scheme}://{ips[0]}:{args.http_port}"

    print("\n  ==============  PocketKeys MIDI bridge  ==============")
    print(f"  MIDI out  ->  {midi.name}")
    print("  In FL Studio: Options > MIDI Settings > Input > enable that port\n")
    print("  On your phone (same Wi-Fi), open:")
    for ip in ips:
        print(f"      {scheme}://{ip}:{args.http_port}")
    print(f"  USB (Android): adb reverse tcp:{args.http_port} tcp:{args.http_port}  ->  {scheme}://localhost:{args.http_port}\n")
    print_qr(url)
    print("  Ctrl+C to quit.\n")
    try:
        asyncio.run(run(args, midi, ssl_ctx))
    except KeyboardInterrupt:
        pass
    except OSError as e:
        sys.exit(f"Could not open port {args.http_port}: {e}  (already running? try --http-port 8010)")


if __name__ == "__main__":
    main()
