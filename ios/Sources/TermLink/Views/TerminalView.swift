// TermLink - terminal rendering and keyboard input (UIKit)
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Draws the rows of styled runs sent by the computer (the emulator runs there) and turns
// typing into protocol messages:
//   - the iOS on-screen keyboard (UIKeyInput) + a key bar with Esc/Tab/Ctrl/Alt/arrows
//   - hardware keyboards (Bluetooth, or USB on iPads with USB-C) via pressesBegan:
//     Ctrl and Option(=Alt) combinations, arrows, Esc, Tab, Home/End, PgUp/PgDn, F1-F12,
//     with key repeat for held keys.

import SwiftUI
import UIKit

final class TerminalUIView: UIView, UIKeyInput {
    // configuration
    var buffer: TerminalBuffer? {
        didSet {
            oldValue?.onChange = nil
            buffer?.onChange = { [weak self] in self?.setNeedsDisplay() }
            setNeedsDisplay()
        }
    }
    var theme = Theme.phosphor { didSet { palette = theme.palette(); backgroundColor = theme.bg; setNeedsDisplay() } }
    var boldBright = true
    var isActive = true { didSet { setNeedsDisplay() } }
    var fixedGrid: (cols: Int, rows: Int)?
    var fontSize: CGFloat = 14 { didSet { if fontSize != oldValue { updateFont() } } }

    // callbacks
    var onResize: ((Int, Int) -> Void)?
    var onKey: ((String, [String]) -> Void)?
    var onText: ((String) -> Void)?
    var onActivate: (() -> Void)?
    var onScroll: ((Int) -> Void)?
    var keyBar: UIView?

