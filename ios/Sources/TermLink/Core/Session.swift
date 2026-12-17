// TermLink - connection, authentication, tabs, frames
// SPDX-License-Identifier: GPL-3.0-or-later

import Foundation
import SwiftUI
import UIKit

// MARK: - Screen model (filled from server frames; the emulator runs on the computer)

struct Run {
    let col: Int
    let text: String
    let fg: Int
    let bg: Int
    let flags: Int
}

final class TerminalBuffer {
    var cols = 80
    var rows = 24
    var lines: [[Run]] = []
    var cursorX = 0, cursorY = 0
    var cursorVisible = true
    var scrollOffset = 0, scrollTotal = 0
    var onChange: (() -> Void)?

    func apply(_ f: [String: Any]) {
        let c = f["c"] as? Int ?? cols, h = f["h"] as? Int ?? rows
        if (f["full"] as? Bool) == true || c != cols || h != rows || lines.count != h {
            cols = c
            rows = h
            lines = Array(repeating: [], count: h)
        }
        if let rowsData = f["r"] as? [[Any]] {
            for row in rowsData where row.count == 2 {
                guard let y = row[0] as? Int, y >= 0, y < lines.count, let runs = row[1] as? [[Any]] else { continue }
                lines[y] = runs.compactMap { r in
                    guard r.count >= 5, let col = r[0] as? Int, let text = r[1] as? String,
                          let fg = r[2] as? Int, let bg = r[3] as? Int, let fl = r[4] as? Int else { return nil }
                    return Run(col: col, text: text, fg: fg, bg: bg, flags: fl)
                }
            }
        }
        if let cur = f["cur"] as? [Int], cur.count >= 3 {
            cursorX = cur[0]; cursorY = cur[1]; cursorVisible = cur[2] == 1
        }
        if let sb = f["sb"] as? [Int], sb.count >= 2 { scrollOffset = sb[0]; scrollTotal = sb[1] }
        onChange?()
    }

    func clear() {
        lines = Array(repeating: [], count: rows)
        onChange?()
    }
}

final class TermTab: ObservableObject, Identifiable {
    let id = UUID()
    let ref: Int
    @Published var sid: Int?
    @Published var name: String
    @Published var title = ""
    @Published var custom = false
    @Published var exitReason: String?
    @Published var closing = false
    var watch = false
    let buffer = TerminalBuffer()

    init(ref: Int, name: String) { self.ref = ref; self.name = name }

    var label: String { custom ? name : (title.isEmpty ? name : title) }
}

struct ShellInfo: Identifiable, Hashable { let id: String; let name: String; let path: String }

struct Toast: Identifiable, Equatable {
    let id = UUID()
    let text: String
    let important: Bool
}

struct ConnectTarget {
    var host: String
    var tlsPort: Int = 47622
    var tcpPort: Int = 47621
    var encrypted: Bool = true
    var serverId: String?
    var expectFingerprint: String?
    var remote: Bool = false
    var label: String
    var savedId: UUID?
    var password: String?
}

enum ConnState: Equatable {
    case idle, connecting(String), needPassword(String), ready, closing, lost(String), failed(String)
}

// MARK: - Session

@MainActor
final class Session: ObservableObject {
    @Published var state: ConnState = .idle
    @Published var tabs: [TermTab] = []
    @Published var paneTab: [Int?] = [nil, nil]
    @Published var activePane = 0
    @Published var split = false
    @Published var toasts: [Toast] = []
    @Published var clipboard: String?
    @Published var sticky: [String] = []
    @Published var otherSessions: [[String: Any]]?
    @Published private(set) var transportName = ""
    @Published private(set) var serverName = ""
    @Published private(set) var shells: [ShellInfo] = []
    @Published private(set) var permission = "full"
    @Published private(set) var defaultShell = ""

    let store: Store
    private var transport: Transport?
    private var target: ConnectTarget?
    private var nonce = ""
    private var newPin: String?
    private var usedTOFU = false
    private var refusedMessage: String?
    private var intentional = false
    private var ready = false
    private var nextRef = 1
    private var lastSend = Date(), lastRecv = Date()
    private var keepAlive: Timer?
    private var openTimeout: DispatchWorkItem?
    var paneGrid: [(cols: Int, rows: Int)] = [(80, 24), (80, 24)]

    init(store: Store) { self.store = store }

    var isConnected: Bool { state == .ready }

