// TermLink - saved computers, settings, keybinds, Keychain secrets
// SPDX-License-Identifier: GPL-3.0-or-later

import Foundation
import Security
import SwiftUI
import UIKit

// MARK: - Keychain (pinned certificates, pairing tokens, device id)

enum Keychain {
    private static let service = "org.termlink.app"

    static func get(_ account: String) -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecAttrAccount as String: account,
                                kSecReturnData as String: true,
                                kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return nil }
        return String(data: d, encoding: .utf8)
    }

    static func set(_ account: String, _ value: String?) {
        let base: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                   kSecAttrService as String: service,
                                   kSecAttrAccount as String: account]
        SecItemDelete(base as CFDictionary)
        guard let value else { return }
        var add = base
        add[kSecValueData as String] = Data(value.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }
}

// MARK: - Models

struct Profile: Codable, Identifiable, Hashable {
    var id = UUID()
    var label: String
    var host: String
    var port: Int
    var encrypted: Bool
}

struct SavedComputer: Codable, Identifiable, Hashable {
    var id = UUID()
    var name: String
    var serverId: String?
    var profiles: [Profile]
}

struct Keybind: Codable, Identifiable, Hashable {
    enum Kind: String, Codable, CaseIterable { case key, text, sticky }
    var id = UUID()
    var label: String
    var kind: Kind
    var key: String = "c"
    var mods: [String] = []
    var text: String = ""
    var sticky: String = "ctrl"

    static func combo(_ label: String, _ key: String, _ mods: [String] = []) -> Keybind {
        Keybind(label: label, kind: .key, key: key, mods: mods)
    }

    static var defaults: [Keybind] {
        [combo("Ctrl+C", "c", ["ctrl"]), combo("Ctrl+D", "d", ["ctrl"]), combo("Ctrl+Z", "z", ["ctrl"]),
         combo("Ctrl+L", "l", ["ctrl"]), combo("Tab", "Tab"), combo("Esc", "Escape"),
         Keybind(label: "Alt (next)", kind: .sticky, sticky: "alt"),
         Keybind(label: "Ctrl (next)", kind: .sticky, sticky: "ctrl"),
         combo("Up", "Up"), combo("Down", "Down"), combo("Left", "Left"), combo("Right", "Right"),
         combo("PgUp", "PageUp"), combo("PgDn", "PageDown"), combo("Home", "Home"), combo("End", "End"),
         combo("Ctrl+A", "a", ["ctrl"]), combo("Ctrl+E", "e", ["ctrl"]), combo("Ctrl+R", "r", ["ctrl"]),
         combo("Ctrl+O", "o", ["ctrl"]), combo("Ctrl+X", "x", ["ctrl"]), combo("Ctrl+W", "w", ["ctrl"]),
         combo("F1", "F1"), combo("F2", "F2"), combo("F5", "F5"), combo("F10", "F10"),
         combo("Shift+Tab", "Tab", ["shift"]), combo("Enter", "Enter"),
         Keybind(label: ":wq", kind: .text, text: ":wq\r"), Keybind(label: "ls -la", kind: .text, text: "ls -la\r")]
    }

    static let keyNames: [String] = {
        var n = (UInt8(ascii: "a")...UInt8(ascii: "z")).map { String(UnicodeScalar($0)) }
        n += (0...9).map(String.init)
        n += ["Enter", "Tab", "Escape", "Backspace", "Delete", "Insert", "Home", "End", "PageUp", "PageDown",
              "Up", "Down", "Left", "Right", "Space"] + (1...12).map { "F\($0)" }
        n += ["[", "]", "\\", "/", "-", "=", ";", "'", ",", ".", "`", "@", "^", "_", "?"]
        return n
    }()
}

struct AppSettings: Codable, Equatable {
    var fontSize: Double = 14
    var theme: String = "phosphor"
    var termSize: String = "auto"     // auto, 80x24, 100x30, 120x36, 132x43
    var scrollback: Int = 2000
    var boldBright: Bool = true
    var discovery: Bool = true
    var keyBar: Bool = true
}

// MARK: - Store

@MainActor
final class Store: ObservableObject {
    @Published var computers: [SavedComputer] = [] { didSet { save("computers", computers) } }
    @Published var settings = AppSettings() { didSet { save("settings", settings) } }
    @Published var keybinds: [Keybind] = Keybind.defaults { didSet { save("keybinds", keybinds) } }
    @Published var lastUsed: [String: Date] = [:] { didSet { save("lastUsed", lastUsed) } }

    let deviceId: String

    init() {
        if let id = Keychain.get("deviceId") {
            deviceId = id
        } else {
            let id = UUID().uuidString.lowercased()
            Keychain.set("deviceId", id)
            deviceId = id
        }
        computers = load("computers") ?? []
        settings = load("settings") ?? AppSettings()
        keybinds = load("keybinds") ?? Keybind.defaults
        lastUsed = load("lastUsed") ?? [:]
    }

    private func save<T: Encodable>(_ key: String, _ value: T) {
        if let d = try? JSONEncoder().encode(value) { UserDefaults.standard.set(d, forKey: key) }
    }

