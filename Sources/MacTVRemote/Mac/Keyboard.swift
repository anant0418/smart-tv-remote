import AppKit
import ApplicationServices

/// Sends the Mac's keys to the TV while the remote is in front.
@MainActor
final class KeyboardMonitor {
    private var monitor: Any?
    private let isActive: () -> Bool
    private let onKey: (TVKey) -> Void
    private let onLetter: (String) -> Void

    init(isActive: @escaping () -> Bool, onKey: @escaping (TVKey) -> Void, onLetter: @escaping (String) -> Void) {
        self.isActive = isActive
        self.onKey = onKey
        self.onLetter = onLetter
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            self?.handle(event) == true ? nil : event
        }
    }

    private func handle(_ event: NSEvent) -> Bool {
        guard isActive(), event.modifierFlags.intersection([.command, .control, .option]).isEmpty,
              let window = event.window, window.attachedSheet == nil, window.sheetParent == nil else { return false }
        if window.firstResponder is NSTextView {
            // Esc leaves the type box and goes back on the TV. Everything else is typing.
            guard event.keyCode == 53 else { return false }
            window.makeFirstResponder(nil)
            onKey(.back)
            return true
        }
        let keys: [UInt16: TVKey] = [123: .left, 124: .right, 125: .down, 126: .up, 36: .ok, 76: .ok, 53: .back, 49: .playPause]
        if let key = keys[event.keyCode] {
            // Holding an arrow repeats it. Holding anything else sends it once.
            if !event.isARepeat || (123...126).contains(event.keyCode) { onKey(key) }
            return true
        }
        if let text = event.characters, text.count == 1, let digit = Int(text), (0...9).contains(digit) {
            if !event.isARepeat { onKey(.digit(digit)) }
            return true
        }
        if let text = event.characters, let first = text.first, first.isLetter {
            onLetter(text)
            return true
        }
        return false
    }
}

/// Makes the Mac's volume keys control the TV while the app is in front. macOS allows this only with Accessibility access.
@MainActor
final class VolumeKeys {
    private var tap: CFMachPort?
    private let isActive: () -> Bool
    private let onKey: (TVKey) -> Void
    private var asked = false

    init(isActive: @escaping () -> Bool, onKey: @escaping (TVKey) -> Void) {
        self.isActive = isActive
        self.onKey = onKey
    }

    func enable() {
        guard tap == nil else { return }
        guard AXIsProcessTrusted() else {
            if !asked {
                asked = true
                _ = AXIsProcessTrustedWithOptions(["AXTrustedCheckOptionPrompt": true] as CFDictionary)
            }
            return
        }
        let callback: CGEventTapCallBack = { _, type, event, info in
            guard let info else { return Unmanaged.passUnretained(event) }
            // The tap is added to the main run loop, so this runs on the main thread.
            let used = MainActor.assumeIsolated {
                Unmanaged<VolumeKeys>.fromOpaque(info).takeUnretainedValue().handle(type, event)
            }
            return used ? nil : Unmanaged.passUnretained(event)
        }
        // 14 is the system event type that carries the media keys.
        guard let tap = CGEvent.tapCreate(tap: .cgSessionEventTap, place: .headInsertEventTap, options: .defaultTap,
                                          eventsOfInterest: CGEventMask(1 << 14), callback: callback,
                                          userInfo: Unmanaged.passUnretained(self).toOpaque()) else { return }
        self.tap = tap
        CFRunLoopAddSource(CFRunLoopGetMain(), CFMachPortCreateRunLoopSource(nil, tap, 0), .commonModes)
    }

    private func handle(_ type: CGEventType, _ event: CGEvent) -> Bool {
        if type == .tapDisabledByTimeout || type == .tapDisabledByUserInput {
            if let tap { CGEvent.tapEnable(tap: tap, enable: true) }
            return false
        }
        guard type.rawValue == 14, isActive(), let event = NSEvent(cgEvent: event), event.subtype.rawValue == 8 else { return false }
        let keys: [Int: TVKey] = [0: .volumeUp, 1: .volumeDown, 7: .mute]
        guard let key = keys[(event.data1 >> 16) & 0xFFFF] else { return false }
        if (event.data1 >> 8) & 0xFF == 0x0A { onKey(key) }
        return true
    }
}
