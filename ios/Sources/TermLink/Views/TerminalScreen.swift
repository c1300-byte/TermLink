// TermLink - terminal screen: tabs, split view, menu, disconnect handling
// SPDX-License-Identifier: GPL-3.0-or-later

import SwiftUI

struct TerminalScreen: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var showKeys = false
    @State private var showSettings = false
    @State private var showShells = false
    @State private var renaming: TermTab?
    @State private var renameText = ""
    @State private var confirmDisconnect = false

    private var lostReason: String? {
        if case .lost(let r) = session.state { return r }
        return nil
    }

    var body: some View {
        let th = store.theme
        VStack(spacing: 0) {
            tabBar
            HStack(spacing: 4) {
                pane(0)
                if session.split { pane(1) }
            }
            .padding(4)
            statusBar
        }
        .background(th.swiftBG.ignoresSafeArea())
        .overlay { if let r = lostReason { LostOverlay(reason: r) } }
        .overlay {
            if session.state == .closing {
                ConnectingOverlay(message: "Closing terminals on the computer…\nPrograms are given time to exit.") {}
            }
        }
        .sheet(isPresented: $showKeys) { KeybindPanelView().presentationDetents([.medium, .large]) }
        .sheet(isPresented: $showSettings) { SettingsView() }
        .confirmationDialog("New tab with shell", isPresented: $showShells) {
            ForEach(session.shells) { s in Button(s.name) { session.openTab(shell: s.id) } }
        }
        .sheet(isPresented: Binding(get: { session.otherSessions != nil }, set: { if !$0 { session.otherSessions = nil } })) {
            WatchListView()
        }
        .alert("Rename tab", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Name (empty = automatic)", text: $renameText)
            Button("OK") { if let t = renaming { session.rename(t, to: renameText) }; renaming = nil }
            Button("Cancel", role: .cancel) { renaming = nil }
        }
        .alert("Disconnect?", isPresented: $confirmDisconnect) {
            Button("Disconnect", role: .destructive) { session.disconnect() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Programs in your terminals get a hang-up signal and time to exit, then the tabs close.")
        }
    }

    private func pane(_ p: Int) -> some View {
        ZStack(alignment: .bottom) {
            TerminalPane(session: session, store: store, pane: p, showKeys: { showKeys = true })
            if let t = session.tab(inPane: p) {
                PaneOverlay(tab: t)
            } else {
                Text("No terminal. Use + to open one.").font(.system(.callout, design: .monospaced))
                    .foregroundStyle(store.theme.swiftDim).frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }

    private var tabBar: some View {
        let th = store.theme
        return HStack(spacing: 6) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 4) {
                    ForEach(Array(session.tabs.enumerated()), id: \.element.id) { i, t in
                        TabChip(index: i, tab: t, active: session.paneTab[session.activePane] == i,
                                other: session.split && session.paneTab[1 - session.activePane] == i)
                            .onTapGesture { session.show(tabIndex: i, inPane: session.activePane) }
                    }
                }
            }
            Button { session.openTab() } label: { Image(systemName: "plus") }
                .disabled(session.permission == "readonly").accessibilityLabel("New tab")
            Button { showKeys = true } label: { Image(systemName: "keyboard") }.accessibilityLabel("Keybinds")
            menu
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(th.swiftPanel)
        .foregroundStyle(th.swiftUI)
    }

    private var menu: some View {
        Menu {
            Button("New tab", systemImage: "plus") { session.openTab() }.disabled(session.permission == "readonly")
            Button("New tab with shell…", systemImage: "terminal") { showShells = true }.disabled(session.permission == "readonly")
            Button("Watch an existing terminal…", systemImage: "eye") { session.requestSessions() }
            if let t = session.activeTab {
                Button("Rename tab", systemImage: "pencil") { renameText = t.custom ? t.name : ""; renaming = t }
                Button("Close tab", systemImage: "xmark") { session.closeActiveTab() }
                Button("Use this shell by default", systemImage: "star") { session.useAsDefaultShell(t) }
            }
            if session.tabs.count > 1 {
                Button("Next tab", systemImage: "chevron.right") { session.cycleTab(1) }
                Button("Previous tab", systemImage: "chevron.left") { session.cycleTab(-1) }
            }
            Toggle(isOn: Binding(get: { session.split }, set: { session.setSplit($0) })) {
                Label("Split screen", systemImage: "rectangle.split.2x1")
            }
            if session.split {
                Button("Switch active pane", systemImage: "arrow.left.arrow.right") { session.activePane = 1 - session.activePane }
            }
            Button("Back to live output", systemImage: "arrow.down.to.line") { session.scrollToLive() }
            if session.clipboard != nil {
                Button("Paste computer clipboard", systemImage: "doc.on.clipboard") { session.sendText(session.clipboard ?? "", paste: true) }
            }
            Button("Settings", systemImage: "gearshape") { showSettings = true }
            Button("Dismiss notifications", systemImage: "bell.slash") { session.toasts.removeAll() }
            Button("Disconnect", systemImage: "power", role: .destructive) { confirmDisconnect = true }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityLabel("Menu")
    }

    private var statusBar: some View {
        let th = store.theme
        let online = session.isConnected
        let t = session.activeTab
        return HStack {
            Text(online ? "ONLINE" : "DISCONNECTED").foregroundStyle(online ? th.swiftUI : th.swiftWarn)
            Text(session.serverName)
            Text(session.transportName == "tcp" ? "UNENCRYPTED" : "ENCRYPTED")
                .foregroundStyle(session.transportName == "tcp" ? th.swiftWarn : th.swiftUI)
            if let b = t?.buffer { Text("\(b.cols)x\(b.rows)") }
            if !session.sticky.isEmpty { Text("[" + session.sticky.joined(separator: "+").uppercased() + "]") }
            Spacer()
            if session.split { Text(session.activePane == 0 ? "LEFT active" : "RIGHT active") }
        }
        .font(.system(.caption2, design: .monospaced))
        .foregroundStyle(th.swiftDim)
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .background(th.swiftPanel)
    }
}

struct TabChip: View {
    @EnvironmentObject var store: Store
    let index: Int
    @ObservedObject var tab: TermTab
    let active: Bool
    let other: Bool

    var body: some View {
        let th = store.theme
        Text("\(index + 1):\(String(tab.label.prefix(18)))")
            .font(.system(.caption, design: .monospaced))
            .padding(.horizontal, 8).padding(.vertical, 4)
            .background(active ? th.swiftUI : th.swiftPanel, in: RoundedRectangle(cornerRadius: 4))
            .foregroundStyle(active ? th.swiftBG : (other ? th.swiftUI : th.swiftDim))
            .overlay(RoundedRectangle(cornerRadius: 4).stroke(other ? th.swiftUI : .clear))
    }
}

/// Exit / closing / scrollback messages drawn over a pane.
struct PaneOverlay: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @ObservedObject var tab: TermTab

    var body: some View {
        if let r = tab.exitReason {
            banner("[\(r)]  Tap to close this tab") { if let i = session.tabs.firstIndex(where: { $0 === tab }) {
                session.show(tabIndex: i, inPane: session.activePane); session.closeActiveTab() } }
        } else if tab.closing {
            banner("Closing… programs are given time to exit") {}
        } else if tab.watch {
            banner("Watching (read-only)") {}
        }
    }

    private func banner(_ s: String, action: @escaping () -> Void) -> some View {
        Text(s).font(.system(.caption, design: .monospaced)).foregroundStyle(store.theme.swiftUI)
            .padding(8).frame(maxWidth: .infinity).background(store.theme.swiftPanel)
            .onTapGesture(perform: action)
    }
}

