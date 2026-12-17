#!/usr/bin/env python3
# Measures server resource use and protocol traffic. SPDX-License-Identifier: GPL-3.0-or-later
import json, os, socket, subprocess, sys, tempfile, time, threading
sys.path.insert(0, os.path.dirname(__file__))
from rtclient import Client, TcpTransport
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
home = tempfile.mkdtemp(prefix="rt-perf-")
open(os.path.join(home, "server.conf"), "w").write("security.encryption=preferred\nnetwork.plain_port=47951\nnetwork.tls_port=47952\nnetwork.discovery_port=47950\nnetwork.admin_port=47953\nsessions.max=20\n")
env = dict(os.environ); env.pop("JAVA_TOOL_OPTIONS", None); env.pop("_JAVA_OPTIONS", None)
flags = ["-XX:+UseSerialGC", "-Xss512k", "-XX:TieredStopAtLevel=1"]
p = subprocess.Popen(["java"] + flags + ["-jar", os.path.join(ROOT, "dist/roku-terminal-server.jar"), "--home", home, "run"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env, text=True)
while "ROKU TERMINAL SERVER" not in p.stdout.readline(): pass
threading.Thread(target=lambda: [None for _ in p.stdout], daemon=True).start()
def rss(): return int([l for l in open("/proc/%d/status" % p.pid) if l.startswith("VmRSS")][0].split()[1]) / 1024
def cpu(): f = open("/proc/%d/stat" % p.pid).read().split(")")[1].split(); return (int(f[11]) + int(f[12])) / os.sysconf("SC_CLK_TCK")
res = {}
time.sleep(2); res["rss_idle_mb"] = round(rss(), 1)
# count bytes received by wrapping the TCP transport
class Counting(TcpTransport):
    def __init__(s, *a):
        s.bytes = 0; super().__init__(*a)
    def _rx(s):
        buf = b""
        try:
            while True:
                d = s.sock.recv(65536)
                if not d: break
                s.bytes += len(d); buf += d
                while b"\n" in buf:
                    line, buf = buf.split(b"\n", 1)
                    if line.strip(): s.inbox.put(json.loads(line))
        except OSError: pass
import rtclient; rtclient.TcpTransport = Counting
c = Client("127.0.0.1", "tcp", tcp_port=47951); c.handshake()
sid = c.open(cols=116, rows=30)["s"]
c.wait_screen(sid, "$") if False else time.sleep(1.0)
def drain(t=1.0):
    end = time.time() + t
    while time.time() < end:
        try: c.recv(timeout=0.2)
        except TimeoutError: pass
drain(1.5)
b0 = c.t.bytes; t0 = time.time(); drain(31); res["idle_bytes_per_min"] = round((c.t.bytes - b0) * 60 / (time.time() - t0))
b0 = c.t.bytes; c.type(sid, "x"); drain(0.5); res["bytes_per_echoed_keystroke"] = c.t.bytes - b0
c.key(sid, "c", ["ctrl"]); drain(0.5)
c.type(sid, "clear; vim -u NONE -N -c 'syntax on' /etc/profile\n"); drain(2)
b0 = c.t.bytes; c.send({"t": "view", "s": []}); drain(0.3); c.send({"t": "view", "s": [sid]}); drain(1); res["bytes_full_redraw_vim_116x30"] = c.t.bytes - b0
c.key(sid, "Escape"); c.type(sid, ":q!\r"); drain(1)
b0 = c.t.bytes; c0 = cpu(); t0 = time.time(); c.type(sid, "seq 1 200000\n"); drain(6)
res["flood_seq_200k_bytes_sent_to_tv"] = c.t.bytes - b0; res["flood_cpu_seconds"] = round(cpu() - c0, 2)
res["rss_one_session_mb"] = round(rss(), 1)
sids = [c.open(cols=116, rows=30)["s"] for _ in range(9)]
drain(2); res["rss_ten_sessions_mb"] = round(rss(), 1)
c0 = cpu(); time.sleep(20); res["idle_cpu_percent_10_sessions"] = round((cpu() - c0) / 20 * 100, 2)
c.send({"t": "bye"}); c.recv(timeout=40, want="byeok")
p.terminate(); p.wait(20)
print(json.dumps(res, indent=1))
json.dump(res, open(os.path.join(ROOT, "tools", "perf_last_run.json"), "w"), indent=1)
