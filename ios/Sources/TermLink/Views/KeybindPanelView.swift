// TermLink - configurable keybind panel and settings
// SPDX-License-Identifier: GPL-3.0-or-later

import SwiftUI

struct KeybindPanelView: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @State private var editMode = false
    @State private var editing: Keybind?

    private let columns = [GridItem(.adaptive(minimum: 96), spacing: 8)]

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: columns, spacing: 8) {
                    ForEach(store.keybinds) { b in
                        Button {
                            if editMode { editing = b } else { session.run(b) }
                        } label: {
                            Text(b.label).font(.system(.callout, design: .monospaced)).lineLimit(1)
                                .frame(maxWidth: .infinity, minHeight: 40)
                                .background(store.theme.swiftPanel, in: RoundedRectangle(cornerRadius: 6))
                                .overlay(RoundedRectangle(cornerRadius: 6).stroke(editMode ? store.theme.swiftWarn : store.theme.swiftDim))
                        }
                        .foregroundStyle(store.theme.swiftUI)
                    }
                    if editMode {
                        Button {
                            let b = Keybind.combo("New key", "a", ["ctrl"])
                            store.keybinds.append(b)
                            editing = b
                        } label: {
                            Label("Add", systemImage: "plus").frame(maxWidth: .infinity, minHeight: 40)
                        }
                    }
                }
                .padding()
            }
            .background(store.theme.swiftBG)
            .navigationTitle(editMode ? "Edit keybinds" : "Keybinds")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .primaryAction) { Button(editMode ? "Done" : "Edit") { editMode.toggle() } }
                if editMode {
                    ToolbarItem(placement: .bottomBar) {
                        Button("Reset to defaults", role: .destructive) { store.keybinds = Keybind.defaults }
                    }
                }
            }
            .sheet(item: $editing) { b in KeybindEditor(original: b) }
        }
    }
}

struct KeybindEditor: View {
    @EnvironmentObject var store: Store
    @Environment(\.dismiss) private var dismiss
    let original: Keybind
    @State private var draft: Keybind
    @State private var enter = false

    init(original: Keybind) {
        self.original = original
        var d = original
        let hasEnter = d.text.hasSuffix("\r")
        if hasEnter { d.text.removeLast() }
        _draft = State(initialValue: d)
        _enter = State(initialValue: hasEnter)
    }

    private func modBinding(_ m: String) -> Binding<Bool> {
        Binding(get: { draft.mods.contains(m) },
                set: { on in draft.mods.removeAll { $0 == m }; if on { draft.mods.append(m) } })
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Label", text: $draft.label)
                Picker("Type", selection: $draft.kind) {
                    Text("Key combination").tag(Keybind.Kind.key)
                    Text("Text").tag(Keybind.Kind.text)
                    Text("Sticky modifier").tag(Keybind.Kind.sticky)
                }
                switch draft.kind {
                case .key:
                    Picker("Key", selection: $draft.key) { ForEach(Keybind.keyNames, id: \.self) { Text($0).tag($0) } }
                    Toggle("Ctrl", isOn: modBinding("ctrl"))
                    Toggle("Alt", isOn: modBinding("alt"))
                    Toggle("Shift", isOn: modBinding("shift"))
                case .text:
                    TextField("Text to type", text: $draft.text).textInputAutocapitalization(.never).autocorrectionDisabled()
                    Toggle("Press Enter after", isOn: $enter)
                case .sticky:
                    Picker("Modifier for the next key", selection: $draft.sticky) {
                        Text("Ctrl").tag("ctrl")
                        Text("Alt").tag("alt")
                    }
                }
                Section {
                    Button("Move earlier") { move(-1) }
                    Button("Move later") { move(1) }
                    Button("Delete keybind", role: .destructive) {
                        store.keybinds.removeAll { $0.id == original.id }
                        dismiss()
                    }
                }
            }
            .navigationTitle("Edit keybind")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save") { save(); dismiss() } }
            }
        }
    }

    private func save() {
        var b = draft
        if b.kind == .text && enter { b.text += "\r" }
        if let i = store.keybinds.firstIndex(where: { $0.id == original.id }) { store.keybinds[i] = b }
    }

    private func move(_ d: Int) {
        guard let i = store.keybinds.firstIndex(where: { $0.id == original.id }) else { return }
        let j = i + d
        guard j >= 0, j < store.keybinds.count else { return }
        store.keybinds.swapAt(i, j)
    }
}

struct SettingsView: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @State private var confirmForget = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Appearance") {
                    Picker("Theme", selection: $store.settings.theme) {
                        ForEach(Theme.all, id: \.name) { Text($0.title).tag($0.name) }
                    }
                    Stepper("Font size: \(Int(store.settings.fontSize))", value: $store.settings.fontSize, in: 8...28, step: 1)
                    Picker("Terminal size", selection: $store.settings.termSize) {
                        ForEach(["auto", "80x24", "100x30", "120x36", "132x43"], id: \.self) { Text($0).tag($0) }
                    }
                    Toggle("Bold as bright colours", isOn: $store.settings.boldBright)
                    Toggle("Key bar above the keyboard", isOn: $store.settings.keyBar)
                }
                Section {
                    Picker("Scrollback lines", selection: $store.settings.scrollback) {
                        ForEach([500, 1000, 2000, 5000, 10000], id: \.self) { Text("\($0)").tag($0) }
                    }
                } footer: { Text("Kept on the computer, capped by sessions.scrollback_lines there. Applies to new tabs.") }
                Section("Network") {
                    Toggle("Find computers automatically", isOn: $store.settings.discovery)
                }
                Section {
                    Button("Reset keybinds") { store.keybinds = Keybind.defaults }
                    Button("Forget all certificates and pairings", role: .destructive) { confirmForget = true }
                }
                Section("About") {
                    Text("TermLink 0.1.0 — free software under the GNU GPL v3 or later.")
                    Text("Hardware keyboards: Ctrl, Option (Alt), arrows, Esc, Tab, Home/End, PgUp/PgDn and F1–F12 go to the terminal.")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .alert("Forget all certificates and pairings?", isPresented: $confirmForget) {
                Button("Forget", role: .destructive) { store.forgetAll(); session.notify("All certificates and pairings forgotten") }
                Button("Cancel", role: .cancel) {}
            }
        }
    }
}
