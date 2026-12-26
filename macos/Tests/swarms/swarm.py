#!/usr/bin/env python3
"""Local BitTorrent swarm for testing. No internet traffic: listens on 127.0.0.1 only.
Serves generated data as T torrents x P peers, plus a tracker and the .torrent files.
All peers are 127.0.0.1, so the app needs "allow_multiple_connections_per_ip".
usage: swarm.py T P SIZE_MB RATE_KBPS_PER_TORRENT [take]     take = the leeching peers also ask for data, like real ones"""
import asyncio, hashlib, os, random, struct, sys, time, urllib.parse
T, P, MB, RATE = (int(x) for x in sys.argv[1:5])
PIECE, BLOCK, HTTP, BASE = 512 * 1024, 16384, int(os.environ.get("HTTP", 6969)), int(os.environ.get("BASE", 20000))
TAKE = "take" in sys.argv[5:]; got = [0] * T
rnd = random.Random(7)
SEED = rnd.randbytes(PIECE) if hasattr(rnd, "randbytes") else bytes(rnd.getrandbits(8) for _ in range(PIECE))
N = MB * 1024 * 1024 // PIECE
def hdr(t, i): return struct.pack(">II8x", t + 1, i)
def benc(o):
    if isinstance(o, int): return b"i%de" % o
    if isinstance(o, bytes): return b"%d:%s" % (len(o), o)
    if isinstance(o, str): return benc(o.encode())
    if isinstance(o, list): return b"l" + b"".join(map(benc, o)) + b"e"
    return b"d" + b"".join(benc(k) + benc(o[k]) for k in sorted(o)) + b"e"
NAMES = ["debian-like-netinst", "debian-like-arm64", "ubuntu-like-desktop", "ubuntu-like-server", "fedora-like-budgie", "arch-like", "mint-like", "suse-like"]
torrents, by_hash = [], {}
for t in range(T):
    h = b"".join(hashlib.sha1(hdr(t, i) + SEED[16:]).digest() for i in range(N))
    info = {"length": N * PIECE, "name": f"{NAMES[t % 8]}-test-{t+1}.iso", "piece length": PIECE, "pieces": h, "private": 1}
    if os.environ.get("MULTI"):  # four equal files, e.g. for the priority of files
        del info["length"]; info["name"] = "four-files"; info["files"] = [{"length": N * PIECE // 4, "path": [f"part-{k}.bin"]} for k in (1, 2, 3, 4)]
    ih = hashlib.sha1(benc(info)).digest()
    torrents.append(benc({"announce": f"http://127.0.0.1:{HTTP}/announce", "info": info})); by_hash[ih] = t
hashes = {v: k for k, v in by_hash.items()}
sent = [0] * T; conns = [0] * T; budget = [0.0] * T

async def refill():
    last = time.monotonic()
    while True:
        await asyncio.sleep(0.02); now = time.monotonic()
        for t in range(T): budget[t] = min(budget[t] + (now - last) * RATE * 1024, RATE * 1024 / 4)
        last = now

def peer(t, p):
    leech = p % 2 == 1                     # half the peers are still downloading
    async def handle(r, w):
        conns[t] += 1; tasks = []
        try:
            hs = await asyncio.wait_for(r.readexactly(68), 20)
            if by_hash.get(hs[28:48]) != t: return
            w.write(b"\x13BitTorrent protocol" + bytes(8) + hs[28:48] + b"-TS0001-" + b"%012d" % (t * 1000 + p))
            have = bytearray(b"\xff" * (N // 8) + (bytes([0xff << (8 - N % 8) & 0xff]) if N % 8 else b""))
            missing = []
            if leech:
                missing = random.sample(range(N), N // 2)
                for i in missing: have[i // 8] &= ~(0x80 >> i % 8)
            w.write(struct.pack(">IB", 1 + len(have), 5) + bytes(have) + struct.pack(">IB", 1, 1))
            async def haves():
                while missing:
                    await asyncio.sleep(random.uniform(1, 3)); i = missing.pop(); have[i // 8] |= 0x80 >> i % 8
                    w.write(struct.pack(">IBI", 5, 4, i))
            if leech: tasks.append(asyncio.ensure_future(haves()))
            theirs, open_ = [], [False]
            def ask(k=1):
                for _ in range(k):
                    if theirs and open_[0]: w.write(struct.pack(">IBIII", 13, 6, random.choice(theirs), 16384 * random.randrange(32), 16384))
            if leech and TAKE: w.write(struct.pack(">IB", 1, 2))
            while True:
                n, = struct.unpack(">I", await r.readexactly(4))
                if not n: continue
                m = await r.readexactly(n)
                if leech and TAKE:
                    if m[0] == 4: theirs.append(struct.unpack(">I", m[1:5])[0]); len(theirs) == 1 and ask(8)
                    elif m[0] == 5: theirs += [i for i in range(N) if m[1 + i // 8] & (0x80 >> i % 8)]
                    elif m[0] == 1: open_[0] = True; ask(8)
                    elif m[0] == 0: open_[0] = False
                    elif m[0] == 7: got[t] += n - 9; ask()
                if m[0] == 6:
                    i, b, l = struct.unpack(">III", m[1:13])
                    if w.is_closing(): return  # a closed app must not use up the speed
                    while budget[t] < l: await asyncio.sleep(0.02)
                    budget[t] -= l; sent[t] += l
                    d = SEED[b:b + l] if b >= 16 else (hdr(t, i) + SEED[16:l])[b:b + l]
                    w.write(struct.pack(">IBII", 9 + l, 7, i, b) + d); await w.drain()
        except (asyncio.IncompleteReadError, ConnectionError, asyncio.TimeoutError, OSError): pass
        finally:
            conns[t] -= 1; [x.cancel() for x in tasks]; w.close()
    return handle

async def http(r, w):
    try:
        path = (await r.readuntil(b"\r\n\r\n")).split(b" ")[1].decode("latin1"); body, ct = b"", "text/plain"
        if path.startswith("/announce"):
            q = dict(kv.split("=", 1) for kv in path.split("?", 1)[1].split("&") if "=" in kv)
            t = by_hash.get(urllib.parse.unquote_to_bytes(q.get("info_hash", "")))
            if t is not None:
                peers = b"".join(bytes([127, 0, 0, 1]) + struct.pack(">H", BASE + t * P + p) for p in range(P))
                body = benc({"interval": 1800, "complete": P // 2, "incomplete": P // 2, "peers": peers})
        elif path.endswith(".torrent"): body, ct = torrents[int(path[2:-8]) - 1], "application/x-bittorrent"
        elif path == "/stats": body = (" ".join(f"{s/1e6:.1f}MB/{c}c" for s, c in zip(sent, conns)) + (f" taken {sum(got)/1e6:.2f}MB" if TAKE else "")).encode()
        w.write(f"HTTP/1.1 200 OK\r\nContent-Type: {ct}\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n".encode() + body); await w.drain()
    except Exception as e: print("http", repr(e), flush=True)
    finally: w.close()

async def main():
    await asyncio.start_server(http, "127.0.0.1", HTTP)
    for t in range(T):
        for p in range(P): await asyncio.start_server(peer(t, p), "127.0.0.1", BASE + t * P + p)
    for t in range(T): print(f"t{t+1}", hashes[t].hex(), flush=True)
    print("ready", T, "torrents", P, "peers each", flush=True); await refill()
asyncio.run(main())
