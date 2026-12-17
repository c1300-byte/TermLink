// TermLink for Android - protocol tests of the core classes against a real Roku Terminal host server (desktop JVM).
// SPDX-License-Identifier: GPL-3.0-or-later
import org.termlink.android.core.*;
import java.net.InetAddress;
import java.util.*;
import java.util.concurrent.*;

public class CoreTest {
    static final ScheduledExecutorService EX = Executors.newSingleThreadScheduledExecutor();
    static final Map<Runnable, ScheduledFuture<?>> F = new ConcurrentHashMap<>();
    static final Net.Poster POSTER = new Net.Poster() {
        public void post(Runnable r) { EX.execute(r); }
        public void postDelayed(Runnable r, long ms) { F.put(r, EX.schedule(r, ms, TimeUnit.MILLISECONDS)); }
        public void cancel(Runnable r) { ScheduledFuture<?> f = F.remove(r); if (f != null) f.cancel(false); }
    };
    static class MemKV implements Store.KV {
        final Map<String, String> m = new HashMap<>();
        public String get(String k) { return m.get(k); }
        public void put(String k, String v) { if (v == null) m.remove(k); else m.put(k, v); }
        public Set<String> keys() { return new HashSet<>(m.keySet()); }
    }
    static final Store.SecretBox PLAIN = new Store.SecretBox() {
        public String seal(String p) { return "x" + p; } public String open(String s) { return s.substring(1); } };

