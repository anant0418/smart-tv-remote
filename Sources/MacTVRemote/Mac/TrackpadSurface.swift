import AppKit
import SwiftUI

/// A trackpad area that works like the TV's remote (design T1).
///
/// Click it once and the pointer hides and stays put; after that one finger moving sends arrows,
/// a click is OK, a firm (force) click is Audio, two fingers up or down change the volume, two fingers
/// sideways go Back, and a two-finger double tap is Home. ⌘ gives the pointer back.
struct TrackpadSurface: NSViewRepresentable {
    var isEnabled: Bool
    var onKey: (TVKey) -> Void
    var onAudio: () -> Void
    @Binding var isCaptured: Bool

    func makeNSView(context: Context) -> TrackpadNSView {
        let view = TrackpadNSView()
        update(view)
        return view
    }

    func updateNSView(_ view: TrackpadNSView, context: Context) { update(view) }

    static func dismantleNSView(_ view: TrackpadNSView, coordinator: ()) { view.release() }

    private func update(_ view: TrackpadNSView) {
        view.isEnabled = isEnabled
        view.onKey = onKey
        view.onAudio = onAudio
        view.onCapture = { captured in
            DispatchQueue.main.async { if isCaptured != captured { isCaptured = captured } }
        }
        if !isEnabled { view.release() }
    }
}

final class TrackpadNSView: NSView {
    var isEnabled = true
    var onKey: ((TVKey) -> Void)?
    var onAudio: (() -> Void)?
    var onCapture: ((Bool) -> Void)?
    private(set) var isCaptured = false

    /// Pointer travel (points) for one arrow press.
    private let step: CGFloat = 34
    private var moveX: CGFloat = 0
    private var moveY: CGFloat = 0
    private var pressTravel: CGFloat = 0
    private var movedDuringPress = false
    private var forceFired = false
    private var ignoreNextUp = false

    private enum Axis { case vertical, horizontal }
    private var scrollAxis: Axis?
    private var scrollUp: CGFloat = 0
    private var scrollSide: CGFloat = 0
    private var backFired = false
    private var observers: [NSObjectProtocol] = []

    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseMoved, .activeInKeyWindow, .inVisibleRect], owner: self))
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        guard let window else { release(); return }
        // Leaving the window (⌘-Tab, another app) always gives the pointer back.
        for name in [NSWindow.didResignKeyNotification, NSWindow.willCloseNotification] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: window, queue: .main) { [weak self] _ in
                self?.release()
            })
        }
        observers.append(NotificationCenter.default.addObserver(forName: NSApplication.didResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
            self?.release()
        })
    }

    deinit {
        observers.forEach(NotificationCenter.default.removeObserver)
        if isCaptured {
            CGAssociateMouseAndMouseCursorPosition(1)
            NSCursor.unhide()
        }
    }

    // MARK: Pointer capture

    private func capture() {
        guard !isCaptured, isEnabled else { return }
        isCaptured = true
        moveX = 0; moveY = 0
        CGAssociateMouseAndMouseCursorPosition(0)
        NSCursor.hide()
        window?.makeFirstResponder(self)
        onCapture?(true)
    }

    func release() {
        guard isCaptured else { return }
        isCaptured = false
        CGAssociateMouseAndMouseCursorPosition(1)
        NSCursor.unhide()
        onCapture?(false)
    }

    override func flagsChanged(with event: NSEvent) {
        if isCaptured && event.modifierFlags.contains(.command) { release() }
        super.flagsChanged(with: event)
    }

    // MARK: One finger: move and click

    override func mouseDown(with event: NSEvent) {
        guard isEnabled else { return }
        if !isCaptured {
            capture()
            ignoreNextUp = true
            return
        }
        pressTravel = 0
        movedDuringPress = false
        forceFired = false
    }

    override func mouseUp(with event: NSEvent) {
        if ignoreNextUp { ignoreNextUp = false; return }
        guard isCaptured, isEnabled else { return }
        if !movedDuringPress && !forceFired && pressTravel < 8 {
            tick(.levelChange)
            onKey?(.ok)
        }
    }

    override func mouseMoved(with event: NSEvent) {
        guard isCaptured, isEnabled else { return }
        move(event.deltaX, event.deltaY)
    }

    override func mouseDragged(with event: NSEvent) {
        guard isCaptured, isEnabled else { return }
        pressTravel += abs(event.deltaX) + abs(event.deltaY)
        if move(event.deltaX, event.deltaY) { movedDuringPress = true }
    }

    /// Adds pointer travel; every `step` points in one direction is one arrow. True if an arrow was sent.
    @discardableResult
    private func move(_ dx: CGFloat, _ dy: CGFloat) -> Bool {
        moveX += dx
        moveY += dy   // positive is down
        var sent = false
        while abs(moveX) >= step || abs(moveY) >= step {
            if abs(moveX) >= abs(moveY) {
                let right = moveX > 0
                moveX -= right ? step : -step
                moveY = 0
                send(right ? .right : .left)
            } else {
                let down = moveY > 0
                moveY -= down ? step : -step
                moveX = 0
                send(down ? .down : .up)
            }
            sent = true
        }
        return sent
    }

    private func send(_ key: TVKey) {
        tick(.alignment)
        onKey?(key)
    }

    // MARK: Firm click: Audio

    override func pressureChange(with event: NSEvent) {
        guard isCaptured, isEnabled, event.stage == 2, !forceFired else { return }
        forceFired = true
        tick(.generic)
        onAudio?()
    }

    // MARK: Two fingers: volume, Back; double tap: Home

    override func scrollWheel(with event: NSEvent) {
        guard isEnabled else { return }
        if event.phase == .began || event.phase == .mayBegin {
            scrollAxis = nil; scrollUp = 0; scrollSide = 0; backFired = false
        }
        // Coasting after the fingers lift is not a gesture.
        guard event.momentumPhase.isEmpty else { return }
        guard event.hasPreciseScrollingDeltas else {
            // A mouse wheel: one notch is one volume step.
            if event.deltaY > 0 { send(.volumeUp) } else if event.deltaY < 0 { send(.volumeDown) }
            return
        }
        let inverted = event.isDirectionInvertedFromDevice
        let fingersUp = inverted ? -event.scrollingDeltaY : event.scrollingDeltaY
        let side = event.scrollingDeltaX
        if scrollAxis == nil {
            scrollUp += fingersUp
            scrollSide += side
            if abs(scrollUp) + abs(scrollSide) > 10 {
                scrollAxis = abs(scrollSide) > abs(scrollUp) ? .horizontal : .vertical
            }
            if scrollAxis == nil { return }
        } else if scrollAxis == .vertical {
            scrollUp += fingersUp
        } else {
            scrollSide += side
        }
        switch scrollAxis {
        case .vertical:
            while scrollUp >= 22 { scrollUp -= 22; send(.volumeUp) }
            while scrollUp <= -22 { scrollUp += 22; send(.volumeDown) }
        case .horizontal:
            if !backFired && abs(scrollSide) > 80 {
                backFired = true
                send(.back)
            }
        case nil: break
        }
        if event.phase == .ended || event.phase == .cancelled { scrollAxis = nil }
    }

    override func smartMagnify(with event: NSEvent) {
        guard isEnabled else { return }
        send(.home)
    }

    private func tick(_ pattern: NSHapticFeedbackManager.FeedbackPattern) {
        NSHapticFeedbackManager.defaultPerformer.perform(pattern, performanceTime: .now)
    }
}
