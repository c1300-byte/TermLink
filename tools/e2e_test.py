#!/usr/bin/env python3
# Roku Terminal host-server end-to-end test (Linux).
# Copyright (C) 2026 Roku Terminal contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Starts real server instances from dist/roku-terminal-server.jar and drives them
with the protocol client in rtclient.py. Every check runs real shells/programs
in real PTYs - nothing is simulated. Usage:  python3 tools/e2e_test.py
"""
import json, os, shutil, signal, socket, subprocess, sys, tempfile, time, base64
sys.path.insert(0, os.path.dirname(__file__))
import rtclient
from rtclient import Client

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAR = os.path.join(ROOT, "dist", "roku-terminal-server.jar")
results = []


def check(name, fn):
    t0 = time.time()
    try:
        detail = fn()
        results.append((name, True, detail or ""))
        print("PASS  %-55s %5.1fs %s" % (name, time.time() - t0, detail or ""))
    except Exception as e:  # noqa
        results.append((name, False, repr(e)))
        print("FAIL  %-55s %s" % (name, e))


class Server:
    def __init__(self, extra_conf="", base=47700):
        self.home = tempfile.mkdtemp(prefix="rt-e2e-")
        self.tcp, self.tls, self.disc, self.adm = base + 1, base + 2, base, base + 3
        conf = ("network.plain_port=%d\nnetwork.tls_port=%d\nnetwork.discovery_port=%d\nnetwork.admin_port=%d\n"
                "logging.file=true\n" % (self.tcp, self.tls, self.disc, self.adm)) + extra_conf
        with open(os.path.join(self.home, "server.conf"), "w") as f: f.write(conf)
        env = dict(os.environ); env.pop("JAVA_TOOL_OPTIONS", None); env.pop("_JAVA_OPTIONS", None)
        self.env = env
        self.log = open(os.path.join(self.home, "stdout.log"), "w")
        self.t_start = time.time()
        self.p = subprocess.Popen(["java", "-jar", JAR, "--home", self.home, "run"], stdout=self.log, stderr=subprocess.STDOUT, env=env)
        for _ in range(200):
            if "ROKU TERMINAL SERVER" in open(os.path.join(self.home, "stdout.log")).read(): break
            time.sleep(0.05)
        self.startup = time.time() - self.t_start
        self.out = open(os.path.join(self.home, "stdout.log")).read()

    def cli(self, *args):
        r = subprocess.run(["java", "-jar", JAR, "--home", self.home] + list(args), capture_output=True, text=True, env=self.env)
        return r.stdout + r.stderr

    def password(self):
        return [l for l in self.out.splitlines() if "pairing password:" in l][0].split(":")[1].strip()

    def stop(self):
        self.p.send_signal(signal.SIGTERM)
        try: self.p.wait(20)
        except subprocess.TimeoutExpired: self.p.kill()


def wait_until(c, sid, pred, timeout=8.0):
    end = time.time() + timeout
    while time.time() < end:
        scr = c.screens.get(sid)
        if scr and pred(scr.text()): return scr
        try: c.recv(timeout=0.2)
        except TimeoutError: pass
    raise AssertionError("condition not met. Screen:\n" + (c.screens[sid].text() if sid in c.screens else ""))


def client(srv, transport="wss", **kw):
    return Client("127.0.0.1", transport, tcp_port=srv.tcp, tls_port=srv.tls, **kw)


def main():
    for f in os.listdir("/tmp"):
        if f.startswith(".rt_") or f.startswith("rt_"):
            os.remove(os.path.join("/tmp", f))
    S = Server("security.encryption=preferred\nsessions.max=6\n")
    print("server 1 started in %.2fs (first start includes certificate creation)" % S.startup)

    def t_discovery():
        found = rtclient.discover(timeout=1.0, port=S.disc, target="127.0.0.1")
        assert found and found[0]["t"] == "here" and found[0]["tls"] == S.tls, found
        return "ping %.2f ms, name=%s, os=%s" % (found[0]["_ping_ms"], found[0]["name"], found[0]["os"])
    check("discovery probe answered (UDP)", t_discovery)

    state = {}

    def t_wss_basic():
        c = client(S, "wss"); state["c"] = c
        r = c.handshake(); assert r["t"] == "ready", r
        o = c.open(cols=100, rows=30); sid = o["s"]; state["sid"] = sid
        c.type(sid, "echo hello-$((6*7))\n")
        c.wait_screen(sid, "hello-42")
        return "shell=%s" % o["shellName"]
    check("wss: local connect, open shell, run command", t_wss_basic)

    def t_latency():
        c, sid = state["c"], state["sid"]
        samples = []
        for i in range(15):
            marker = "Z%03d" % i
            t0 = time.time()
            c.type(sid, marker)
            c.wait_screen(sid, marker, timeout=3)
            samples.append((time.time() - t0) * 1000)
            c.key(sid, "c", ["ctrl"])
            time.sleep(0.05)
        samples.sort()
        state["latency"] = samples
        return "keystroke->echo frame: median %.1f ms, max %.1f ms (loopback)" % (samples[len(samples) // 2], samples[-1])
    check("input latency measurement (wss)", t_latency)

    def t_resize():
        c, sid = state["c"], state["sid"]
        c.send({"t": "resize", "s": sid, "cols": 120, "rows": 40})
        c.type(sid, "clear; stty size\n")
        c.wait_screen(sid, "40 120")
    check("resize propagates to PTY (stty size)", t_resize)

    def t_keys():
        c, sid = state["c"], state["sid"]
        c.type(sid, "echo first-cmd\n"); c.wait_screen(sid, "first-cmd")
        c.key(sid, "Up"); c.key(sid, "Backspace"); c.type(sid, "X\n")
        c.wait_screen(sid, "first-cmX")
        c.type(sid, "sleep 30\n"); time.sleep(0.4); c.key(sid, "c", ["ctrl"])
        c.type(sid, "echo after-ctrl-c\n"); c.wait_screen(sid, "after-ctrl-c")
    check("history (Up), Backspace, Ctrl+C", t_keys)

    def t_colors():
        c, sid = state["c"], state["sid"]
        c.type(sid, "clear; printf '\\033[31mREDTEXT\\033[0m \\033[1;44mBOLDBLUE\\033[0m \\033[38;2;10;200;30mTRUE\\033[0m\\n'\n")
        scr = c.wait_screen(sid, "BOLDBLUE TRUE")
        runs = [r for row in scr.runs for r in row]
        red = [r for r in runs if r[1] == "REDTEXT"][0]
        bb = [r for r in runs if r[1] == "BOLDBLUE"][0]
        tc = [r for r in runs if "TRUE" == r[1].strip()][0]
        assert red[2] == 1 and bb[3] == 4 and bb[4] & 1 and tc[2] == 0x1000000 | (10 << 16) | (200 << 8) | 30, (red, bb, tc)
        return "red fg=1, blue bg=4 bold, truecolor ok"
    check("ANSI colors: 16-color, bold, truecolor", t_colors)

    def t_tabs():
        c = state["c"]
        o2 = c.open(cols=80, rows=24); s2 = o2["s"]; s1 = state["sid"]
        c.type(s2, "cd /tmp && export TABVAR=two && pwd\n"); c.wait_screen(s2, "/tmp")
        c.send({"t": "view", "s": [s1]})
        c.type(s1, "clear; echo \"var=[$TABVAR]\"; pwd\n"); scr = c.wait_screen(s1, "var=[]")
        assert "/tmp" not in scr.text().split("var=[]")[1].split("\n")[1]
        state["s2"] = s2
        c.send({"t": "view", "s": [s1, s2]})
        return "independent cwd + environment"
    check("tabs: independent sessions, cwd, environment", t_tabs)

    def t_background_running():
        c, s1, s2 = state["c"], state["sid"], state["s2"]
        c.send({"t": "view", "s": [s1]})
        c.type(s2, "for i in 1 2 3; do sleep 0.3; echo bg$i; done > /tmp/rt_bg.txt\n")
        time.sleep(1.6)
        assert open("/tmp/rt_bg.txt").read().split() == ["bg1", "bg2", "bg3"]
        c.send({"t": "view", "s": [s1, s2]})
    check("programs keep running in background tabs", t_background_running)

    def t_scrollback():
        c, sid = state["c"], state["sid"]
        c.type(sid, "clear; seq 1 300\n"); c.wait_screen(sid, "300")
        c.send({"t": "scroll", "s": sid, "off": 100})
        time.sleep(0.4)
        while True:
            try: c.recv(timeout=0.3)
            except TimeoutError: break
        scr = c.screens[sid]
        assert scr.sb[0] == 100, scr.sb
        assert "300" not in scr.text() and "200" in scr.text(), scr.text()
        c.send({"t": "scroll", "s": sid, "off": 0}); time.sleep(0.3)
        return "history=%d lines" % scr.sb[1]
    check("scrollback (host-side, 100 lines up)", t_scrollback)

    def t_vim():
        c, sid = state["c"], state["sid"]
        f = "/tmp/rt_vim_test.txt"
        if os.path.exists(f): os.remove(f)
        c.type(sid, "clear; vim -u NONE -N " + f + "\n")
        wait_until(c, sid, lambda t: t.count("~") > 10 and "rt_vim_test" in t)
        c.type(sid, "ihello from vim"); c.key(sid, "Escape")
        c.type(sid, "ofull screen ok"); c.key(sid, "Escape")
        c.key(sid, "Up"); c.type(sid, "A!"); c.key(sid, "Escape")
        c.type(sid, ":wq\r")
        for _ in range(50):
            if os.path.exists(f): break
            time.sleep(0.1)
        time.sleep(0.3)
        content = open(f).read()
        assert content == "hello from vim!\nfull screen ok\n", repr(content)
        wait_until(c, sid, lambda t: t.count("~") < 3 and ("$" in t or "#" in t))  # back on the main screen
        return "insert/escape/arrow/:wq -> file correct"
    check("vim: full-screen editing, arrows in app mode", t_vim)

    def t_nano():
        c, sid = state["c"], state["sid"]
        f = "/tmp/rt_nano_test.txt"
        if os.path.exists(f): os.remove(f)
        c.type(sid, "nano " + f + "\n")
        c.wait_screen(sid, "GNU nano")
        c.type(sid, "nano line one\rline two")
        c.key(sid, "o", ["ctrl"]); time.sleep(0.4); c.key(sid, "Enter"); time.sleep(0.4)
        c.key(sid, "x", ["ctrl"]); time.sleep(0.6)
        content = open(f).read()
        assert content == "nano line one\nline two\n", repr(content)
        return "Ctrl+O / Ctrl+X -> file correct"
    check("nano: full-screen editing with Ctrl keys", t_nano)

    def t_osc52():
        c, sid = state["c"], state["sid"]
        b64 = base64.b64encode(b"copied on host").decode()
        c.type(sid, "printf '\\033]52;c;%s\\a'\n" % b64)
        m = c.recv(timeout=5, want="clip")
        assert m["text"] == "copied on host"
    check("clipboard host->TV via OSC 52", t_osc52)

    def t_cli_clip():
        out = S.cli("clip", "hello", "tv")
        m = state["c"].recv(timeout=5, want="clip")
        assert m["text"] == "hello tv", m
        return out.strip()
    check("clipboard host->TV via CLI ('clip')", t_cli_clip)

    def t_cli_status():
        out = S.cli("status")
        assert "TestTV" in out and "wss" in out, out
        out2 = S.cli("devices")
        assert "TestTV" in out2
        return out.splitlines()[1]
    check("admin CLI status/devices list connected TV", t_cli_status)

    def t_crash_isolation():
        c, s1, s2 = state["c"], state["sid"], state["s2"]
        c.type(s2, "kill -9 $$\n")
        m = c.recv(timeout=8, want="exit")
        assert m["s"] == s2, m
        c.type(s1, "echo still-alive\n"); c.wait_screen(s1, "still-alive")
        c.send({"t": "close", "s": s2}); c.recv(timeout=5, want="closed")
        return "exit reason: " + m["reason"]
    check("one shell crashing does not affect others", t_crash_isolation)

    def t_limits():
        c = state["c"]
        opened = []
        while True:
            o = c.open()
            if o["t"] == "openerr": break
            opened.append(o["s"])
        for s in opened:
            c.send({"t": "close", "s": s}); c.recv(timeout=10, want="closed")
        c.send({"t": "view", "s": [state["sid"]]})
        return "%d extra opened before: %s" % (len(opened), o["msg"][:60])
    check("sessions.max limit enforced with explanation", t_limits)

    def t_bye():
        c, sid = state["c"], state["sid"]
        c.type(sid, "sleep 777 & echo started\n"); c.wait_screen(sid, "started")
        t0 = time.time()
        c.send({"t": "bye"})
        c.recv(timeout=20, want="byeok")
        dt = time.time() - t0
        time.sleep(0.5)
        alive = subprocess.run(["pgrep", "-f", "sleep 777"], capture_output=True).stdout.strip()
        assert not alive, "background job still alive"
        c.close()
        return "graceful close took %.2fs" % dt
    check("intentional disconnect: graceful shutdown, byeok", t_bye)

    def t_unexpected():
        c = client(S, "tcp"); assert c.handshake()["t"] == "ready"
        sid = c.open()["s"]
        c.type(sid, "sleep 888\n"); time.sleep(0.5)
        c.t.sock.shutdown(socket.SHUT_RDWR); c.t.sock.close()  # abrupt network loss
        for _ in range(100):
            if not subprocess.run(["pgrep", "-f", "sleep 888"], capture_output=True).stdout.strip(): break
            time.sleep(0.1)
        else:
            raise AssertionError("session not cleaned up")
        log = open(os.path.join(S.home, "logs", "server.0.log")).read()
        assert "sessions are not restored" in log
        return "terminals closed, not restored"
    check("unexpected disconnect: sessions closed, not restored", t_unexpected)

    def t_poll():
        c = client(S, "poll"); r = c.handshake(); assert r["t"] == "ready", r
        sid = c.open()["s"]
        c.type(sid, "echo via-https-poll-$((2+3))\n"); c.wait_screen(sid, "via-https-poll-5")
        c.send({"t": "bye"}); c.recv(timeout=15, want="byeok"); c.close()
    check("https long-poll transport end to end", t_poll)

    def t_tcp_plain():
        c = client(S, "tcp"); r = c.handshake(); assert r["t"] == "ready", r
        w = [e for e in c.events if e["t"] == "welcome"][0]
        assert "encWarn" in w
        sid = c.open()["s"]; c.type(sid, "echo plain-ok\n"); c.wait_screen(sid, "plain-ok")
        c.send({"t": "bye"}); c.recv(timeout=15, want="byeok"); c.close()
        return "warning shown: " + w["encWarn"][:40]
    check("plain TCP (encryption=preferred) with warning", t_tcp_plain)

    def t_version_mismatch():
        c = client(S, "tcp")
        c.send({"t": "hello", "proto": [2, 0], "app": "9.9", "device": {"id": "mm1", "name": "Old"}})
        w = c.recv(want=["welcome", "refused"])
        assert w["t"] == "welcome" and w["compat"] == "warn" and "mismatch" in w["warn"]
        c.close()
        return "warned, not refused"
    check("version mismatch warns but connects", t_version_mismatch)

    # idle measurements on server 1
    def t_idle():
        time.sleep(3)
        pid = S.p.pid
        def cpu():
            f = open("/proc/%d/stat" % pid).read().split(")")[1].split()
            return int(f[11]) + int(f[12])
        c0 = cpu(); time.sleep(10); c1 = cpu()
        rss = int([l for l in open("/proc/%d/status" % pid) if l.startswith("VmRSS")][0].split()[1]) // 1024
        hz = os.sysconf("SC_CLK_TCK")
        return "idle CPU %.2f%% over 10s, RSS %d MB" % ((c1 - c0) / hz / 10 * 100, rss)
    check("idle CPU / memory (no clients)", t_idle)
    S.stop()

    # ---------------- server 2: encryption required + pairing required (simulates remote rules on loopback)
    S2 = Server("security.encryption=required\nsecurity.local_requires_pairing=true\nsecurity.max_failed_attempts=3\n", base=47800)
    print("server 2 started in %.2fs" % S2.startup)
    pw = S2.password()
    st = {}

    def t_enc_required():
        c = client(S2, "tcp")
        c.send({"t": "hello", "proto": [1, 0], "app": "t", "device": {"id": "x1", "name": "T"}})
        r = c.recv(want=["refused", "welcome"])
        assert r["t"] == "refused" and r["code"] == "encryption_required", r
        return r["msg"][:60]
    check("encryption=required refuses plain TCP", t_enc_required)

    def t_ca_mac():
        c = client(S2, "wss", password=pw)  # verifies the CA MAC with the password before trusting
        c.close()
        try:
            client(S2, "wss", password="AAAA-BBBB-CCCC-DDDD")
            raise AssertionError("wrong password accepted the CA")
        except AssertionError as e:
            if "MITM" not in str(e): raise
        return "CA certificate verified with password HMAC"
    check("remote first contact: CA verified via password MAC", t_ca_mac)

    def t_pair_wrong():
        ca = client(S2, "wss", password=pw); st["ca0"] = ca.ca_pem; ca.close()
        c = client(S2, "wss", password="WRONG-PASS-WORD-XXXX", device_id="dev-pair", ca_pem=st["ca0"])
        r = c.handshake(); assert r["t"] == "autherr" and r["reason"] == "bad_proof", r
        c.close()
    check("pairing with wrong password rejected", t_pair_wrong)

    def t_pair_ok():
        c = client(S2, "wss", password=pw, device_id="dev-pair")
        r = c.handshake(); assert r["t"] == "ready" and r.get("token"), r
        st["token"] = r["token"]; st["ca"] = c.ca_pem
        c.send({"t": "bye"}); c.recv(timeout=10, want="byeok"); c.close()
    check("pairing with correct password -> device token", t_pair_ok)

    def t_token_reconnect():
        out = S2.cli("password", "--regenerate")  # old password invalid; token must still work
        c = client(S2, "wss", device_id="dev-pair", token=st["token"], ca_pem=st["ca"])
        r = c.handshake(); assert r["t"] == "ready", r
        st["c"] = c
        return "reconnected without password after regeneration"
    check("paired TV reconnects with token (no password)", t_token_reconnect)

    def t_revoke():
        c = st["c"]
        sid = c.open()["s"]
        out = S2.cli("revoke", "dev-pair")
        m = c.recv(timeout=5, want="refused")
        assert m["code"] == "kicked"
        c2 = client(S2, "wss", device_id="dev-pair", token=st["token"], ca_pem=st["ca"])
        r = c2.handshake(); assert r["t"] == "refused" and r["code"] == "revoked", r
        return out.strip()
    check("admin revoke disconnects immediately and blocks", t_revoke)

    def t_rate_limit():
        for i in range(3):
            try:
                c = client(S2, "wss", password="BAD", device_id="dev-rl", ca_pem=st["ca"])
                r = c.handshake(); c.close()
            except (OSError, TimeoutError):
                pass  # the server closes the connection when it starts blocking
        c = client(S2, "wss", password=pw, device_id="dev-rl", ca_pem=st["ca"])
        r = c.handshake()
        assert r["t"] == "refused" and r["code"] == "blocked", r
        return r["msg"]
    check("repeated failures temporarily block the address", t_rate_limit)

    def t_restart_fast():
        S2.stop()
        S3 = Server("security.encryption=required\n", base=47800)
        S3.home  # new home -> includes cert creation; measure warm start on same home instead
        S3.stop()
        # warm start: reuse S2's home
        env = S2.env
        t0 = time.time()
        p = subprocess.Popen(["java", "-jar", JAR, "--home", S2.home, "run"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env, text=True)
        line = ""
        while "ROKU TERMINAL SERVER" not in line: line = p.stdout.readline()
        dt = time.time() - t0
        p.send_signal(signal.SIGTERM); p.wait(20)
        return "warm start to ready: %.2fs (JVM launch included); %s" % (dt, line.strip())
    check("startup time (warm, existing certificate)", t_restart_fast)

    print()
    passed = sum(1 for r in results if r[1])
    print("%d/%d checks passed" % (passed, len(results)))
    with open(os.path.join(ROOT, "tools", "e2e_last_run.json"), "w") as f:
        json.dump([{"name": n, "pass": p, "detail": d} for n, p, d in results], f, indent=1)
    sys.exit(0 if passed == len(results) else 1)


if __name__ == "__main__":
    main()
