// TermLink - computer discovery and pings
// SPDX-License-Identifier: GPL-3.0-or-later
//
// iOS only lets apps send UDP broadcast/multicast with Apple's special multicast
// entitlement, which free developer accounts cannot get. So instead of a broadcast the
// app sends the normal discovery probe ("RKTERM1 DISCOVER <nonce>") by unicast to every
// address of the Wi-Fi/Ethernet subnet (at most 1024 addresses) every 30 seconds.
// The server answers probes from any address, so no server change is needed.
// iOS asks the user once for "Local Network" permission.

import Darwin
import Foundation

struct DiscoveredComputer: Identifiable, Equatable {
    var id: String          // server id
    var name: String
    var os: String
    var version: String
    var ip: String
    var pingMs: Int?
    var enc: String
    var tlsPort: Int
    var tcpPort: Int
    var fingerprint: String?
    var lastSeen: Date
}

struct PingResult: Equatable {
    var online: Bool
    var pingMs: Int?
    var os: String?
    var version: String?
    var serverId: String?
}

@MainActor
final class Discovery: ObservableObject {
    @Published private(set) var computers: [DiscoveredComputer] = []
    @Published private(set) var pings: [UUID: PingResult] = [:]   // keyed by Profile.id
    @Published private(set) var note: String?

    private var timer: Timer?
    private var probes: [String: Date] = [:]
    private var found: [String: DiscoveredComputer] = [:]
    private let port: UInt16 = 47620
    private var socketFD: Int32 = -1
    var profilesToPing: [Profile] = []

