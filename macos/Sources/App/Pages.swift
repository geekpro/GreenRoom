import AppKit
import Engine

/// Pages that scroll: a column of views
class ScrollingPage: FlippedView {
    let scroll = ScrollView()
    let column = NSStackView()

    init(padding: CGFloat = 16, spacing: CGFloat = 8, maxWidth: CGFloat? = nil) {
        super.init(frame: .zero)
        let content = FlippedView()
        content.translatesAutoresizingMaskIntoConstraints = false
        column.orientation = .vertical
        column.alignment = .leading
        column.spacing = spacing
        column.translatesAutoresizingMaskIntoConstraints = false
        content.addSubview(column)
        scroll.documentView = content
        scroll.autoresizingMask = [.width, .height]
        addSubview(scroll)
        let full = column.widthAnchor.constraint(equalTo: content.widthAnchor, constant: -2 * padding)
        full.priority = .defaultHigh
        NSLayoutConstraint.activate([
            content.leadingAnchor.constraint(equalTo: scroll.contentView.leadingAnchor),
            content.topAnchor.constraint(equalTo: scroll.contentView.topAnchor),
            content.widthAnchor.constraint(equalTo: scroll.contentView.widthAnchor),
            column.topAnchor.constraint(equalTo: content.topAnchor, constant: padding),
            column.bottomAnchor.constraint(equalTo: content.bottomAnchor, constant: -padding),
            column.centerXAnchor.constraint(equalTo: content.centerXAnchor), full,
        ])
        if let maxWidth { column.widthAnchor.constraint(lessThanOrEqualToConstant: maxWidth).isActive = true }
    }

    required init?(coder: NSCoder) { fatalError() }

    /// Over the whole width
    func add(_ view: NSView, after spacing: CGFloat? = nil) {
        if let spacing, let last = column.arrangedSubviews.last { column.setCustomSpacing(spacing, after: last) }
        column.addArrangedSubview(view)
        view.widthAnchor.constraint(equalTo: column.widthAnchor).isActive = true
    }

    func scrollToTop() { scroll.contentView.scroll(to: .zero) }
}

/// A round tile with a title, and optionally a button at the right
final class Card: Panel {
    init(_ title: String, icon: String?, _ content: [NSView], button: NSView? = nil, spacing: CGFloat = 12) {
        super.init(Theme.card, radius: 12)
        let heading = NSStackView()
        heading.spacing = 8
        if let icon {
            let image = NSImageView(image: Icon.image(icon, 20))
            image.contentTintColor = Theme.text
            image.setAccessibilityElement(false)
            heading.addArrangedSubview(image)
        }
        heading.addArrangedSubview(Label(title, Theme.sectionTitle))
        let stack = NSStackView(views: [heading] + content)
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 8
        stack.setCustomSpacing(spacing, after: heading)
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)
        var constraints = [
            stack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 16),
            stack.topAnchor.constraint(equalTo: topAnchor, constant: 16),
            stack.bottomAnchor.constraint(lessThanOrEqualTo: bottomAnchor, constant: -16),
        ] + content.map { $0.widthAnchor.constraint(equalTo: stack.widthAnchor) }
        let bottom = stack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -16)
        bottom.priority = .defaultHigh
        constraints.append(bottom)
        if let button {
            button.translatesAutoresizingMaskIntoConstraints = false
            addSubview(button)
            constraints += [
                button.widthAnchor.constraint(equalToConstant: 40), button.heightAnchor.constraint(equalToConstant: 40),
                button.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -16),
                button.centerYAnchor.constraint(equalTo: centerYAnchor),
                stack.trailingAnchor.constraint(equalTo: button.leadingAnchor, constant: -12),
            ]
        } else {
            constraints.append(stack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -16))
        }
        NSLayoutConstraint.activate(constraints)
        translatesAutoresizingMaskIntoConstraints = false
    }

    required init?(coder: NSCoder) { fatalError() }
}

/// A page over the whole window below the bar, with a title and a way back
final class OverlayPage: Panel {
    private let back: IconButton
    private let heading: Label
    private let content: NSView

