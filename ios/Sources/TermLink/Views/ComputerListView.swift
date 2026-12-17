// TermLink - computer selection, confirmation and profiles
// SPDX-License-Identifier: GPL-3.0-or-later

import SwiftUI

/// Hosts outside private address ranges are remote: the first encrypted contact is
/// verified with the pairing password (same rule as the Roku app).
func isRemoteHost(_ h: String) -> Bool {
    let host = h.lowercased()
    if host.hasSuffix(".local") || host == "localhost" { return false }
    let parts = host.split(separator: ".").compactMap { Int($0) }
    if parts.count == 4 {
        let a = parts[0], b = parts[1]
        if a == 10 || a == 127 { return false }
        if a == 192 && b == 168 { return false }
        if a == 172 && (16...31).contains(b) { return false }
        if a == 169 && b == 254 { return false }
        if a == 100 && (64...127).contains(b) { return false }
        return true
    }
    if !host.contains(".") && !host.contains(":") { return false }
    if host.hasPrefix("fd") || host.hasPrefix("fe80") { return false }
    return true
}

/// Accepts "host", "host:port", "rt://host:port", "https://host:port/", "[v6]:port".
func parseHostPort(_ text: String, defaultPort: Int) -> (host: String, port: Int) {
    var t = text.trimmingCharacters(in: .whitespaces)
    if let r = t.range(of: "://") { t = String(t[r.upperBound...]) }
    if let s = t.firstIndex(of: "/") { t = String(t[..<s]) }
    if t.hasPrefix("["), let e = t.firstIndex(of: "]") {
        let host = String(t[t.index(after: t.startIndex)..<e])
        let rest = t[t.index(after: e)...]
        if rest.hasPrefix(":"), let p = Int(rest.dropFirst()) { return (host, p) }
        return (host, defaultPort)
    }
    let parts = t.split(separator: ":")
    if parts.count == 2, let p = Int(parts[1]) { return (String(parts[0]), p) }
    return (t, defaultPort)
}

enum ListItem: Identifiable {
    case discovered(DiscoveredComputer, saved: SavedComputer?)
    case saved(SavedComputer)
    var id: String {
        switch self {
        case .discovered(let d, _): return "d:" + d.id
        case .saved(let s): return "s:" + s.id.uuidString
        }
    }
}

struct ComputerListView: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var discovery: Discovery
    @State private var selected: ListItem?
    @State private var editing: EditorRequest?
    @State private var showSettings = false

    private var items: [ListItem] {
        var out: [ListItem] = []
        var shown = Set<UUID>()
        for d in discovery.computers {
            let saved = store.computers.first { $0.serverId == d.id }
            if let saved { shown.insert(saved.id) }
            out.append(.discovered(d, saved: saved))
        }
        for c in store.computers where !shown.contains(c.id) { out.append(.saved(c)) }
        return out
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if items.isEmpty {
                        Text("No computers found yet. Start the Roku Terminal host server on your computer, or add one with +.")
                            .font(.system(.callout, design: .monospaced)).foregroundStyle(store.theme.swiftDim)
                    }
                    ForEach(items) { item in
                        Button { selected = item } label: { ComputerRow(item: item) }
                            .listRowBackground(store.theme.swiftPanel)
                    }
                } footer: {
                    Text(discovery.note ?? "Computers on your Wi-Fi appear automatically (refreshed every 30 s).")
                        .font(.system(.caption, design: .monospaced))
                }
            }
            .scrollContentBackground(.hidden)
            .background(store.theme.swiftBG)
            .navigationTitle("ROKU TERMINAL")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { discovery.refresh() } label: { Image(systemName: "arrow.clockwise") }
                        .accessibilityLabel("Refresh")
                    Button { editing = EditorRequest(computerId: nil, profileId: nil, discovered: nil) } label: { Image(systemName: "plus") }
                        .accessibilityLabel("Add computer")
                    Button { showSettings = true } label: { Image(systemName: "gearshape") }
                        .accessibilityLabel("Settings")
                }
            }
            .sheet(item: $selected) { item in
                ComputerDetailView(item: item, edit: { req in selected = nil; editing = req })
            }
            .sheet(item: $editing) { req in ProfileEditorView(request: req) }
            .sheet(isPresented: $showSettings) { SettingsView() }
        }
    }
}