    private var palette = Theme.phosphor.palette()
    private var font = UIFont(name: "Menlo-Regular", size: 14) ?? .monospacedSystemFont(ofSize: 14, weight: .regular)
    private var boldFont = UIFont(name: "Menlo-Bold", size: 14) ?? .monospacedSystemFont(ofSize: 14, weight: .bold)
    private var cell = CGSize(width: 8, height: 16)
    private let pad: CGFloat = 4
    private var lastGrid = (cols: 0, rows: 0)
    private var panAccumulator: CGFloat = 0
    private var repeatTimer: Timer?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = theme.bg
        isOpaque = true
        contentMode = .redraw
        updateFont()
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
        let pan = UIPanGestureRecognizer(target: self, action: #selector(panned(_:)))
        pan.maximumNumberOfTouches = 1
        addGestureRecognizer(pan)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    private func updateFont() {
        var size = fontSize
        if let g = fixedGrid {
            // fixed terminal size: largest font that fits
            size = 30
            while size > 6 {
                let c = TerminalUIView.cellSize(UIFont(name: "Menlo-Regular", size: size) ?? .monospacedSystemFont(ofSize: size, weight: .regular))
                if c.width * CGFloat(g.cols) <= bounds.width - 2 * pad && c.height * CGFloat(g.rows) <= bounds.height - 2 * pad { break }
                size -= 0.5
            }
        }
        font = UIFont(name: "Menlo-Regular", size: size) ?? .monospacedSystemFont(ofSize: size, weight: .regular)
        boldFont = UIFont(name: "Menlo-Bold", size: size) ?? .monospacedSystemFont(ofSize: size, weight: .bold)
        cell = TerminalUIView.cellSize(font)
        reportGrid()
        setNeedsDisplay()
    }

    static func cellSize(_ f: UIFont) -> CGSize {
        let w = ("M" as NSString).size(withAttributes: [.font: f]).width
        return CGSize(width: max(1, w), height: max(1, ceil(f.lineHeight)))
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if fixedGrid != nil { updateFont() } else { reportGrid() }
    }

    private func reportGrid() {
        guard bounds.width > 20, bounds.height > 20 else { return }
        var cols = max(10, Int((bounds.width - 2 * pad) / cell.width))
        var rows = max(3, Int((bounds.height - 2 * pad) / cell.height))
        if let g = fixedGrid { cols = min(cols, g.cols); rows = min(rows, g.rows) }
        if cols != lastGrid.cols || rows != lastGrid.rows {
            lastGrid = (cols, rows)
            onResize?(cols, rows)
        }
    }

    // MARK: drawing

    private func color(_ c: Int) -> UIColor {
        if c == -1 { return theme.fg }
        if c == -2 { return theme.bg }
        if c >= 0 && c < 256 { return palette[c] }
        if c >= 0x100_0000 { return Theme.rgb(UInt32(c - 0x100_0000)) }
        return theme.fg
    }

    override func draw(_ rect: CGRect) {
        guard let ctx = UIGraphicsGetCurrentContext() else { return }
        ctx.setFillColor(theme.bg.cgColor)
        ctx.fill(bounds)
        guard let buf = buffer else { return }
        for (y, runs) in buf.lines.enumerated() {
            let top = pad + CGFloat(y) * cell.height
            if top > bounds.height { break }
            for run in runs {
                let x = pad + CGFloat(run.col) * cell.width
                let width = CGFloat(run.text.count) * cell.width
                if run.bg != -2 {
                    ctx.setFillColor(color(run.bg).cgColor)
                    ctx.fill(CGRect(x: x, y: top, width: width, height: cell.height))
                }
                if run.text.trimmingCharacters(in: .whitespaces).isEmpty && run.flags & (8 | 128) == 0 { continue }
                let bold = run.flags & 1 != 0
                var fg = run.fg
                if bold && boldBright && fg >= 0 && fg < 8 { fg += 8 }
                var fgColor = color(fg)
                if run.flags & 2 != 0 { fgColor = fgColor.withAlphaComponent(0.6) }
                var attrs: [NSAttributedString.Key: Any] = [.font: bold ? boldFont : font, .foregroundColor: fgColor]
                if run.flags & 8 != 0 { attrs[.underlineStyle] = NSUnderlineStyle.single.rawValue }
                if run.flags & 128 != 0 { attrs[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
                (run.text as NSString).draw(at: CGPoint(x: x, y: top), withAttributes: attrs)
            }
        }
        if isActive && buf.cursorVisible && buf.scrollOffset == 0 {
            let r = CGRect(x: pad + CGFloat(buf.cursorX) * cell.width, y: pad + CGFloat(buf.cursorY) * cell.height,
                           width: cell.width, height: cell.height)
            ctx.setFillColor(theme.cursor.withAlphaComponent(0.55).cgColor)
            ctx.fill(r)
        }
        if isActive {
            ctx.setStrokeColor(theme.ui.withAlphaComponent(0.8).cgColor)
            ctx.setLineWidth(1)
            ctx.stroke(bounds.insetBy(dx: 0.5, dy: 0.5))
        }
    }

    // MARK: gestures

    @objc private func tapped() {
        onActivate?()
        if !isFirstResponder { becomeFirstResponder() }
    }

    @objc private func panned(_ g: UIPanGestureRecognizer) {
        if g.state == .began { panAccumulator = 0 }
        panAccumulator += g.translation(in: self).y
        g.setTranslation(.zero, in: self)
        let lines = Int(panAccumulator / cell.height)
        if lines != 0 {
            panAccumulator -= CGFloat(lines) * cell.height
            onScroll?(lines)   // finger down = older output
        }
    }

    // MARK: UIKeyInput (on-screen keyboard)

    override var canBecomeFirstResponder: Bool { true }
    var hasText: Bool { true }

    func insertText(_ text: String) {
        if text == "\n" { onKey?("Enter", []) } else { onText?(text) }
    }

    func deleteBackward() { onKey?("Backspace", []) }

    // UITextInputTraits: no autocorrection or smart punctuation in a terminal
    var autocorrectionType: UITextAutocorrectionType = .no
    var autocapitalizationType: UITextAutocapitalizationType = .none
    var spellCheckingType: UITextSpellCheckingType = .no
    var smartQuotesType: UITextSmartQuotesType = .no
    var smartDashesType: UITextSmartDashesType = .no
    var smartInsertDeleteType: UITextSmartInsertDeleteType = .no
    var keyboardType: UIKeyboardType = .asciiCapable
    var keyboardAppearance: UIKeyboardAppearance = .dark
    var returnKeyType: UIReturnKeyType = .default

    override var inputAccessoryView: UIView? { keyBar }

    // MARK: hardware keyboard

    private static let named: [UIKeyboardHIDUsage: String] = [
        .keyboardUpArrow: "Up", .keyboardDownArrow: "Down", .keyboardLeftArrow: "Left", .keyboardRightArrow: "Right",
        .keyboardEscape: "Escape", .keyboardTab: "Tab", .keyboardReturnOrEnter: "Enter", .keypadEnter: "Enter",
        .keyboardDeleteOrBackspace: "Backspace", .keyboardDeleteForward: "Delete", .keyboardInsert: "Insert",
        .keyboardHome: "Home", .keyboardEnd: "End", .keyboardPageUp: "PageUp", .keyboardPageDown: "PageDown",
        .keyboardF1: "F1", .keyboardF2: "F2", .keyboardF3: "F3", .keyboardF4: "F4", .keyboardF5: "F5", .keyboardF6: "F6",
        .keyboardF7: "F7", .keyboardF8: "F8", .keyboardF9: "F9", .keyboardF10: "F10", .keyboardF11: "F11", .keyboardF12: "F12",
    ]

    private static let repeating: Set<String> = ["Up", "Down", "Left", "Right", "Backspace", "Delete", "PageUp", "PageDown"]

    /// Maps a hardware key to (protocol key name, modifiers); nil = let iOS deliver it as text.
    static func map(_ key: UIKey) -> (String, [String])? {
        let f = key.modifierFlags
        if f.contains(.command) { return nil } // leave Cmd shortcuts to the system
        var mods: [String] = []
        if f.contains(.control) { mods.append("ctrl") }
        if f.contains(.alternate) { mods.append("alt") }
        if f.contains(.shift) { mods.append("shift") }
        if let name = named[key.keyCode] { return (name, mods) }
        guard f.contains(.control) || f.contains(.alternate) else { return nil }
        let ch = key.charactersIgnoringModifiers
        guard ch.count == 1 else { return nil }
        // Ctrl/Alt + character: the server encodes it (Ctrl+C = 0x03, Alt+x = ESC x)
        let base = f.contains(.shift) && !f.contains(.control) ? ch.uppercased() : ch.lowercased()
        return (base, mods.filter { $0 != "shift" })
    }

    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        var handled = false
        for p in presses {
            guard let key = p.key, let mapped = TerminalUIView.map(key) else { continue }
            let (name, mods) = mapped
            handled = true
            onKey?(name, mods)
            if TerminalUIView.repeating.contains(name) {
                repeatTimer?.invalidate()
                repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.45, repeats: false) { [weak self] _ in
                    self?.repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { _ in self?.onKey?(name, mods) }
                }
            }
        }
        if !handled { super.pressesBegan(presses, with: event) }
    }

    override func pressesEnded(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        repeatTimer?.invalidate()
        repeatTimer = nil
        super.pressesEnded(presses, with: event)
    }

    override func pressesCancelled(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        repeatTimer?.invalidate()
        repeatTimer = nil
        super.pressesCancelled(presses, with: event)
    }
}

// MARK: - Key bar shown above the iOS keyboard

final class KeyBarView: UIInputView {
    var onAction: ((String) -> Void)?
    private var buttons: [String: UIButton] = [:]