    // MARK: notifications (10 s ordinary, 30 s important; tap to dismiss)

    func notify(_ text: String, important: Bool = false) {
        let t = Toast(text: text, important: important)
        toasts.insert(t, at: 0)
        if toasts.count > 4 { toasts.removeLast() }
        DispatchQueue.main.asyncAfter(deadline: .now() + (important ? 30 : 10)) { [weak self] in
            self?.toasts.removeAll { $0.id == t.id }
        }
    }

    func dismiss(_ t: Toast) { toasts.removeAll { $0.id == t.id } }

    // MARK: connecting

    func connect(_ t: ConnectTarget) {
        teardown()
        target = t
        intentional = false
        ready = false
        refusedMessage = nil
        newPin = nil
        usedTOFU = false
        tabs = []
        paneTab = [nil, nil]
        activePane = 0
        state = .connecting("Connecting to \(t.label)…")
        if !t.encrypted {
            start(TCPTransport(host: t.host, port: t.tcpPort), name: "tcp")
            return
        }
        if let pem = store.pin(for: t.serverId) {
            openSecure(t, pem: pem)
            return
        }
        if t.remote && (t.password ?? "").isEmpty {
            state = .needPassword("Enter the pairing password shown by 'roku-terminal-server password' on \(t.label).")
            return
        }
        state = .connecting("Checking the computer's certificate…")
        let nonce = RTCrypto.randomHex(12)
        HTTPS.getJSON(host: t.host, port: t.tlsPort, path: "/v1/ca?nonce=\(nonce)", pinnedPEM: nil) { [weak self] obj, err in
            Task { @MainActor [weak self] in self?.gotCA(obj, err, nonce: nonce, target: t) }
        }
    }

    private func gotCA(_ obj: [String: Any]?, _ err: String?, nonce: String, target t: ConnectTarget) {
        guard case .connecting = state else { return }
        guard let obj, let pem = obj["pem"] as? String, let claimed = obj["fp"] as? String,
              let der = RTCrypto.derFromPEM(pem) else {
            fail(err ?? "The computer sent no certificate. Is this a Roku Terminal host server?")
            return
        }
        let fp = RTCrypto.sha256Hex(der)
        guard RTCrypto.equalHex(fp, claimed) else { fail("Certificate fingerprint mismatch. Connection refused for safety."); return }
        if let expect = t.expectFingerprint, !expect.isEmpty, !RTCrypto.equalHex(expect, fp) {
            fail("This computer's certificate changed since it was discovered. Connection refused for safety.")
            return
        }
        if let pw = t.password, !pw.isEmpty {
            guard let mac = obj["mac"] as? String else { fail("The computer does not allow remote pairing."); return }
            let expect = RTCrypto.hmacHex(key: RTCrypto.normalizePassword(pw), message: "ca|\(nonce)|\(fp)")
            guard RTCrypto.equalHex(expect, mac) else {
                fail("The pairing password is wrong, or someone is intercepting the connection.")
                return
            }
        } else {
            usedTOFU = true   // local first contact: trust on first use
        }
        newPin = pem
        openSecure(t, pem: pem)
    }

    private func openSecure(_ t: ConnectTarget, pem: String) {
        guard let ws = WebSocketTransport(host: t.host, port: t.tlsPort, pinnedPEM: pem) else { fail("Invalid address"); return }
        start(ws, name: "wss")
    }

