#!/usr/bin/env python3
# Records real server frames (shell, colours, vim) for the Roku renderer test build.
# SPDX-License-Identifier: GPL-3.0-or-later
import json, sys, time, os
sys.path.insert(0, os.path.dirname(__file__))
from rtclient import Client
cols, rows, port, out = int(sys.argv[1]), int(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
c = Client("127.0.0.1", "tcp", tcp_port=port)
r = c.handshake()
welcome = [e for e in c.events if e["t"] == "welcome"][0]
o = c.open(cols=cols, rows=rows); sid = o["s"]
def settle(t=1.0):
    end = time.time() + t
    while time.time() < end:
        try: c.recv(timeout=0.2)
        except TimeoutError: pass
def snapshot():
    c.send({"t": "view", "s": []}); settle(0.3)
    frames = []
    c.send({"t": "view", "s": [sid]})
    end = time.time() + 1.5
    while time.time() < end:
        try:
            m = c.recv(timeout=0.3)
            if m["t"] == "f": frames.append(m)
        except TimeoutError: pass
    return [f for f in frames if f["full"]][-1]
c.type(sid, "clear; PS1='\\[\\e[1;32m\\]rokutv@host\\[\\e[0m\\]:\\[\\e[1;34m\\]\\w\\[\\e[0m\\]\\$ '\n"); settle()
c.type(sid, "ls --color=always -F /usr /etc | head -20; echo hello-from-roku-$((6*7))\n"); settle()
c.type(sid, "for i in $(seq 0 15); do printf '\\e[48;5;%sm  \\e[0m' $i; done; echo; for i in $(seq 16 51); do printf '\\e[48;5;%sm \\e[0m' $i; done; echo\n"); settle()
c.type(sid, "printf '\\e[1mbold\\e[0m \\e[4munderline\\e[0m \\e[7minverse\\e[0m \\e[2mdim\\e[0m \\e[9mstrike\\e[0m \\e[38;2;255;128;0mtruecolor\\e[0m  box: \\e(0lqqqk\\e(B\\n'\n"); settle()
f1 = snapshot()
c.type(sid, "vim -u NONE -N -c 'syntax on' -c 'set number' /etc/profile\n"); settle(1.5)
f2 = snapshot()
c.key(sid, "Escape"); c.type(sid, ":q!\r"); settle()
json.dump({"welcome": welcome, "ready": r, "shellName": o["shellName"], "frames": [f1, f2]}, open(out, "w"))
print("recorded", len(json.dumps([f1, f2])), "bytes of frames,", f1["c"], "x", f1["h"])
c.send({"t": "bye"}); c.recv(timeout=15, want="byeok")