/// Unexpected disconnection: input stops, screen stays, explanation, manual Reconnect.
struct LostOverlay: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    let reason: String

    var body: some View {
        ZStack {
            Color.black.opacity(0.55).ignoresSafeArea()
            VStack(alignment: .leading, spacing: 12) {
                Text("Connection lost").font(.system(.title3, design: .monospaced).bold()).foregroundStyle(store.theme.swiftWarn)
                Text(reason).font(.system(.body, design: .monospaced))
                Text("Your terminals on the computer were closed; programs received a hang-up signal. Nothing reconnects automatically.")
                    .font(.system(.footnote, design: .monospaced)).foregroundStyle(store.theme.swiftDim)
                HStack {
                    Button("Reconnect") { session.reconnect() }.buttonStyle(.borderedProminent)
                    Button("Computer list") { session.cancelConnect() }.buttonStyle(.bordered)
                }
            }
            .foregroundStyle(store.theme.swiftUI)
            .padding(20)
            .frame(maxWidth: 520)
            .background(store.theme.swiftPanel, in: RoundedRectangle(cornerRadius: 12))
            .padding(24)
        }
    }
}

struct WatchListView: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                let list = session.otherSessions ?? []
                if list.isEmpty { Text("There are no other terminals open on this computer.") }
                ForEach(Array(list.enumerated()), id: \.offset) { _, s in
                    Button {
                        if let sid = s["s"] as? Int { session.watch(sid: sid) }
                        session.otherSessions = nil
                    } label: {
                        VStack(alignment: .leading) {
                            Text("#\(s["s"] as? Int ?? 0) \(s["shell"] as? String ?? "") \(s["title"] as? String ?? "")")
                            Text("opened by \(s["owner"] as? String ?? "?")").font(.caption)
                        }
                    }
                }
            }
            .navigationTitle("Watch a terminal (read-only)")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { session.otherSessions = nil } } }
        }
    }
}
