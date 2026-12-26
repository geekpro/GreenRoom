#!/usr/bin/env python3
"""One torrent: 2 fast TCP peers (1.5 MB/s each) and 12 slow uTP peers (4 kB/s each), like a mixed swarm on the internet. Local only.
torrent: http://127.0.0.1:6991/t.torrent   stats: /stats   usage: utp_swarm.py"""
import asyncio, hashlib, os, random, struct, time, json
MB, PIECE, HTTP = 1200, 262144, int(os.environ.get("HTTP", 6991)); N = MB * 1048576 // PIECE; DATA = random.Random(6).randbytes(PIECE); FAST = int(os.environ.get("BASE", 24000)); SLOW, NS = FAST + 20, 12
def benc(o):
    if isinstance(o, int): return b"i%de" % o
    if isinstance(o, bytes): return b"%d:%s" % (len(o), o)
    if isinstance(o, str): return benc(o.encode())
    return b"d" + b"".join(benc(k) + benc(o[k]) for k in sorted(o)) + b"e"
info = {"length": N * PIECE, "name": "mixed-swarm.iso", "piece length": PIECE, "pieces": hashlib.sha1(DATA).digest() * N, "private": 1}
IH = hashlib.sha1(benc(info)).digest(); have = b"\xff" * (N // 8); st = {"tcp_kB": 0, "utp_kB": 0, "utp_open": 0}
def hello(): return b"\x13BitTorrent protocol" + bytes(8) + IH + b"-TS0001-" + b"%012d" % random.randrange(10**12) + struct.pack(">IB", 1 + len(have), 5) + have + struct.pack(">IB", 1, 1)
async def fast(r, w):
    try:
        hs = await r.readexactly(68)
        if hs[:20] != b"\x13BitTorrent protocol": return
        w.write(hello()); t = time.monotonic()
        while True:
            n, = struct.unpack(">I", await r.readexactly(4)); m = await r.readexactly(n) if n else b"\xff"
            if m[0] == 6:
                i, b, l = struct.unpack(">III", m[1:13]); t = max(t, time.monotonic() - 0.05) + l / 1.5e6; await asyncio.sleep(max(0, t - time.monotonic()))
                w.write(struct.pack(">IBII", 9 + l, 7, i, b) + DATA[b:b + l]); await w.drain(); st["tcp_kB"] += l // 1024
    except Exception: pass
    finally: w.close()
class Utp(asyncio.DatagramProtocol):   # just enough of uTP for a slow sender on a loss-free link
    def __init__(s): s.c = {}
    def connection_made(s, t): s.t = t
    def pkt(s, k, typ, seq, data=b""):
        c = s.c[k]; s.t.sendto(struct.pack(">BBHIIIHH", typ << 4 | 1, 0, c["id"], int(time.time() * 1e6) & 0xffffffff, c["diff"], 1 << 20, seq & 0xffff, c["ack"]) + data, k[0])
    def datagram_received(s, d, a):
        if len(d) < 20: return
        tv, ext, cid, ts, _, _, seq, ack = struct.unpack(">BBHIIIHH", d[:20]); typ = tv >> 4; now = int(time.time() * 1e6) & 0xffffffff
        if typ == 4: k = (a, cid); s.c[k] = {"id": cid, "ack": seq, "seq": random.randrange(1000), "diff": 0, "in": b"", "out": b"", "wait": None, "hs": False}; s.pkt(k, 2, s.c[k]["seq"]); return
        k = (a, (cid - 1) & 0xffff); c = s.c.get(k)
        if not c: return
        c["diff"] = (now - ts) & 0xffffffff
        if c["wait"] and ack == c["wait"][0] & 0xffff: c["wait"] = None
        p = 20
        while ext: ext, l = d[p], d[p + 1]; p += 2 + l
        if typ in (1, 3): s.drop(k); return
        if typ == 0:
            if seq == (c["ack"] + 1) & 0xffff: c["ack"] = seq; c["in"] += d[p:]
            s.pkt(k, 2, c["seq"]); s.parse(k, c)
    def drop(s, k): c = s.c.pop(k, None); st["utp_open"] -= bool(c and c["hs"])
    def parse(s, k, c):
        if not c["hs"]:
            if len(c["in"]) >= 20 and c["in"][:20] != b"\x13BitTorrent protocol": s.pkt(k, 3, c["seq"]); s.drop(k); return
            if len(c["in"]) < 68: return
            c["hs"] = True; st["utp_open"] += 1; c["in"] = c["in"][68:]; c["out"] += hello(); c["fast"] = len(c["out"])
        while len(c["in"]) >= 4:
            n, = struct.unpack(">I", c["in"][:4])
            if len(c["in"]) < 4 + n: break
            m = c["in"][4:4 + n]; c["in"] = c["in"][4 + n:]
            if n and m[0] == 6 and len(c["out"]) < 200000: i, b, l = struct.unpack(">III", m[1:13]); c["out"] += struct.pack(">IBII", 9 + l, 7, i, b) + DATA[b:b + l]
    async def run(s):
        while True:
            await asyncio.sleep(0.02); now = time.monotonic()
            for k, c in list(s.c.items()):
                if c["wait"]:
                    if now - c["wait"][2] > 1: s.pkt(k, 0, c["wait"][0], c["wait"][1]); c["wait"] = (*c["wait"][:2], now)
                elif c["out"] and now >= c.get("next", 0):
                    d = c["out"][:1200]; c["out"] = c["out"][1200:]; s.pkt(k, 0, c["seq"], d); c["wait"] = (c["seq"], d, now); c["seq"] += 1; st["utp_kB"] += 1.2
                    c["fast"] = c.get("fast", 0) - 1200; c["next"] = 0 if c["fast"] > 0 else now + 0.3
async def http(r, w):
    path = (await r.readuntil(b"\r\n\r\n")).split(b" ")[1].decode("latin1")
    if path.startswith("/announce"):
        ps = [((127, 0, 0, 1), FAST + i) for i in range(2)] + [((127, 0, 0, 1), SLOW + i) for i in range(NS)]
        body = benc({"interval": 1800, "min interval": 20, "complete": 14, "incomplete": 0, "peers": b"".join(bytes(a) + struct.pack(">H", p) for a, p in ps)})
    elif path == "/t.torrent": body = benc({"announce": f"http://127.0.0.1:{HTTP}/announce", "info": info})
    else: body = json.dumps(st).encode()
    w.write(b"HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n" % len(body) + body); await w.drain(); w.close()
async def main():
    await asyncio.start_server(http, "127.0.0.1", HTTP); lp = asyncio.get_running_loop()
    for i in range(2): await asyncio.start_server(fast, "127.0.0.1", FAST + i)
    for i in range(NS): _, u = await lp.create_datagram_endpoint(Utp, local_addr=("127.0.0.1", SLOW + i)); asyncio.ensure_future(u.run())
    print("ready", flush=True); await asyncio.Event().wait()
asyncio.run(main())
