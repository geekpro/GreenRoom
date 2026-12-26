#!/usr/bin/env python3
"""One torrent, two peers, for the setting "Require encryption". Peer 1 speaks only plain BitTorrent, peer 2 only the
encrypted protocol (MSE/PE with RC4). Local only. Stats: http://127.0.0.1:6981/stats   torrent: /t.torrent   usage: enc_swarm.py SIZE_MB KBPS [EXTRA_PEERS]"""
import asyncio, hashlib, os, random, struct, sys, time, json
MB, RATE = int(sys.argv[1]), int(sys.argv[2]); EXTRA = int(sys.argv[3]) if len(sys.argv) > 3 else 0; IDS = [b"-qB5040-", b"-TR4060-", b"-lt0D80-", b"-BI3700-", b"-DE211s-"]; PIECE = 262144; N = MB * 1048576 // PIECE; HTTP, BASE = int(os.environ.get("HTTP", 6981)), int(os.environ.get("BASE", 23000))
DATA = random.Random(5).randbytes(PIECE)
P = int("FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A63A36210000000000090563", 16)
def benc(o):
    if isinstance(o, int): return b"i%de" % o
    if isinstance(o, bytes): return b"%d:%s" % (len(o), o)
    if isinstance(o, str): return benc(o.encode())
    return b"d" + b"".join(benc(k) + benc(o[k]) for k in sorted(o)) + b"e"
info = {"length": N * PIECE, "name": "encryption-test.iso", "piece length": PIECE, "pieces": hashlib.sha1(DATA).digest() * N, "private": 1}
IH = hashlib.sha1(benc(info)).digest(); H = lambda *a: hashlib.sha1(b"".join(a)).digest()
st = {k: {"plain_handshakes": 0, "encrypted_handshakes": 0, "open": 0, "kB": 0} for k in ("plain_peer", "encrypted_peer")}
class RC4:
    def __init__(s, key):
        S = list(range(256)); j = 0
        for i in range(256): j = (j + S[i] + key[i % 20]) & 255; S[i], S[j] = S[j], S[i]
        s.S, s.i, s.j = S, 0, 0; s(bytes(1024))
    def __call__(s, d):
        S, i, j = s.S, s.i, s.j; o = bytearray(len(d))
        for n, c in enumerate(d): i = (i + 1) & 255; a = S[i]; j = (j + a) & 255; b = S[j]; S[i] = b; S[j] = a; o[n] = c ^ S[(a + b) & 255]
        s.i, s.j = i, j; return bytes(o)
async def serve(r, w, me, enc):
    s = st[me]; same = lambda d: d; dec = same; en = same; ia = b""; opened = False
    try:
        first = await asyncio.wait_for(r.readexactly(20), 20)
        if first == b"\x13BitTorrent protocol":
            s["plain_handshakes"] += 1
            if enc: return
            hs = first + await r.readexactly(48)
        else:
            s["encrypted_handshakes"] += 1
            if not enc: return
            ya = int.from_bytes(first + await r.readexactly(76), "big"); x = random.getrandbits(160); w.write(pow(2, x, P).to_bytes(96, "big"))
            S = pow(ya, x, P).to_bytes(96, "big"); mark = H(b"req1", S); buf = b""
            while not buf.endswith(mark):
                buf += await asyncio.wait_for(r.readexactly(1), 20)
                if len(buf) > 600: s["fail"] = "no req1"; return
            sk = await r.readexactly(20)
            if sk != bytes(a ^ b for a, b in zip(H(b"req2", IH), H(b"req3", S))): s["fail"] = "skey"; return
            dec, en = RC4(H(b"keyA", S, IH)), RC4(H(b"keyB", S, IH)); h = dec(await r.readexactly(14)); s["offers"] = struct.unpack(">I", h[8:12])[0]
            dec(await r.readexactly(struct.unpack(">H", h[12:])[0])); n, = struct.unpack(">H", dec(await r.readexactly(2))); ia = dec(await r.readexactly(n))
            w.write(en(bytes(8) + struct.pack(">IH", 2, 0))); hs = ia[:68]; ia = ia[68:]
            if len(hs) < 68: hs += dec(await r.readexactly(68 - len(hs)))
        if hs[28:48] != IH: return
        opened = True; s["open"] += 1; have = b"\xff" * (N // 8)
        w.write(en(b"\x13BitTorrent protocol" + bytes(8) + IH + (random.choice(IDS) if EXTRA else b"-TS0001-") + (b"%012d" % random.randrange(10**12)) + struct.pack(">IB", 1 + len(have), 5) + have + struct.pack(">IB", 1, 1)))
        async def read(n):
            nonlocal ia
            a, ia = ia[:n], ia[n:]
            return a + (dec(await r.readexactly(n - len(a))) if n > len(a) else b"")
        while True:
            n, = struct.unpack(">I", await read(4))
            m = await read(n) if n else b"\xff"
            if m[0] == 6:
                i, b, l = struct.unpack(">III", m[1:13]); await asyncio.sleep(l / 1024 / RATE)
                w.write(en(struct.pack(">IBII", 9 + l, 7, i, b) + DATA[b:b + l])); await w.drain(); s["kB"] += l // 1024
    except (asyncio.IncompleteReadError, ConnectionError, asyncio.TimeoutError, OSError): pass
    finally: s["open"] -= opened; w.close()
async def http(r, w):
    path = (await r.readuntil(b"\r\n\r\n")).split(b" ")[1].decode("latin1")
    if path.startswith("/announce"): body = benc({"interval": 60, "min interval": 5, "complete": 2, "incomplete": 0, "peers": b"".join(bytes([127, 0, 0, 1]) + struct.pack(">H", BASE + i) for i in range(2 + EXTRA))})
    elif path == "/t.torrent": body = benc({"announce": f"http://127.0.0.1:{HTTP}/announce", "info": info})
    else: body = json.dumps(st).encode()
    w.write(b"HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n" % len(body) + body); await w.drain(); w.close()
async def main():
    await asyncio.start_server(http, "127.0.0.1", HTTP)
    await asyncio.start_server(lambda r, w: serve(r, w, "plain_peer", False), "127.0.0.1", BASE)
    await asyncio.start_server(lambda r, w: serve(r, w, "encrypted_peer", True), "127.0.0.1", BASE + 1)
    for i in range(2, 2 + EXTRA): e = i % 5 != 0; await asyncio.start_server(lambda r, w, e=e: serve(r, w, "encrypted_peer" if e else "plain_peer", e), "127.0.0.1", BASE + i)
    print("ready", IH.hex(), flush=True); await asyncio.Event().wait()
asyncio.run(main())
