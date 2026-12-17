#!/usr/bin/env python3
# Roku Terminal protocol client for development and testing.
# Copyright (C) 2026 Roku Terminal contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""
A small, dependency-free client that speaks the real Roku Terminal protocol
(docs/NETWORK_PROTOCOL.md) over all three transports: plain TCP, secure
WebSocket and HTTPS long-polling. Used by tools/e2e_test.py, and handy for
debugging a server without a TV:

    python3 tools/rtclient.py --host 192.168.1.10 --transport wss   (interactive)
"""
import argparse, base64, hashlib, hmac, json, os, queue, random, socket, ssl, struct, sys, threading, time, uuid
import urllib.parse

DISCOVERY_PORT = 47620


def discover(timeout=1.5, port=DISCOVERY_PORT, target="255.255.255.255"):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.3)
    nonce = "%08x" % random.getrandbits(32)
    t0 = time.time()
    s.sendto(("RKTERM1 DISCOVER " + nonce).encode(), (target, port))
    found = []
    while time.time() - t0 < timeout:
        try:
            data, addr = s.recvfrom(4096)
        except socket.timeout:
            continue
        m = json.loads(data)
        if m.get("n") == nonce:
            m["_addr"] = addr[0]
            m["_ping_ms"] = round((time.time() - t0) * 1000, 2)
            found.append(m)
    return found


def hmac_hex(key, msg):
    return hmac.new(key.encode(), msg.encode(), hashlib.sha256).hexdigest()


def norm_pw(pw):
    return pw.replace("-", "").replace(" ", "").upper()


class Screen:
    """Rebuilds the visible text from frame messages (as the TV does)."""
    def __init__(self):
        self.cols = 0; self.rows = 0; self.lines = []; self.runs = []; self.cursor = (0, 0, 1); self.sb = (0, 0)

    def apply(self, f):
        if f["full"] or f["c"] != self.cols or f["h"] != self.rows:
            self.cols, self.rows = f["c"], f["h"]
            self.lines = [" " * self.cols for _ in range(self.rows)]
            self.runs = [[] for _ in range(self.rows)]
        for y, runs in f["r"]:
            line = [" "] * self.cols
            for col, text, fg, bg, fl in runs:
                for i, ch in enumerate(text):
                    if col + i < self.cols:
                        line[col + i] = ch
            self.lines[y] = "".join(line)
            self.runs[y] = runs
        self.cursor = tuple(f["cur"]); self.sb = tuple(f["sb"])

    def text(self):
        return "\n".join(l.rstrip() for l in self.lines)


class Transport:
    def send(self, m): raise NotImplementedError
    def close(self): pass


class TcpTransport(Transport):
    def __init__(self, host, port, inbox):
        self.sock = socket.create_connection((host, port), timeout=10)
        self.sock.settimeout(None)
        self.inbox = inbox
        self.lock = threading.Lock()
        threading.Thread(target=self._rx, daemon=True).start()

    def _rx(self):
        buf = b""
        try:
            while True:
                d = self.sock.recv(65536)
                if not d: break
                buf += d
                while b"\n" in buf:
                    line, buf = buf.split(b"\n", 1)
                    if line.strip(): self.inbox.put(json.loads(line))
        except OSError:
            pass
        self.inbox.put({"t": "_closed"})

    def send(self, m):
        with self.lock:
            self.sock.sendall((json.dumps(m) + "\n").encode())

    def close(self):
        try: self.sock.close()
        except OSError: pass


def tls_context(ca_pem, check_hostname=True):
    ctx = ssl.create_default_context(ssl.Purpose.SERVER_AUTH)
    ctx.load_verify_locations(cadata=ca_pem)
    ctx.check_hostname = check_hostname
    return ctx


def fetch_ca(host, port, nonce=""):
    ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE  # first contact (TOFU)
    s = ctx.wrap_socket(socket.create_connection((host, port), timeout=10))
    s.sendall(("GET /v1/ca?nonce=%s HTTP/1.1\r\nHost: %s\r\nConnection: close\r\n\r\n" % (nonce, host)).encode())
    data = b""
    while True:
        d = s.recv(65536)
        if not d: break
        data += d
    s.close()
    return json.loads(data.split(b"\r\n\r\n", 1)[1])


class WssTransport(Transport):
    def __init__(self, host, port, ca_pem, inbox):
        ctx = tls_context(ca_pem)
        self.sock = ctx.wrap_socket(socket.create_connection((host, port), timeout=10), server_hostname=host)
        key = base64.b64encode(os.urandom(16)).decode()
        self.sock.sendall(("GET /v1/ws HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                           "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n" % (host, key)).encode())
        hdr = b""
        while b"\r\n\r\n" not in hdr:
            hdr += self.sock.recv(1)
        assert b" 101 " in hdr.split(b"\r\n")[0], hdr
        expect = base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        assert expect.encode() in hdr, "bad Sec-WebSocket-Accept"
        self.sock.settimeout(0.05)  # SSL sockets are not safe for concurrent read+write: share one lock
        self.inbox = inbox
        self.lock = threading.Lock()
        threading.Thread(target=self._rx, daemon=True).start()

    def _recvn(self, n):
        b = b""
        while len(b) < n:
            with self.lock:
                try:
                    d = self.sock.recv(n - len(b))
                except (socket.timeout, ssl.SSLWantReadError):
                    d = None
            if d is None:
                time.sleep(0.002); continue
            if not d: raise OSError("closed")
            b += d
        return b

    def _rx(self):
        try:
            msg = b""
            while True:
                b0, b1 = self._recvn(2)
                op, ln = b0 & 15, b1 & 127
                if ln == 126: ln = struct.unpack(">H", self._recvn(2))[0]
                elif ln == 127: ln = struct.unpack(">Q", self._recvn(8))[0]
                payload = self._recvn(ln)
                if op == 8: break
                if op in (1, 0):
                    msg += payload
                    if b0 & 0x80:
                        self.inbox.put(json.loads(msg)); msg = b""
        except OSError:
            pass
        self.inbox.put({"t": "_closed"})

    def send(self, m):
        data = json.dumps(m).encode()
        mask = os.urandom(4)
        hdr = bytes([0x81])
        if len(data) < 126: hdr += bytes([0x80 | len(data)])
        elif len(data) < 65536: hdr += bytes([0x80 | 126]) + struct.pack(">H", len(data))
        else: hdr += bytes([0x80 | 127]) + struct.pack(">Q", len(data))
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
        with self.lock:
            self.sock.sendall(hdr + mask + masked)

    def close(self):
        try:
            with self.lock: self.sock.sendall(bytes([0x88, 0x80]) + os.urandom(4))
            self.sock.close()
        except OSError: pass


class PollTransport(Transport):
    """HTTPS long-poll; one keep-alive connection for polls, one for sends (as the Roku does)."""
    def __init__(self, host, port, ca_pem, inbox):
        self.host, self.port, self.inbox = host, port, inbox
        self.ctx = tls_context(ca_pem)
        self.send_conn = self._conn()
        self.slock = threading.Lock()
        r = self._req(self.send_conn, "POST", "/v1/open", b"")
        self.cid = r["cid"]
        self.ack = 0
        self.closed = False
        threading.Thread(target=self._poll, daemon=True).start()

    def _conn(self):
        return self.ctx.wrap_socket(socket.create_connection((self.host, self.port), timeout=30), server_hostname=self.host)

    def _req(self, s, method, path, body):
        s.sendall(("%s %s HTTP/1.1\r\nHost: %s\r\nContent-Type: application/json\r\nContent-Length: %d\r\n\r\n"
                   % (method, path, self.host, len(body))).encode() + body)
        f = b""
        while b"\r\n\r\n" not in f:
            d = s.recv(1)
            if not d: raise OSError("closed")
            f += d
        head = f.decode()
        ln = int([l.split(":")[1] for l in head.split("\r\n") if l.lower().startswith("content-length")][0])
        body = b""
        while len(body) < ln: body += s.recv(ln - len(body))
        return json.loads(body)

    def _poll(self):
        c = self._conn()
        try:
            while not self.closed:
                r = self._req(c, "GET", "/v1/poll?cid=%s&ack=%d" % (self.cid, self.ack), b"")
                for m in r.get("m", []): self.inbox.put(m)
                self.ack = r.get("seq", self.ack)
                if r.get("closed"): break
        except (OSError, ValueError):
            pass
        self.inbox.put({"t": "_closed"})

    def send(self, m):
        with self.slock:
            self._req(self.send_conn, "POST", "/v1/send?cid=" + self.cid, json.dumps([m]).encode())

    def close(self):
        self.closed = True
        try:
            with self.slock: self._req(self.send_conn, "POST", "/v1/close?cid=" + self.cid, b"")
        except OSError: pass


class Client:
    def __init__(self, host, transport="tcp", tcp_port=47621, tls_port=47622, device_id=None, name="TestTV",
                 token=None, password=None, ca_pem=None):
        self.inbox = queue.Queue()
        self.device_id = device_id or str(uuid.uuid4())
        self.screens = {}
        self.events = []
        self.token = token
        if transport == "tcp":
            self.t = TcpTransport(host, tcp_port, self.inbox)
        else:
            if ca_pem is None:
                nonce = "%016x" % random.getrandbits(64)
                ca = fetch_ca(host, tls_port, nonce)
                if password:  # remote first contact: verify the certificate with the password
                    expect = hmac_hex(norm_pw(password), "ca|%s|%s" % (nonce, ca["fp"]))
                    assert hmac.compare_digest(expect, ca["mac"]), "CA certificate MAC mismatch (MITM?)"
                ca_pem = ca["pem"]
            self.ca_pem = ca_pem
            self.t = (WssTransport if transport == "wss" else PollTransport)(host, tls_port, ca_pem, self.inbox)
        self.password = password
        self.name = name

    def send(self, m): self.t.send(m)

    def recv(self, timeout=5.0, want=None):
        """Returns the next message (of type `want` if given), applying frames to screens."""
        end = time.time() + timeout
        while True:
            left = end - time.time()
            if left <= 0: raise TimeoutError("timeout waiting for %s" % want)
            try:
                m = self.inbox.get(timeout=left)
            except queue.Empty:
                raise TimeoutError("timeout waiting for %s" % want)
            if m["t"] == "f":
                self.screens.setdefault(m["s"], Screen()).apply(m)
            else:
                self.events.append(m)
            if want is None or m["t"] == want or (isinstance(want, (list, tuple)) and m["t"] in want):
                return m

    def handshake(self):
        self.send({"t": "hello", "proto": [1, 0], "app": "rtclient", "device": {"id": self.device_id, "name": self.name, "model": "py"}})
        w = self.recv(want=["welcome", "refused"])
        if w["t"] == "refused": return w
        if w["auth"] == "none":
            return self.recv(want=["ready", "refused"])
        if w["auth"] == "token" and self.token:
            self.send({"t": "auth", "method": "token", "proof": hmac_hex(self.token, "auth|%s|%s" % (w["nonce"], self.device_id))})
        else:
            self.send({"t": "auth", "method": "pair", "proof": hmac_hex(norm_pw(self.password or ""), "pair|%s|%s" % (w["nonce"], self.device_id))})
        r = self.recv(want=["ready", "autherr", "refused"])
        if r["t"] == "ready" and r.get("token"): self.token = r["token"]
        return r

    def open(self, shell="", cols=80, rows=24):
        self.send({"t": "open", "ref": 1, "shell": shell, "cols": cols, "rows": rows})
        o = self.recv(want=["opened", "openerr"])
        if o["t"] == "opened":
            self.send({"t": "view", "s": [o["s"]]})
        return o

    def type(self, sid, text): self.send({"t": "in", "s": sid, "d": text})
    def key(self, sid, k, mods=()): self.send({"t": "key", "s": sid, "k": k, "m": list(mods)})

    def wait_screen(self, sid, needle, timeout=8.0):
        end = time.time() + timeout
        while time.time() < end:
            scr = self.screens.get(sid)
            if scr and needle in scr.text(): return scr
            try: self.recv(timeout=0.2)
            except TimeoutError: pass
        raise AssertionError("'%s' not on screen. Screen:\n%s" % (needle, self.screens.get(sid).text() if sid in self.screens else "<none>"))

    def close(self): self.t.close()


def interactive(args):
    c = Client(args.host, args.transport, password=args.password)
    r = c.handshake()
    print("handshake:", r)
    o = c.open(cols=args.cols, rows=args.rows)
    sid = o["s"]
    print("opened session", sid, "- type lines; '.q' quits, '.k Up' sends a key")
    def show():
        while True:
            try: c.recv(timeout=0.5)
            except TimeoutError: pass
    threading.Thread(target=show, daemon=True).start()
    while True:
        line = sys.stdin.readline()
        if not line or line.strip() == ".q": break
        if line.startswith(".k "): c.key(sid, line[3:].strip()); continue
        c.type(sid, line)
        time.sleep(0.5)
        print(c.screens[sid].text())
    c.send({"t": "bye"})
    c.recv(timeout=15, want="byeok")


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--transport", choices=["tcp", "wss", "poll"], default="wss")
    ap.add_argument("--password")
    ap.add_argument("--cols", type=int, default=100)
    ap.add_argument("--rows", type=int, default=30)
    ap.add_argument("--discover", action="store_true")
    a = ap.parse_args()
    if a.discover:
        for m in discover(): print(json.dumps(m, indent=1))
    else:
        interactive(a)