    private func start(_ tr: Transport, name: String) {
        transport = tr
        transportName = name
        tr.onOpen = { [weak self] in self?.opened() }
        tr.onMessage = { [weak self] m in self?.handle(m) }
        tr.onClose = { [weak self] reason in self?.transportClosed(reason) }
        tr.start()
        let work = DispatchWorkItem { [weak self] in
            guard let self, case .connecting = self.state, self.transport === tr else { return }
            self.transport?.close()
            self.fail("No answer from the computer (timed out). Check the address, port and firewall.")
        }
        openTimeout = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 12, execute: work)
    }

    private func opened() {
        lastRecv = Date()
        state = .connecting("Connected, identifying…")
        let device = UIDevice.current
        send(["t": "hello", "proto": [1, 0], "app": "ios-0.1.0",
              "device": ["id": store.deviceId, "name": device.name, "model": "\(device.model) / iOS \(device.systemVersion)"]])
        keepAlive?.invalidate()
        keepAlive = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
    }

    private func tick() {
        guard transport != nil else { return }
        if Date().timeIntervalSince(lastSend) > 15 { send(["t": "ping", "n": Int(Date().timeIntervalSince1970)]) }
        if Date().timeIntervalSince(lastRecv) > 50 {
            transport?.close()
            transportClosed("No response from the computer for 50 seconds.")
        }
    }

    func submitPassword(_ pw: String) {
        guard var t = target else { return }
        if usedTOFU || store.pin(for: t.serverId) == nil || transport == nil {
            // reconnect so that the certificate itself is verified with the password
            t.password = pw
            connect(t)
        } else {
            state = .connecting("Pairing…")
            send(["t": "auth", "method": "pair",
                  "proof": RTCrypto.hmacHex(key: RTCrypto.normalizePassword(pw), message: "pair|\(nonce)|\(store.deviceId)")])
        }
    }

    func cancelConnect() {
        intentional = true
        teardown()
        state = .idle
    }

    func reconnect() {
        guard var t = target else { return }
        t.password = nil
        connect(t)
    }

    /// Intentional disconnect: the computer closes the terminals gracefully, then confirms.
    func disconnect() {
        guard transport != nil, state == .ready else { teardown(); state = .idle; return }
        intentional = true
        state = .closing
        send(["t": "bye"])
        DispatchQueue.main.asyncAfter(deadline: .now() + 70) { [weak self] in
            guard let self, self.state == .closing else { return }
            self.teardown()
            self.state = .idle
        }
    }

    private func fail(_ msg: String) {
        teardown()
        state = .failed(msg)
        notify("Connection failed: \(msg)", important: true)
    }

    private func transportClosed(_ reason: String) {
        let wasReady = ready
        transport = nil
        keepAlive?.invalidate()
        if intentional { state = .idle; return }
        if let r = refusedMessage { state = .failed(r); return }
        if wasReady {
            state = .lost(reason)
            notify("Computer disconnected: \(reason)", important: true)
        } else if case .needPassword = state {
            return
        } else {
            fail(reason)
        }
    }

    private func teardown() {
        openTimeout?.cancel()
        keepAlive?.invalidate()
        keepAlive = nil
        let t = transport
        transport = nil
        t?.close()
        ready = false
    }

    // MARK: sending

    func send(_ m: [String: Any]) {
        lastSend = Date()
        transport?.send(m)
    }

    var activeTab: TermTab? {
        guard let i = paneTab[activePane], i < tabs.count else { return nil }
        return tabs[i]
    }

    func tab(inPane p: Int) -> TermTab? {
        guard let i = paneTab[p], i < tabs.count else { return nil }
        return tabs[i]
    }

    var canType: Bool {
        guard isConnected, permission != "readonly", let t = activeTab, t.sid != nil, t.exitReason == nil, !t.watch else { return false }
        return true
    }

    func sendKey(_ key: String, mods: [String] = []) {
        guard canType, let sid = activeTab?.sid else { return }
        var all = mods
        if !sticky.isEmpty { all += sticky; sticky = [] }
        send(["t": "key", "s": sid, "k": key, "m": all])
    }

    func sendText(_ text: String, paste: Bool = false) {
        guard canType, let sid = activeTab?.sid, !text.isEmpty else { return }
        if !sticky.isEmpty, text.count == 1 {
            sendKey(text)   // Ctrl/Alt (next) applies to this character
            return
        }
        send(["t": "in", "s": sid, "d": text, "paste": paste])
    }

    func run(_ b: Keybind) {
        switch b.kind {
        case .key: sendKey(b.key, mods: b.mods)
        case .text: sendText(b.text)
        case .sticky:
            sticky.append(b.sticky)
            notify("\(b.sticky.uppercased()) applies to the next key")
        }
    }

    func scroll(by lines: Int) {
        guard let sid = activeTab?.sid else { return }
        send(["t": "scroll", "s": sid, "by": lines])
    }

    func scrollToLive() {
        guard let sid = activeTab?.sid else { return }
        send(["t": "scroll", "s": sid, "off": 0])
    }

    // MARK: tabs and panes

    func openTab(shell: String = "") {
        guard isConnected, permission != "readonly" else { return }
        let ref = nextRef; nextRef += 1
        let t = TermTab(ref: ref, name: shell.isEmpty ? defaultShell : shell)
        tabs.append(t)
        show(tabIndex: tabs.count - 1, inPane: activePane)
        let g = paneGrid[activePane]
        send(["t": "open", "ref": ref, "shell": shell, "cols": g.cols, "rows": g.rows, "scrollback": store.settings.scrollback])
    }

    func watch(sid: Int) {
        let ref = nextRef; nextRef += 1
        let t = TermTab(ref: ref, name: "watch")
        t.watch = true
        tabs.append(t)
        show(tabIndex: tabs.count - 1, inPane: activePane)
        send(["t": "watch", "ref": ref, "s": sid])
    }

    func show(tabIndex i: Int, inPane p: Int) {
        let other = 1 - p
        if split, paneTab[other] == i { paneTab[other] = paneTab[p] }
        paneTab[p] = i
        if let sid = tabs[i].sid { send(["t": "resize", "s": sid, "cols": paneGrid[p].cols, "rows": paneGrid[p].rows]) }
        sendView()
    }

    func cycleTab(_ dir: Int) {
        let n = tabs.count
        guard n > 1, let cur = paneTab[activePane] else { return }
        for k in 1...n {
            let j = ((cur + dir * k) % n + n) % n
            if !(split && paneTab[1 - activePane] == j) { show(tabIndex: j, inPane: activePane); return }
        }
    }

    func closeActiveTab() {
        guard let i = paneTab[activePane] else { return }
        let t = tabs[i]
        if let sid = t.sid {
            t.closing = true
            send(["t": "close", "s": sid])
        } else {
            removeTab(i)
        }
    }

    private func removeTab(_ i: Int) {
        tabs.remove(at: i)
        for p in 0..<2 {
            if paneTab[p] == i { paneTab[p] = nil } else if let v = paneTab[p], v > i { paneTab[p] = v - 1 }
        }
        for p in 0..<(split ? 2 : 1) where paneTab[p] == nil {
            if let j = tabs.indices.first(where: { $0 != paneTab[1 - p] }) { paneTab[p] = j }
        }
        sendView()
    }

    func setSplit(_ on: Bool) {
        split = on
        if on {
            activePane = 0
            if let other = tabs.indices.first(where: { $0 != paneTab[0] }) {
                paneTab[1] = other
                sendView()
            } else {
                paneTab[1] = nil
                activePane = 1
                openTab()
            }
        } else {
            paneTab[0] = paneTab[activePane]
            paneTab[1] = nil
            activePane = 0
            sendView()
        }
    }

    func rename(_ t: TermTab, to name: String) {
        t.name = name
        t.custom = !name.isEmpty
        objectWillChange.send()
    }

    func useAsDefaultShell(_ t: TermTab) {
        send(["t": "prefs", "defaultShell": t.name])
        defaultShell = t.name
        notify("\(t.name) is now the default shell on this computer")
    }

    /// Called by a pane when its size in character cells changes.
    func paneResized(_ p: Int, cols: Int, rows: Int) {
        guard paneGrid[p].cols != cols || paneGrid[p].rows != rows else { return }
        paneGrid[p] = (cols, rows)
        if let t = tab(inPane: p), let sid = t.sid, !t.watch {
            send(["t": "resize", "s": sid, "cols": cols, "rows": rows])
        }
    }

    func sendView() {
        var sids: [Int] = []
        for p in 0..<(split ? 2 : 1) { if let t = tab(inPane: p), let sid = t.sid { sids.append(sid) } }
        send(["t": "view", "s": sids])
    }

    func requestSessions() { send(["t": "sessions"]) }

    // MARK: incoming messages

    private func handle(_ m: [String: Any]) {
        lastRecv = Date()
        guard let t = m["t"] as? String else { return }
        switch t {
        case "welcome": welcome(m)
        case "autherr":
            nonce = m["nonce"] as? String ?? nonce
            let msg = m["msg"] as? String ?? "Authentication failed"
            if (m["retry"] as? Bool) == true { state = .needPassword(msg) } else { refusedMessage = msg; fail(msg) }
        case "ready": becameReady(m)
        case "refused":
            let msg = m["msg"] as? String ?? "The computer refused the connection."
            refusedMessage = msg
            state = .failed(msg)
            notify(msg, important: true)
        case "byeok":
            teardown()
            state = .idle
            notify("Disconnected from \(serverName)")
        case "f":
            if let sid = m["s"] as? Int, let tab = tabs.first(where: { $0.sid == sid }) { tab.buffer.apply(m) }
        case "opened":
            if let ref = m["ref"] as? Int, let tab = tabs.first(where: { $0.ref == ref }) {
                tab.sid = m["s"] as? Int
                tab.name = (m["watch"] as? Bool) == true ? "watch:" + (m["shellName"] as? String ?? "") : (m["shell"] as? String ?? tab.name)
                if let i = tabs.firstIndex(where: { $0 === tab }), let p = (0..<2).first(where: { paneTab[$0] == i }), let sid = tab.sid {
                    send(["t": "resize", "s": sid, "cols": paneGrid[p].cols, "rows": paneGrid[p].rows])
                }
                sendView()
            }
        case "openerr":
            if let ref = m["ref"] as? Int, let i = tabs.firstIndex(where: { $0.ref == ref }) { removeTab(i) }
            notify(m["msg"] as? String ?? "Could not open a terminal", important: true)
        case "title":
            if let sid = m["s"] as? Int, let tab = tabs.first(where: { $0.sid == sid }) { tab.title = m["title"] as? String ?? "" }
        case "exit":
            if let sid = m["s"] as? Int, let tab = tabs.first(where: { $0.sid == sid }) {
                tab.exitReason = "process " + (m["reason"] as? String ?? "ended")
            }
        case "closed":
            if let sid = m["s"] as? Int, let i = tabs.firstIndex(where: { $0.sid == sid }) { removeTab(i) }
        case "clip":
            let text = m["text"] as? String ?? ""
            clipboard = text
            notify("Clipboard received from the computer: \(text.prefix(40))\(text.count > 40 ? "…" : "") (Paste in the key bar)")
        case "note":
            notify(m["msg"] as? String ?? "", important: (m["level"] as? String) == "important")
        case "err":
            notify(m["msg"] as? String ?? "Error")
        case "sessions":
            otherSessions = (m["list"] as? [[String: Any]] ?? []).filter { s in
                guard let sid = s["s"] as? Int else { return false }
                return !tabs.contains { $0.sid == sid }
            }
        case "shells":
            shells = parseShells(m["list"])
        default: break
        }
    }

    private func welcome(_ m: [String: Any]) {
        nonce = m["nonce"] as? String ?? ""
        let server = m["server"] as? [String: Any] ?? [:]
        serverName = server["name"] as? String ?? target?.label ?? ""
        if let id = server["id"] as? String { target?.serverId = id }
        if let w = m["warn"] as? String { notify(w, important: (m["compat"] as? String) == "warn") }
        if let w = m["encWarn"] as? String { notify(w, important: true) }
        let auth = m["auth"] as? String ?? "none"
        guard auth != "none" else { return }
        if auth == "token", let token = store.token(for: target?.serverId) {
            send(["t": "auth", "method": "token", "proof": RTCrypto.hmacHex(key: token, message: "auth|\(nonce)|\(store.deviceId)")])
        } else if let pw = target?.password, !pw.isEmpty, !usedTOFU {
            send(["t": "auth", "method": "pair",
                  "proof": RTCrypto.hmacHex(key: RTCrypto.normalizePassword(pw), message: "pair|\(nonce)|\(store.deviceId)")])
        } else {
            state = .needPassword("This computer requires the pairing password shown by 'roku-terminal-server password'.")
        }
    }

    private func parseShells(_ v: Any?) -> [ShellInfo] {
        (v as? [[String: Any]] ?? []).compactMap { s in
            guard let id = s["id"] as? String else { return nil }
            return ShellInfo(id: id, name: s["name"] as? String ?? id, path: s["path"] as? String ?? "")
        }
    }

    private func becameReady(_ m: [String: Any]) {
        openTimeout?.cancel()
        ready = true
        state = .ready
        permission = m["perm"] as? String ?? "full"
        shells = parseShells(m["shells"])
        defaultShell = m["defaultShell"] as? String ?? ""
        if let id = target?.serverId {
            if let pem = newPin { store.setPin(pem, for: id) }
            if let token = m["token"] as? String { store.setToken(token, for: id) }
            store.lastUsed[id] = Date()
            if let saved = target?.savedId, let i = store.computers.firstIndex(where: { $0.id == saved }),
               store.computers[i].serverId != id {
                store.computers[i].serverId = id
            }
        }
        if permission == "readonly" {
            notify("Read-only access: you can watch terminals that are already open (menu › Watch).")
        } else {
            openTab()
        }
    }
}
