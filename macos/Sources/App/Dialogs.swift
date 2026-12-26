import AppKit
import Engine

/// A question in front of everything in the window
final class Dialog: Panel {
    private let card = Panel(Theme.bar, radius: 24)
    private let cancel: () -> Void
    private weak var first: NSView?

    /// The confirm action returns false to keep the dialog open
    init(title: String, content: [NSView], confirm: String, cancelTitle: String? = "Cancel", width: CGFloat = 460, first: NSView? = nil,
         onCancel: @escaping () -> Void = {}, onConfirm: @escaping () -> Bool) {
        cancel = onCancel
        self.first = first
        super.init(NSColor.black.withAlphaComponent(0.6))
        blocksClicks = true
        card.blocksClicks = true
        let heading = Label(title, Theme.font(22), Theme.text, lines: 4)
        let ok = TextButton(confirm) { [unowned self] in if onConfirm() { close() } }
        ok.keyEquivalent = "\r"
        var buttons: [NSView] = [NSView()]
        if let cancelTitle { buttons.append(TextButton(cancelTitle) { [unowned self] in dismiss() }) }
        buttons.append(ok)
        let row = NSStackView(views: buttons)
        row.spacing = 8
        let stack = NSStackView(views: [heading] + content + [row])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 14
        stack.setCustomSpacing(20, after: content.last ?? heading)
        stack.translatesAutoresizingMaskIntoConstraints = false
        card.translatesAutoresizingMaskIntoConstraints = false
        card.addSubview(stack)
        addSubview(card)
        let preferred = card.widthAnchor.constraint(equalToConstant: width)
        preferred.priority = .defaultHigh
        NSLayoutConstraint.activate([
            preferred, card.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor, constant: -32),
            card.centerXAnchor.constraint(equalTo: centerXAnchor), card.centerYAnchor.constraint(equalTo: centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 24),
            stack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -24),
            stack.topAnchor.constraint(equalTo: card.topAnchor, constant: 24),
            stack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -18),
        ] + ([row] + content).map { $0.widthAnchor.constraint(equalTo: stack.widthAnchor) })
        setAccessibilityRole(.group)
        setAccessibilityLabel(title)
        setAccessibilityModal(true)
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(in view: NSView) {
        frame = view.bounds
        autoresizingMask = [.width, .height]
        view.addSubview(self)
        window?.makeFirstResponder(first)
    }

    /// Cancel, also with Escape
    func dismiss() {
        close()
        cancel()
    }

    private func close() {
        window?.makeFirstResponder(nil)
        removeFromSuperview()
    }
}

/// A text field in the look of the app, with a title and a hint
final class Field: NSStackView, NSTextFieldDelegate, NSTextViewDelegate {
    private let single: NSTextField?
    private let multi: NSTextView?
    private let box = Panel(Theme.card, radius: 6, border: Theme.outline)
    private let hintLabel = Label("", Theme.font(12), Theme.secondaryText, lines: 3)
    private let hint: String
    var onChange: () -> Void = {}

    init(_ title: String?, hint: String = "", lines: Int = 1, editable: Bool = true) {
        self.hint = hint
        if lines == 1 {
            let field = NSTextField()
            field.isBordered = false
            field.drawsBackground = false
            field.focusRingType = .none
            field.font = Theme.body
            field.textColor = Theme.text
            field.isEditable = editable
            field.isSelectable = true
            field.lineBreakMode = .byTruncatingMiddle
            field.cell?.isScrollable = editable
            field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            single = field
            multi = nil
        } else {
            let view = NSTextView()
            view.font = Theme.body
            view.textColor = Theme.text
            view.insertionPointColor = Theme.primary
            view.drawsBackground = false
            view.isRichText = false
            view.isAutomaticQuoteSubstitutionEnabled = false
            view.isAutomaticDashSubstitutionEnabled = false
            view.isAutomaticLinkDetectionEnabled = false
            view.autoresizingMask = .width
            view.textContainerInset = NSSize(width: 4, height: 6)
            single = nil
            multi = view
        }
        super.init(frame: .zero)
        orientation = .vertical
        alignment = .leading
        spacing = 4
        if let title { addArrangedSubview(Label(title, Theme.font(13, .medium), Theme.primary)) }
        addArrangedSubview(box)
        addArrangedSubview(hintLabel)
        hintLabel.set(hint)
        hintLabel.isHidden = hint.isEmpty
        let inner: NSView
        if let single {
            single.delegate = self
            single.setAccessibilityLabel(title ?? hint)
            inner = single
        } else {
            multi!.delegate = self
            multi!.setAccessibilityLabel(title ?? hint)
            let scroll = ScrollView()
            scroll.documentView = multi
            inner = scroll
        }
        inner.translatesAutoresizingMaskIntoConstraints = false
        box.addSubview(inner)
        let isSingle = lines == 1
        NSLayoutConstraint.activate([
            box.widthAnchor.constraint(equalTo: widthAnchor),
            box.heightAnchor.constraint(equalToConstant: isSingle ? 40 : CGFloat(lines) * 20 + 14),
            inner.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: isSingle ? 10 : 2),
            inner.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: isSingle ? -10 : -2),
            isSingle ? inner.centerYAnchor.constraint(equalTo: box.centerYAnchor) : inner.topAnchor.constraint(equalTo: box.topAnchor, constant: 1),
        ])
        if !isSingle { inner.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -1).isActive = true }
    }

    required init?(coder: NSCoder) { fatalError() }

    var input: NSView { single ?? multi! }
    var text: String {
        get { single?.stringValue ?? multi!.string }
        set { if let single { single.stringValue = newValue } else { multi!.string = newValue } }
    }

    func setError(_ text: String?) {
        hintLabel.set(text ?? hint)
        hintLabel.set(text == nil ? Theme.secondaryText : Theme.error)
        hintLabel.isHidden = hintLabel.stringValue.isEmpty
        box.border = text == nil ? Theme.outline : Theme.error
    }

    func controlTextDidChange(_ notification: Notification) { changed() }
    func textDidChange(_ notification: Notification) { changed() }
    private func changed() {
        setError(nil)
        onChange()
    }
}

/// A short message at the bottom. It stays long enough to be read
final class MessageBar: Panel {
    static let time = 6.0
    private let label = Label("", Theme.font(14), Theme.onMessage, lines: 6)
    private var hide: DispatchWorkItem?

    init() {
        super.init(Theme.message, radius: 6)
        addSubview(label)
        isHidden = true
        setAccessibilityRole(.staticText)
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(_ text: String, seconds: Double = MessageBar.time) {
        label.set(text)
        isHidden = false
        superview?.needsLayout = true
        hide?.cancel()
        let item = DispatchWorkItem { [weak self] in self?.isHidden = true }
        hide = item
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: item)
        NSAccessibility.post(element: NSApp as Any, notification: .announcementRequested,
                             userInfo: [.announcement: text, .priority: NSAccessibilityPriorityLevel.high.rawValue])
    }

    func place(in area: CGRect) {
        let width = min(560, area.width - 32)
        let text = label.sizeThatFits(NSSize(width: width - 32, height: 1000))
        let height = ceil(text.height) + 28
        frame = CGRect(x: area.minX + ((area.width - width) / 2).rounded(), y: area.maxY - height - 16, width: width, height: height)
        label.frame = CGRect(x: 16, y: 14, width: width - 32, height: ceil(text.height))
    }
}