    func start() {
        guard timer == nil else { return }
        openSocket()
        round()
        timer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.round() }
        }
    }

    func stop() {
        timer?.invalidate()
        timer = nil
        if socketFD >= 0 { Darwin.close(socketFD); socketFD = -1 }
        found = [:]
        computers = []
    }

    func refresh() { round() }

    private func round() {
        expire()
        probe()
        pingProfiles()
    }

    // MARK: probing

    private func openSocket() {
        let fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else { note = "Discovery unavailable (no UDP socket)."; return }
        var tv = timeval(tv_sec: 1, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        socketFD = fd
        let queue = DispatchQueue(label: "rt.discovery.rx")
        queue.async { [weak self] in self?.receiveLoop(fd) }
    }

    nonisolated private func receiveLoop(_ fd: Int32) {
        var buf = [UInt8](repeating: 0, count: 4096)
        let capacity = buf.count
        while true {
            var from = sockaddr_in()
            var len = socklen_t(MemoryLayout<sockaddr_in>.size)
            let n = withUnsafeMutablePointer(to: &from) { ptr -> Int in
                ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                    recvfrom(fd, &buf, capacity, 0, sa, &len)
                }
            }
            if n < 0 {
                if errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR { continue }
                return // socket closed
            }
            guard let text = String(bytes: buf[0..<n], encoding: .utf8), let obj = decodeJSON(text) else { continue }
            var addr = from.sin_addr
            var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            inet_ntop(AF_INET, &addr, &ipBuf, socklen_t(INET_ADDRSTRLEN))
            let ip = String(cString: ipBuf)
            let received = Date()
            Task { @MainActor [weak self] in self?.handleReply(obj, ip: ip, at: received) }
        }
    }

    private func handleReply(_ m: [String: Any], ip: String, at: Date) {
        guard let id = m["id"] as? String, let t = m["t"] as? String, t == "here" || t == "announce" else { return }
        var ping: Int?
        if let n = m["n"] as? String, let sent = probes[n] { ping = Int(at.timeIntervalSince(sent) * 1000) }
        if ping == nil { ping = found[id]?.pingMs }
        found[id] = DiscoveredComputer(id: id, name: m["name"] as? String ?? ip, os: m["os"] as? String ?? "?",
                                       version: m["version"] as? String ?? "?", ip: ip, pingMs: ping,
                                       enc: m["enc"] as? String ?? "required", tlsPort: (m["tls"] as? Int) ?? 47622,
                                       tcpPort: (m["tcp"] as? Int) ?? 47621, fingerprint: m["fp"] as? String, lastSeen: at)
        publish()
    }

    private func probe() {
        guard socketFD >= 0 else { return }
        let nonce = RTCrypto.randomHex(6)
        probes[nonce] = Date()
        probes = probes.filter { Date().timeIntervalSince($0.value) < 60 }
        let payload = Array("RKTERM1 DISCOVER \(nonce)".utf8)
        let targets = Discovery.subnetHosts()
        if targets.isEmpty {
            note = "Connect to Wi-Fi to find computers, or add one manually."
            return
        }
        note = nil
        let fd = socketFD, port = self.port
        DispatchQueue.global(qos: .utility).async {
            for host in targets {
                var addr = sockaddr_in()
                addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
                addr.sin_family = sa_family_t(AF_INET)
                addr.sin_port = port.bigEndian
                addr.sin_addr = in_addr(s_addr: host.bigEndian)
                _ = withUnsafePointer(to: &addr) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        sendto(fd, payload, payload.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                    }
                }
            }
        }
    }

    /// Host addresses (host byte order) of the local IPv4 subnets, at most 1024 per interface.
    nonisolated static func subnetHosts() -> [UInt32] {
        var result: [UInt32] = []
        var ifap: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifap) == 0, let first = ifap else { return [] }
        defer { freeifaddrs(ifap) }
        var p: UnsafeMutablePointer<ifaddrs>? = first
        while let ifa = p {
            defer { p = ifa.pointee.ifa_next }
            let flags = Int32(ifa.pointee.ifa_flags)
            guard (flags & IFF_UP) != 0, (flags & IFF_LOOPBACK) == 0,
                  let a = ifa.pointee.ifa_addr, a.pointee.sa_family == sa_family_t(AF_INET),
                  let mk = ifa.pointee.ifa_netmask else { continue }
            let name = String(cString: ifa.pointee.ifa_name)
            // Wi-Fi (en0) and wired adapters (en1+); skip cellular (pdp_ip*) and VPN tunnels (utun*)
            guard name.hasPrefix("en") else { continue }
            let ip = a.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            var mask = mk.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            if mask < 0xFFFF_FC00 { mask = 0xFFFF_FC00 }   // limit the sweep to 1024 addresses
            let net = ip & mask
            let bcast = net | ~mask
            if bcast <= net + 1 { continue }
            for h in (net + 1)..<bcast where h != ip { result.append(h) }
        }
        return result
    }

    private func expire() {
        let before = found.count
        found = found.filter { Date().timeIntervalSince($0.value.lastSeen) < 70 }
        if found.count != before { publish() }
    }

    private func publish() {
        computers = found.values.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    // MARK: pings of saved profiles (HTTPS /v1/info, public data only)

    private func pingProfiles() {
        for p in profilesToPing {
            if !p.encrypted {
                pings[p.id] = PingResult(online: false, pingMs: nil, os: nil, version: nil, serverId: nil)
                pingTCP(p)
                continue
            }
            let start = Date()
            let id = p.id
            HTTPS.getJSON(host: p.host, port: p.port, path: "/v1/info", pinnedPEM: nil, timeout: 5) { [weak self] obj, _ in
                let ms = Int(Date().timeIntervalSince(start) * 1000)
                let r = PingResult(online: obj != nil, pingMs: obj != nil ? ms : nil, os: obj?["os"] as? String,
                                   version: obj?["version"] as? String, serverId: obj?["id"] as? String)
                Task { @MainActor [weak self] in self?.pings[id] = r }
            }
        }
    }

    private func pingTCP(_ p: Profile) {
        let start = Date()
        let id = p.id
        let t = TCPTransport(host: p.host, port: p.port)
        var done = false
        t.onOpen = { t.send(["t": "info"]) }
        t.onMessage = { [weak self] m in
            guard !done else { return }
            done = true
            let r = PingResult(online: true, pingMs: Int(Date().timeIntervalSince(start) * 1000), os: m["os"] as? String,
                               version: m["version"] as? String, serverId: m["id"] as? String)
            self?.pings[id] = r
            t.close()
        }
        t.onClose = { _ in done = true }
        t.start()
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { if !done { done = true; t.close() } }
    }
}
