import SwiftUI

/// Design T1: the Mac's trackpad is the remote. The gestures are listed behind the (i) button.
struct TrackpadView: View {
    @ObservedObject var model: RemoteModel
    let tv: SavedTV
    @State private var isCaptured = false
    @State private var showGestures = false
    @State private var lastAction = ""
    @State private var clearAction: Task<Void, Never>?
    @FocusState private var isTyping: Bool

    var body: some View {
        VStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 22)
                    .fill(Color.white.opacity(isCaptured ? 0.07 : 0.04))
                    .overlay(RoundedRectangle(cornerRadius: 22).stroke(isCaptured ? Color.accentColor.opacity(0.6) : Color.white.opacity(0.1)))
                TrackpadSurface(isEnabled: model.isConnected, onKey: press, onAudio: audio, isCaptured: $isCaptured)
                    .clipShape(RoundedRectangle(cornerRadius: 22))
                    .accessibilityLabel("Trackpad remote")
                decoration.allowsHitTesting(false)
            }
            .overlay(alignment: .top) {
                if !lastAction.isEmpty {
                    Text(lastAction).font(.callout).padding(.horizontal, 14).frame(height: 32)
                        .background(Color.black.opacity(0.45), in: Capsule())
                        .padding(.top, 16)
                        .allowsHitTesting(false)
                        .accessibilityAddTraits(.updatesFrequently)
                }
            }
            .overlay(alignment: .topTrailing) {
                Button { showGestures.toggle() } label: {
                    Text("i").font(.system(size: 16, weight: .semibold, design: .serif)).italic()
                        .frame(width: 34, height: 34)
                        .background(Color.white.opacity(showGestures ? 0.22 : 0.08), in: Circle())
                        .overlay(Circle().stroke(Color.white.opacity(0.2)))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Gestures")
                .padding(14)
                .popover(isPresented: $showGestures, arrowEdge: .bottom) { gestureList }
            }
            .opacity(model.isConnected ? 1 : 0.5)

            if model.keyboardShown { typeBar }
        }
        .overlay(alignment: .top) {
            if !model.digits.isEmpty {
                Text(model.digits).font(.system(size: 40, weight: .bold)).monospacedDigit()
                    .padding(.horizontal, 24).padding(.vertical, 8)
                    .glass(in: Capsule())
                    .padding(.top, 60)
                    .accessibilityLabel("Channel \(model.digits)")
            }
        }
    }

    // MARK: Drawing

    private var decoration: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            ZStack {
                chevron("chevron.up").position(x: w / 2, y: 40)
                chevron("chevron.down").position(x: w / 2, y: h - 40)
                chevron("chevron.left").position(x: 40, y: h / 2)
                chevron("chevron.right").position(x: w - 40, y: h / 2)
                VStack(spacing: 12) {
                    Circle().stroke(isCaptured ? Color.accentColor : Color.white.opacity(0.25), lineWidth: 2)
                        .frame(width: 96, height: 96)
                        .overlay(Text("OK").font(.title3.weight(.semibold)))
                    Text(hint).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .position(x: w / 2, y: h / 2)
            }
        }
    }

    private func chevron(_ name: String) -> some View {
        Image(systemName: name).font(.system(size: 28, weight: .semibold)).foregroundStyle(.white.opacity(0.28))
    }

    private var hint: String {
        if !model.isConnected { return "Connect to the TV to use the trackpad" }
        return isCaptured ? "Swipe to move · click for OK\nPress ⌘ to get the pointer back"
                          : "Click here, then use the trackpad as the remote"
    }

    private var gestureList: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("GESTURES").font(.caption.weight(.semibold)).foregroundStyle(.secondary).padding(.bottom, 8)
            ForEach(Self.gestures, id: \.0) { how, does in
                HStack(spacing: 16) {
                    Text(how).foregroundStyle(.secondary)
                    Spacer(minLength: 12)
                    Text(does).fontWeight(.semibold)
                }
                .font(.callout)
                .frame(height: 28)
            }
        }
        .padding(16)
        .frame(width: 340)
    }

    static let gestures: [(String, String)] = [
        ("Click the pad once", "Start (pointer hides)"),
        ("Swipe with one finger", "Up, down, left, right"),
        ("Keep swiping", "Keeps moving"),
        ("Click", "OK"),
        ("Firm click", "Audio (language)"),
        ("Two fingers up / down", "Volume + / −"),
        ("Two fingers sideways", "Back"),
        ("Two-finger double tap", "Home"),
        ("Type a number, e.g. 104", "Changes channel straight away"),
        ("Type any letter", "Types on the TV"),
        ("⌘ (Command)", "Pointer back"),
    ]

    private var typeBar: some View {
        HStack(spacing: 10) {
            Image(systemName: "keyboard").foregroundStyle(.secondary)
            TextField("Type here, it appears on the TV", text: $model.typed)
                .textFieldStyle(.plain)
                .font(.title3)
                .focused($isTyping)
                .onChange(of: model.typed) { _ in model.typedChanged() }
                .onSubmit { model.submitTyped() }
                .onAppear { isTyping = true }
            if let note = model.typingNote { Text(note).font(.caption).foregroundStyle(.orange).lineLimit(2) }
        }
        .padding(.horizontal, 16)
        .frame(height: 48)
        .glass(in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: Actions

    private func press(_ key: TVKey) {
        model.press(key)
        show(Self.label(key))
    }

    private func audio() {
        model.press(ColorKey.red)
        show("Audio")
    }

    private func show(_ text: String) {
        lastAction = text
        clearAction?.cancel()
        clearAction = Task {
            try? await Task.sleep(nanoseconds: 1_400_000_000)
            if !Task.isCancelled { lastAction = "" }
        }
    }

    static func label(_ key: TVKey) -> String {
        switch key {
        case .up: return "Up"
        case .down: return "Down"
        case .left: return "Left"
        case .right: return "Right"
        case .ok: return "OK"
        case .back: return "Back"
        case .home: return "Home"
        case .volumeUp: return "Volume +"
        case .volumeDown: return "Volume −"
        default: return ""
        }
    }
}