    static int pass, failc;
    static void check(String name, boolean ok, String detail) {
        if (ok) pass++; else failc++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail == null ? "" : "  -- " + detail));
    }
    interface Cond { boolean ok() throws Exception; }
    static boolean waitFor(Cond c, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            final boolean[] r = {false}; final Exception[] ex = {null};
            EX.submit(() -> { try { r[0] = c.ok(); } catch (Exception e) { ex[0] = e; } }).get();
            if (r[0]) return true;
            Thread.sleep(50);
        }
        return false;
    }
    static <T> T on(Callable<T> c) throws Exception { return EX.submit(c).get(); }
    static void run(Runnable r) throws Exception { EX.submit(r).get(); }

    static String screen(Session.Tab t) {
        StringBuilder sb = new StringBuilder();
        for (Session.Run[] line : t.buffer.lines) { if (line != null) for (Session.Run r : line) sb.append(r.text); sb.append('\n'); }
        return sb.toString();
    }

    public static void main(String[] a) throws Exception {
        int base1 = Integer.parseInt(a[0]), base2 = Integer.parseInt(a[1]);
        String pw2 = a[2];

        // ---------------- discovery
        Discovery.port = base1;
        Discovery d = new Discovery(POSTER);
        d.extraTargets.add(InetAddress.getByName("127.0.0.1"));
        run(d::start);
        check("discovery finds the server", waitFor(() -> !d.found.isEmpty(), 4000), null);
        Discovery.Found f = on(() -> d.list().isEmpty() ? null : d.list().get(0));
        check("discovery reply has ports, fingerprint and ping", f != null && f.tlsPort == base1 + 2 && f.tcpPort == base1 + 1 && f.fingerprint != null && f.pingMs != null,
              f == null ? null : f.name + " " + f.os + " v" + f.version + " ping " + f.pingMs + " ms enc=" + f.enc);
        run(() -> d.ping("p1", "127.0.0.1", base1 + 2, true));
        check("ping saved profile via HTTPS /v1/info", waitFor(() -> d.pings.containsKey("p1") && d.pings.get("p1").online, 4000), null);
        run(() -> d.ping("p2", "127.0.0.1", base1 + 1, false));
        check("ping saved profile via plain TCP info", waitFor(() -> d.pings.containsKey("p2") && d.pings.get("p2").online, 4000), null);
        run(d::stop);

        // ---------------- server 1: local, no pairing
        MemKV kv = new MemKV();
        Store store = new Store(kv, PLAIN);
        Session s = new Session(store, POSTER, "Test phone", "JVM");
        Session.Target t = new Session.Target();
        t.host = "127.0.0.1"; t.tlsPort = base1 + 2; t.tcpPort = base1 + 1; t.label = "local"; t.expectFingerprint = f == null ? null : f.fingerprint;
        run(() -> s.connect(t));
        check("secure WebSocket connect (trust on first use, discovered fingerprint)", waitFor(() -> s.state == Session.State.READY, 8000), s.stateText);
        check("transport is wss", "wss".equals(s.transportName), s.transportName);
        check("first tab opened", waitFor(() -> s.activeTab() != null && s.activeTab().sid != null, 5000), null);
        run(() -> s.paneResized(0, 90, 30));
        Thread.sleep(800);
        run(() -> s.sendText("echo hello-$((6*7))-android\r", false));
        check("command output arrives in frames", waitFor(() -> screen(s.activeTab()).contains("hello-42-android"), 5000), null);
        check("resize applied", on(() -> s.activeTab().buffer.cols == 90 && s.activeTab().buffer.rows == 30), on(() -> s.activeTab().buffer.cols + "x" + s.activeTab().buffer.rows));
        run(() -> s.sendText("sleep 30\r", false));
        Thread.sleep(400);
        run(() -> s.sendKey("c", Arrays.asList("ctrl")));
        run(() -> s.sendText("echo after-ctrl-c\r", false));
        check("Ctrl+C interrupts", waitFor(() -> screen(s.activeTab()).contains("\nafter-ctrl-c\n"), 3000), null);
        run(() -> { s.sticky.add("ctrl"); s.sendText("l", false); });
        Thread.sleep(500);
        check("sticky Ctrl + l clears the screen", on(() -> !screen(s.activeTab()).contains("hello-42-android")), on(() -> screen(s.activeTab()).trim()));
        String serverId = on(() -> s.target().serverId);
        check("certificate pinned after first contact", store.pin(serverId) != null, serverId);
        run(() -> s.openTab(""));
        check("second tab", waitFor(() -> s.tabs.size() == 2 && s.tabs.get(1).sid != null, 5000), null);
        run(() -> s.setSplit(true));
        check("split view shows two tabs", on(() -> s.split && s.paneTab[0] != null && s.paneTab[1] != null && !s.paneTab[0].equals(s.paneTab[1])), null);
        run(() -> { s.setActivePane(1); s.sendText("printf 'pane-two\\n'\r", false); });
        check("input goes to the active pane", waitFor(() -> screen(s.tabInPane(1)).contains("pane-two\n") && !screen(s.tabInPane(0)).contains("pane-two"), 5000), on(() -> "P0[" + screen(s.tabInPane(0)).trim() + "] P1[" + screen(s.tabInPane(1)).trim() + "] active=" + s.activePane));
        run(() -> s.sendText("exit\r", false));
        check("shell exit is shown on the tab", waitFor(() -> s.tabInPane(1).exitReason != null, 5000), on(() -> s.tabInPane(1).exitReason));
        run(s::closeActiveTab);
        check("closing the exited tab removes it", waitFor(() -> s.tabs.size() == 1, 5000), "tabs=" + on(() -> s.tabs.size()));
        run(() -> { s.setSplit(false); s.requestSessions(); });
        check("sessions list", waitFor(() -> s.otherSessions != null, 3000), null);
        run(s::disconnect);
        check("graceful disconnect (bye/byeok)", waitFor(() -> s.state == Session.State.IDLE, 10000), s.stateText);

        Session.Target t2 = t.copy(); t2.serverId = serverId;
        run(() -> s.connect(t2));
        check("reconnect with pinned certificate", waitFor(() -> s.state == Session.State.READY, 8000), s.stateText);
        run(s::disconnect);
        waitFor(() -> s.state == Session.State.IDLE, 10000);

        store.setPin(serverId, store.pin(serverId).replace("MII", "MIJ"));   // corrupt the pin -> must refuse
        run(() -> s.connect(t2));
        check("wrong pinned certificate is refused", waitFor(() -> s.state == Session.State.FAILED, 8000), s.stateText);

        Session.Target tp = t.copy(); tp.encrypted = false;
        run(() -> { s.toasts.clear(); s.connect(tp); });
        check("plain TCP connect when encryption is optional", waitFor(() -> s.state == Session.State.READY && "tcp".equals(s.transportName), 8000), s.stateText);
        check("plain TCP shows encryption warning", on(() -> { for (Session.Toast x : s.toasts) if (x.important) return true; return false; }), null);
        run(s::disconnect);
        waitFor(() -> s.state == Session.State.IDLE, 10000);

        // ---------------- server 2: pairing required, encryption required
        Store store2 = new Store(new MemKV(), PLAIN);
        Session s2 = new Session(store2, POSTER, "Test phone 2", "JVM");
        Session.Target r = new Session.Target();
        r.host = "127.0.0.1"; r.tlsPort = base2 + 2; r.tcpPort = base2 + 1; r.label = "remote"; r.remote = true;
        run(() -> s2.connect(r));
        check("remote computer asks for the pairing password first", waitFor(() -> s2.state == Session.State.NEED_PASSWORD, 3000), s2.stateText);
        run(() -> s2.submitPassword("WRONG-PASS-WORD-0000"));
        check("wrong password is rejected before trusting the certificate", waitFor(() -> s2.state == Session.State.FAILED, 8000), s2.stateText);
        run(() -> s2.submitPassword(pw2.toLowerCase()));
        check("pairing with the password (lower case, dashes)", waitFor(() -> s2.state == Session.State.READY, 8000), s2.stateText);
        String id2 = on(() -> s2.target().serverId);
        check("pairing token stored", store2.token(id2) != null, null);
        run(s2::disconnect);
        waitFor(() -> s2.state == Session.State.IDLE, 10000);
        Session.Target r2 = r.copy(); r2.serverId = id2; r2.password = null;
        run(() -> s2.connect(r2));
        check("reconnect with token, no password", waitFor(() -> s2.state == Session.State.READY, 8000), s2.stateText);
        Session.Target rp = r2.copy(); rp.encrypted = false;
        run(() -> s2.connect(rp));
        check("encryption=required refuses plain TCP with a message", waitFor(() -> s2.state == Session.State.FAILED && s2.stateText.contains("requires an encrypted"), 8000), s2.stateText);

        // a different, valid certificate pinned for server 1 must be refused by the TLS handshake
        store.setPin(serverId, store2.pin(id2));
        run(() -> s.connect(t2));
        check("certificate of another server is refused", waitFor(() -> s.state == Session.State.FAILED, 8000), s.stateText);

        System.out.println("\n" + pass + " passed, " + failc + " failed");
        System.exit(failc == 0 ? 0 : 1);
    }
}
