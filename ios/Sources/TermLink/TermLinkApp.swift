// TermLink - app entry point
// SPDX-License-Identifier: GPL-3.0-or-later

import SwiftUI

@main
struct TermLinkApp: App {
    @StateObject private var store: Store
    @StateObject private var session: Session
    @StateObject private var discovery = Discovery()

    init() {
        let s = Store()
        _store = StateObject(wrappedValue: s)
        _session = StateObject(wrappedValue: Session(store: s))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(store)
                .environmentObject(session)
                .environmentObject(discovery)
                .preferredColorScheme(.dark)
        }
    }
}

struct RootView: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @EnvironmentObject var discovery: Discovery
    @State private var password = ""

    private var inTerminal: Bool {
        switch session.state {
        case .ready, .closing, .lost: return true
        default: return false
        }
    }

    private var needPassword: Binding<Bool> {
        Binding(get: { if case .needPassword = session.state { return true } else { return false } },
                set: { if !$0, case .needPassword = session.state { session.cancelConnect() } })
    }

    var body: some View {
        ZStack(alignment: .topTrailing) {
            if inTerminal {
                TerminalScreen()
            } else {
                ComputerListView()
            }
            if case .connecting(let msg) = session.state {
                ConnectingOverlay(message: msg) { session.cancelConnect() }
            }
            ToastStack()
        }
        .tint(store.theme.swiftUI)
        .alert("Pairing password", isPresented: needPassword) {
            TextField("ABCD-EFGH-JKMN-PQRS", text: $password)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
            Button("Pair") { let pw = password; password = ""; session.submitPassword(pw) }
            Button("Cancel", role: .cancel) { password = ""; session.cancelConnect() }
        } message: {
            if case .needPassword(let msg) = session.state { Text(msg) }
        }
        .onAppear {
            discovery.profilesToPing = store.computers.flatMap(\.profiles)
            if store.settings.discovery { discovery.start() }
        }
        .onChange(of: store.computers) { _, new in discovery.profilesToPing = new.flatMap(\.profiles) }
        .onChange(of: store.settings.discovery) { _, on in if on { discovery.start() } else { discovery.stop() } }
    }
}

struct ConnectingOverlay: View {
    @EnvironmentObject var store: Store
    let message: String
    let cancel: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.6).ignoresSafeArea()
            VStack(spacing: 16) {
                ProgressView().tint(store.theme.swiftUI)
                Text(message).font(.system(.body, design: .monospaced)).foregroundStyle(store.theme.swiftUI)
                    .multilineTextAlignment(.center)
                Button("Cancel", action: cancel).buttonStyle(.bordered)
            }
            .padding(24)
            .background(store.theme.swiftPanel, in: RoundedRectangle(cornerRadius: 12))
            .padding(32)
        }
    }
}

/// Notifications: ordinary 10 s, important 30 s; tap to dismiss.
struct ToastStack: View {
    @EnvironmentObject var session: Session
    @EnvironmentObject var store: Store

    var body: some View {
        VStack(alignment: .trailing, spacing: 6) {
            ForEach(session.toasts) { t in
                HStack(alignment: .top, spacing: 8) {
                    Rectangle().fill(t.important ? store.theme.swiftWarn : store.theme.swiftUI).frame(width: 4)
                    Text(t.text).font(.system(.footnote, design: .monospaced))
                        .foregroundStyle(t.important ? store.theme.swiftWarn : store.theme.swiftUI)
                    Spacer(minLength: 0)
                    Image(systemName: "xmark").font(.caption).foregroundStyle(store.theme.swiftDim)
                }
                .padding(10)
                .frame(maxWidth: 420)
                .background(store.theme.swiftPanel, in: RoundedRectangle(cornerRadius: 8))
                .onTapGesture { session.dismiss(t) }
                .accessibilityAddTraits(.isButton)
                .accessibilityHint("Dismiss")
            }
        }
        .padding(.top, 48)
        .padding(.horizontal, 10)
        .animation(nil, value: session.toasts)
    }
}