    init(theme: Theme) {
        super.init(frame: CGRect(x: 0, y: 0, width: 320, height: 44), inputViewStyle: .keyboard)
        allowsSelfSizing = true
        let scroll = UIScrollView()
        scroll.showsHorizontalScrollIndicator = false
        scroll.translatesAutoresizingMaskIntoConstraints = false
        addSubview(scroll)
        let stack = UIStackView()
        stack.axis = .horizontal
        stack.spacing = 6
        stack.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(stack)
        NSLayoutConstraint.activate([
            scroll.leadingAnchor.constraint(equalTo: leadingAnchor), scroll.trailingAnchor.constraint(equalTo: trailingAnchor),
            scroll.topAnchor.constraint(equalTo: topAnchor), scroll.bottomAnchor.constraint(equalTo: bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor, constant: 6),
            stack.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor, constant: -6),
            stack.centerYAnchor.constraint(equalTo: scroll.centerYAnchor),
            heightAnchor.constraint(equalToConstant: 44),
        ])
        let items: [(String, String)] = [("Esc", "Escape"), ("Tab", "Tab"), ("Ctrl", "ctrl"), ("Alt", "alt"),
                                         ("←", "Left"), ("↑", "Up"), ("↓", "Down"), ("→", "Right"),
                                         ("|", "t:|"), ("~", "t:~"), ("/", "t:/"), ("-", "t:-"), ("$", "t:$"),
                                         ("Paste", "paste"), ("Keys", "keys"), ("Hide", "hide")]
        for (title, action) in items {
            let b = UIButton(type: .system)
            b.setTitle(title, for: .normal)
            b.titleLabel?.font = UIFont(name: "Menlo-Bold", size: 15) ?? .boldSystemFont(ofSize: 15)
            b.setTitleColor(theme.ui, for: .normal)
            b.backgroundColor = theme.panel
            b.layer.cornerRadius = 6
            b.contentEdgeInsets = UIEdgeInsets(top: 6, left: 10, bottom: 6, right: 10)
            b.addAction(UIAction { [weak self] _ in self?.onAction?(action) }, for: .touchUpInside)
            stack.addArrangedSubview(b)
            buttons[action] = b
        }
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    func setSticky(_ mods: [String], theme: Theme) {
        for m in ["ctrl", "alt"] {
            guard let b = buttons[m] else { continue }
            let on = mods.contains(m)
            b.backgroundColor = on ? theme.ui : theme.panel
            b.setTitleColor(on ? theme.bg : theme.ui, for: .normal)
        }
    }
}

// MARK: - SwiftUI wrapper

struct TerminalPane: UIViewRepresentable {
    @ObservedObject var session: Session
    @ObservedObject var store: Store
    let pane: Int
    var showKeys: () -> Void