    private func load<T: Decodable>(_ key: String) -> T? {
        guard let d = UserDefaults.standard.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(T.self, from: d)
    }

    // Secrets live in the Keychain, keyed by the server's id.
    func pin(for serverId: String?) -> String? { serverId.flatMap { Keychain.get("pin:" + $0) } }
    func setPin(_ pem: String?, for serverId: String) { Keychain.set("pin:" + serverId, pem) }
    func token(for serverId: String?) -> String? { serverId.flatMap { Keychain.get("token:" + $0) } }
    func setToken(_ t: String?, for serverId: String) { Keychain.set("token:" + serverId, t) }

    func forget(serverId: String) {
        setPin(nil, for: serverId)
        setToken(nil, for: serverId)
    }

    func forgetAll() {
        var ids = Set(computers.compactMap(\.serverId))
        ids.formUnion(lastUsed.keys)
        for id in ids { forget(serverId: id) }
    }

    var theme: Theme { Theme.named(settings.theme) }
}

// MARK: - Themes and colours

struct Theme {
    let name: String
    let title: String
    let bg: UIColor, fg: UIColor, cursor: UIColor, ui: UIColor, dim: UIColor, panel: UIColor, warn: UIColor
    let palette16: [UInt32]

    static let all: [Theme] = [phosphor, amber, paper, classic, contrast]
    static func named(_ n: String) -> Theme { all.first { $0.name == n } ?? phosphor }

    static let xterm: [UInt32] = [0x000000, 0xCD3131, 0x0DBC79, 0xE5E510, 0x2472C8, 0xBC3FBC, 0x11A8CD, 0xE5E5E5,
                                  0x666666, 0xF14C4C, 0x23D18B, 0xF5F543, 0x3B8EEA, 0xD670D6, 0x29B8DB, 0xFFFFFF]
    static let vga: [UInt32] = [0x000000, 0xAA0000, 0x00AA00, 0xAA5500, 0x0000AA, 0xAA00AA, 0x00AAAA, 0xAAAAAA,
                                0x555555, 0xFF5555, 0x55FF55, 0xFFFF55, 0x5555FF, 0xFF55FF, 0x55FFFF, 0xFFFFFF]

    static let phosphor = Theme(name: "phosphor", title: "Green phosphor", bg: rgb(0x050A05), fg: rgb(0x33FF66), cursor: rgb(0x33FF66),
                                ui: rgb(0x33FF66), dim: rgb(0x1C6B33), panel: rgb(0x0C1A0E), warn: rgb(0xFF6644), palette16: xterm)
    static let amber = Theme(name: "amber", title: "Amber monitor", bg: rgb(0x120A00), fg: rgb(0xFFB000), cursor: rgb(0xFFB000),
                             ui: rgb(0xFFB000), dim: rgb(0x7A5400), panel: rgb(0x1E1300), warn: rgb(0xFF5555), palette16: xterm)
    static let paper = Theme(name: "paper", title: "IBM white", bg: rgb(0xF2F2EA), fg: rgb(0x1A1A1A), cursor: rgb(0x1A1A1A),
                             ui: rgb(0x1A1A1A), dim: rgb(0x8A8A80), panel: rgb(0xDCDCD2), warn: rgb(0xB00000),
                             palette16: [0x000000, 0xB00000, 0x007000, 0x806000, 0x0030B0, 0x900090, 0x007080, 0x606060,
                                         0x404040, 0xD00000, 0x009000, 0x907000, 0x0040D0, 0xB000B0, 0x008FA0, 0x202020])
    static let classic = Theme(name: "classic", title: "Classic VGA", bg: rgb(0x000000), fg: rgb(0xAAAAAA), cursor: rgb(0xAAAAAA),
                               ui: rgb(0x55FFFF), dim: rgb(0x0000AA), panel: rgb(0x0000AA), warn: rgb(0xFF5555), palette16: vga)
    static let contrast = Theme(name: "contrast", title: "High contrast", bg: rgb(0x000000), fg: rgb(0xFFFFFF), cursor: rgb(0xFFFF00),
                                ui: rgb(0xFFFFFF), dim: rgb(0x9A9A9A), panel: rgb(0x202020), warn: rgb(0xFF4040), palette16: xterm)

    static func rgb(_ v: UInt32) -> UIColor {
        UIColor(red: CGFloat((v >> 16) & 255) / 255, green: CGFloat((v >> 8) & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1)
    }

    /// 256-entry xterm palette.
    func palette() -> [UIColor] {
        var p = palette16.map(Theme.rgb)
        let lv: [UInt32] = [0, 95, 135, 175, 215, 255]
        for r in 0..<6 { for g in 0..<6 { for b in 0..<6 { p.append(Theme.rgb(lv[r] << 16 | lv[g] << 8 | lv[b])) } } }
        for i in 0..<24 { let v = UInt32(8 + i * 10); p.append(Theme.rgb(v << 16 | v << 8 | v)) }
        return p
    }

    var swiftBG: Color { Color(bg) }
    var swiftUI: Color { Color(ui) }
    var swiftDim: Color { Color(dim) }
    var swiftPanel: Color { Color(panel) }
    var swiftWarn: Color { Color(warn) }
}