struct ComputerRow: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var discovery: Discovery
    let item: ListItem

    var body: some View {
        let th = store.theme
        VStack(alignment: .leading, spacing: 3) {
            switch item {
            case .discovered(let d, let saved):
                Text(saved?.name ?? d.name).font(.system(.headline, design: .monospaced)).foregroundStyle(th.swiftUI)
                if let saved, saved.name != d.name { line("found as \(d.name)") }
                line("\(d.ip)  ·  \(d.os)")
                line("ping \(d.pingMs.map { "\($0) ms" } ?? "--")  ·  server \(d.version)")
                line(securityText(serverId: d.id, enc: d.enc, local: true) + "  ·  last: \(lastUsed(d.id))")
            case .saved(let c):
                let p0 = c.profiles.first
                let ping = p0.flatMap { discovery.pings[$0.id] }
                Text(c.name).font(.system(.headline, design: .monospaced)).foregroundStyle(th.swiftUI)
                line("\(p0.map { "\($0.host):\($0.port)" } ?? "")  ·  \(ping?.os ?? "?")")
                line("ping \(ping.map { $0.online ? "\($0.pingMs ?? 0) ms" : "offline" } ?? "--")  ·  server \(ping?.version ?? "?")  ·  \(c.profiles.count) profile(s)")
                line(securityText(serverId: c.serverId, enc: p0?.encrypted == false ? "disabled" : "required",
                                  local: !isRemoteHost(p0?.host ?? "")) + "  ·  last: \(lastUsed(c.serverId))")
            }
        }
        .padding(.vertical, 4)
    }

    private func line(_ s: String) -> some View {
        Text(s).font(.system(.caption, design: .monospaced)).foregroundStyle(store.theme.swiftDim)
    }

    private func lastUsed(_ id: String?) -> String {
        guard let id, let d = store.lastUsed[id] else { return "Not Used" }
        return d.formatted(date: .abbreviated, time: .shortened)
    }

    private func securityText(serverId: String?, enc: String, local: Bool) -> String {
        var s = store.token(for: serverId) != nil ? "Paired" : (local ? "Local, open" : "Needs password")
        if enc == "disabled" { s += ", NO ENCRYPTION" } else if store.pin(for: serverId) != nil { s += ", TLS pinned" } else { s += ", TLS" }
        return s
    }
}

// MARK: - Confirmation screen

struct ComputerDetailView: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @EnvironmentObject var discovery: Discovery
    @Environment(\.dismiss) private var dismiss
    let item: ListItem
    let edit: (EditorRequest) -> Void

    private var saved: SavedComputer? {
        switch item {
        case .discovered(_, let s): return s.flatMap { s in store.computers.first { $0.id == s.id } }
        case .saved(let s): return store.computers.first { $0.id == s.id }
        }
    }

    private var serverId: String? {
        switch item {
        case .discovered(let d, _): return d.id
        case .saved(let s): return s.serverId
        }
    }

    var body: some View {
        NavigationStack {
            List {
                Section("Connect to this computer?") {
                    if case .discovered(let d, _) = item {
                        Button {
                            dismiss()
                            session.connect(ConnectTarget(host: d.ip, tlsPort: d.tlsPort, tcpPort: d.tcpPort,
                                                          encrypted: d.enc != "disabled", serverId: d.id,
                                                          expectFingerprint: d.fingerprint, remote: false,
                                                          label: saved?.name ?? d.name, savedId: saved?.id))
                        } label: {
                            Label("Local network – \(d.ip)\(d.enc == "disabled" ? " (NOT encrypted)" : "")", systemImage: "wifi")
                        }
                        Text("\(d.os) · server \(d.version) · ping \(d.pingMs.map { "\($0) ms" } ?? "--")")
                            .font(.caption.monospaced())
                    }
                    if let c = saved {
                        ForEach(c.profiles) { p in
                            Button {
                                dismiss()
                                session.connect(ConnectTarget(host: p.host, tlsPort: p.port, tcpPort: p.port, encrypted: p.encrypted,
                                                              serverId: c.serverId, remote: isRemoteHost(p.host), label: c.name, savedId: c.id))
                            } label: {
                                let ping = discovery.pings[p.id]
                                Label("\(p.label) – \(p.host):\(p.port)\(p.encrypted ? "" : " (NOT encrypted)")"
                                      + (ping.map { $0.online ? " · \($0.pingMs ?? 0) ms" : " · offline" } ?? ""),
                                      systemImage: p.encrypted ? "lock" : "lock.open")
                            }
                        }
                    }
                }
                Section {
                    if let c = saved {
                        Button("Add another connection profile") { edit(EditorRequest(computerId: c.id, profileId: nil, discovered: nil)) }
                        ForEach(c.profiles) { p in
                            Button("Edit profile '\(p.label)'") { edit(EditorRequest(computerId: c.id, profileId: p.id, discovered: nil)) }
                        }
                        Button("Delete saved computer", role: .destructive) {
                            store.computers.removeAll { $0.id == c.id }
                            dismiss()
                        }
                    } else if case .discovered(let d, _) = item {
                        Button("Save this computer") { edit(EditorRequest(computerId: nil, profileId: nil, discovered: d)) }
                    }
                    if let id = serverId, store.pin(for: id) != nil || store.token(for: id) != nil {
                        Button("Forget certificate and pairing", role: .destructive) {
                            store.forget(serverId: id)
                            session.notify("Certificate and pairing forgotten")
                            dismiss()
                        }
                    }
                } footer: {
                    Text("Last connected: " + (serverId.flatMap { store.lastUsed[$0] }?.formatted() ?? "Not Used"))
                }
            }
            .navigationTitle(saved?.name ?? {
                if case .discovered(let d, _) = item { return d.name }
                return ""
            }())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        }
    }
}