    init(_ title: String, _ content: NSView, onBack: @escaping () -> Void) {
        back = IconButton("arrow_back", "Back", action: onBack)
        heading = Label(title, Theme.font(22))
        self.content = content
        super.init(Theme.background)
        blocksClicks = true
        addSubview(back)
        addSubview(heading)
        addSubview(content)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layout() {
        super.layout()
        back.frame = CGRect(x: 4, y: 8, width: 48, height: 48)
        heading.frame = CGRect(x: 60, y: 18, width: max(0, bounds.width - 76), height: 28)
        content.frame = CGRect(x: 0, y: 64, width: bounds.width, height: max(0, bounds.height - 64))
    }
}

/// The crosshairs in the tab About
private final class LogoView: FlippedView {
    override var intrinsicContentSize: NSSize { NSSize(width: 120, height: 120) }
    override func draw(_ dirtyRect: NSRect) { Logo.draw(in: bounds, color: Theme.logo) }
}

final class AboutPage: ScrollingPage {
    static let releases = "https://github.com/geekpro/GreenRoom/releases/latest"

    init(message: @escaping (String) -> Void) {
        super.init(padding: 24, spacing: 0, maxWidth: 760)
        func open(_ link: String) { if !NSWorkspace.shared.open(URL(string: link)!) { message("No app can open this link") } }
        func link(_ text: String, _ address: String, size: CGFloat) -> TextButton { TextButton(text, .link, size: size) { open(address) } }

        let middle = NSStackView()
        middle.orientation = .vertical
        middle.alignment = .centerX
        middle.spacing = 6
        let name = Label(App.name, Theme.font(24), Theme.primary)
        middle.addArrangedSubview(LogoView())
        middle.setCustomSpacing(16, after: middle.arrangedSubviews[0])
        middle.addArrangedSubview(name)
        middle.setCustomSpacing(8, after: name)
        for line in ["Version \(App.version)", "A torrent client for macOS", " ", "Concept by James Chisholm", "Built with Claude Code",
                     "Copyright 2026-2027 James Chisholm"] {
            let label = Label(line, Theme.body, Theme.text, lines: 2)
            label.alignment = .center
            middle.addArrangedSubview(label)
        }
        let site = link("jameschisholm.com", "https://jameschisholm.com", size: 16)
        let source = TextButton("Source code and official downloads", .outlined) { open(Self.releases) }
        let support = Label("Support development", Theme.font(16, .medium), Theme.primary)
        let how = Label("Send a donation with PayPal or Cash App", Theme.font(14))
        for view in [site, source, support, how] { middle.addArrangedSubview(view) }
        middle.addArrangedSubview(TextButton("PayPal: PayPal@geekpro.com", .outlined) {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString("PayPal@geekpro.com", forType: .string)
            message("PayPal address copied. Paste it as the recipient in PayPal.")
        })
        middle.addArrangedSubview(TextButton("Cash App: $geekpro", .outlined) { open("https://cash.app/$geekpro") })
        middle.setCustomSpacing(12, after: site)
        middle.setCustomSpacing(24, after: source)
        middle.setCustomSpacing(4, after: support)
        middle.setCustomSpacing(8, after: how)
        add(middle)

        let line = Panel(Theme.line)
        line.heightAnchor.constraint(equalToConstant: 1).isActive = true
        add(line, after: 24)
        func paragraph(_ text: String, bold: Bool = false, after: CGFloat = 16) {
            add(Label(text, Theme.font(14, bold ? .semibold : .regular), Theme.text, lines: 0), after: after)
        }
        func address(_ text: String, _ address: String) { column.addArrangedSubview(link(text, address, size: 14)) }
        paragraph("Based on LibreTorrent, licensed under GPLv3", bold: true, after: 24)
        paragraph("LibreTorrent: Copyright (C) 2016-2025 Yaroslav Pronin and contributors")
        address("gitlab.com/proninyaroslav/libretorrent", "https://gitlab.com/proninyaroslav/libretorrent")
        paragraph("GreenRoom is a modified version of LibreTorrent 4.1.1, changed since December 2026. The authors of LibreTorrent did not make it and do not support it.")
        paragraph("This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.")
        paragraph("This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.")
        address("gnu.org/licenses/gpl-3.0.html", "https://www.gnu.org/licenses/gpl-3.0.html")
        paragraph("Uses libtorrent \(EngineLibrary.version.split(separator: ".").prefix(3).joined(separator: ".")), Boost, OpenSSL and libdatachannel")
        address("libtorrent.org", "https://www.libtorrent.org")
        if let licenses = Bundle.main.url(forResource: "Licenses", withExtension: "txt") {
            column.addArrangedSubview(TextButton("Licenses of these libraries", .link, size: 14) { NSWorkspace.shared.open(licenses) })
        }
    }

    required init?(coder: NSCoder) { fatalError() }
}