    final class Coordinator {
        var keyBar: KeyBarView?
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> TerminalUIView {
        let v = TerminalUIView(frame: .zero)
        let bar = KeyBarView(theme: store.theme)
        context.coordinator.keyBar = bar
        v.keyBar = store.settings.keyBar ? bar : nil
        configure(v, bar: bar)
        DispatchQueue.main.async { if pane == session.activePane { v.becomeFirstResponder() } }
        return v
    }

    func updateUIView(_ v: TerminalUIView, context: Context) {
        if let bar = context.coordinator.keyBar {
            let wanted: UIView? = store.settings.keyBar ? bar : nil
            if v.keyBar !== wanted {
                v.keyBar = wanted
                if v.isFirstResponder { v.reloadInputViews() }
            }
            configure(v, bar: bar)
            bar.setSticky(session.sticky, theme: store.theme)
        }
    }

    private func configure(_ v: TerminalUIView, bar: KeyBarView) {
        let s = session
        let p = pane
        let tab = s.tab(inPane: p)
        if v.buffer !== tab?.buffer { v.buffer = tab?.buffer }
        if v.theme.name != store.theme.name { v.theme = store.theme }
        v.boldBright = store.settings.boldBright
        let parts = store.settings.termSize.split(separator: "x").compactMap { Int($0) }
        let fixed: (cols: Int, rows: Int)? = parts.count == 2 ? (parts[0], parts[1]) : nil
        if v.fixedGrid?.cols != fixed?.cols || v.fixedGrid?.rows != fixed?.rows { v.fixedGrid = fixed; v.setNeedsLayout() }
        v.fontSize = CGFloat(store.settings.fontSize)
        v.isActive = !s.split || s.activePane == p
        v.onResize = { cols, rows in s.paneResized(p, cols: cols, rows: rows) }
        v.onActivate = { if s.activePane != p { s.activePane = p } }
        v.onKey = { key, mods in
            if s.activePane != p { s.activePane = p }
            s.sendKey(key, mods: mods)
        }
        v.onText = { text in
            if s.activePane != p { s.activePane = p }
            s.sendText(text)
        }
        v.onScroll = { lines in s.scroll(by: lines) }
        let openKeys = showKeys
        bar.onAction = { [weak v] action in
            switch action {
            case "ctrl", "alt":
                if let i = s.sticky.firstIndex(of: action) { s.sticky.remove(at: i) } else { s.sticky.append(action) }
            case "paste":
                if let c = s.clipboard { s.sendText(c, paste: true) } else { s.notify("No clipboard from the computer yet") }
            case "keys": openKeys()
            case "hide": v?.resignFirstResponder()
            default:
                if action.hasPrefix("t:") { s.sendText(String(action.dropFirst(2))) } else { s.sendKey(action) }
            }
        }
    }
}