// MARK: - Profile editor

struct EditorRequest: Identifiable {
    let id = UUID()
    let computerId: UUID?
    let profileId: UUID?
    let discovered: DiscoveredComputer?
}

struct ProfileEditorView: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    let request: EditorRequest

    @State private var name = ""
    @State private var label = "Home network"
    @State private var address = ""
    @State private var port = "47622"
    @State private var encrypted = true
    @State private var target: UUID?   // nil = new computer
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Computer") {
                    TextField("Computer name", text: $name)
                    if request.profileId == nil {
                        Picker("Save to", selection: $target) {
                            Text("New computer").tag(UUID?.none)
                            ForEach(store.computers) { c in Text(c.name).tag(UUID?.some(c.id)) }
                        }
                    }
                }
                Section {
                    TextField("Profile name (e.g. Home, Internet, VPN)", text: $label)
                    TextField("IP address, host name or URL", text: $address)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    TextField("Port", text: $port).keyboardType(.numberPad)
                    Toggle("Encrypted (recommended)", isOn: $encrypted)
                        .onChange(of: encrypted) { _, on in
                            if on && port == "47621" { port = "47622" }
                            if !on && port == "47622" { port = "47621" }
                        }
                } header: { Text("Connection profile") } footer: {
                    Text(encrypted ? "Encrypted port is 47622 by default." :
                            "Unencrypted connections can be read by anyone on the network. Port 47621 by default.")
                }
                Section {
                    Button("Save") { save(connect: false) }
                    Button("Save and connect") { save(connect: true) }
                }
            }
            .navigationTitle("Connection profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .onAppear(perform: load)
        }
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        target = request.computerId
        if let d = request.discovered {
            name = d.name; address = d.ip; port = String(d.tlsPort); label = "Local network"
        }
        if let cid = request.computerId, let c = store.computers.first(where: { $0.id == cid }) {
            name = c.name
            label = "Profile \(c.profiles.count + 1)"
            if let pid = request.profileId, let p = c.profiles.first(where: { $0.id == pid }) {
                label = p.label; address = p.host; port = String(p.port); encrypted = p.encrypted
            }
        }
    }

    private func save(connect: Bool) {
        guard !address.trimmingCharacters(in: .whitespaces).isEmpty else { session.notify("Enter an address first"); return }
        let hp = parseHostPort(address, defaultPort: Int(port) ?? (encrypted ? 47622 : 47621))
        let profile = Profile(id: request.profileId ?? UUID(), label: label.isEmpty ? "Profile" : label,
                              host: hp.host, port: hp.port, encrypted: encrypted)
        let finalName = name.isEmpty ? hp.host : name
        var computer: SavedComputer
        if let cid = target, let i = store.computers.firstIndex(where: { $0.id == cid }) {
            store.computers[i].name = finalName
            if let j = store.computers[i].profiles.firstIndex(where: { $0.id == profile.id }) {
                store.computers[i].profiles[j] = profile
            } else {
                store.computers[i].profiles.append(profile)
            }
            computer = store.computers[i]
        } else {
            computer = SavedComputer(name: finalName, serverId: request.discovered?.id, profiles: [profile])
            store.computers.append(computer)
        }
        dismiss()
        if connect {
            session.connect(ConnectTarget(host: profile.host, tlsPort: profile.port, tcpPort: profile.port, encrypted: profile.encrypted,
                                          serverId: computer.serverId, remote: isRemoteHost(profile.host),
                                          label: computer.name, savedId: computer.id))
        }
    }
}
