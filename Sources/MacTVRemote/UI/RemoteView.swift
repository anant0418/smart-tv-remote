import AppKit
import SwiftUI

struct RemoteView: View {
    @ObservedObject var model: RemoteModel
    let tv: SavedTV
    @State private var isCustomizing = false
    @FocusState private var isTyping: Bool

    var body: some View {
        VStack(spacing: 16) {
            HStack(spacing: 32) {
                VStack(spacing: 18) {
                    pad
                    HStack(spacing: 12) {
                        key("arrow.uturn.backward", "Back", .back)
                        key("house", "Home", .home)
                        if tv.kind == .android { key("magnifyingglass", "Search", .search, tint: Color.accentColor.opacity(0.7)) }
                        key("playpause.fill", "Play or pause", .playPause)
                    }
                    HStack(alignment: .top, spacing: 12) { ForEach(ColorKey.allCases, id: \.self) { colorKey($0) } }
                    Button("Customize keys…") { isCustomizing = true }.buttonStyle(.link).font(.caption)
                }
                volume
                side
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            quickLaunch
        }
        .disabled(!model.isConnected)
        .opacity(model.isConnected ? 1 : 0.5)
        .overlay(alignment: .top) {
            if !model.digits.isEmpty {
                Text(model.digits).font(.system(size: 40, weight: .bold)).monospacedDigit()
                    .padding(.horizontal, 24).padding(.vertical, 8)
                    .glass(in: Capsule())
                    .accessibilityLabel("Channel \(model.digits)")
            }
        }
        .sheet(isPresented: $isCustomizing) { CustomizeKeysView(model: model, tv: tv, isPresented: $isCustomizing) }
    }

    private func key(_ icon: String, _ label: String, _ key: TVKey, tint: Color? = nil) -> some View {
        Button { model.press(key) } label: { Image(systemName: icon).font(.system(size: 17)) }
            .buttonStyle(.pill(tint: tint))
            .accessibilityLabel(label)
            .help(label)
    }

    // MARK: Direction pad

    private var pad: some View {
        ZStack {
            Circle().fill(Color.clear).glass(in: Circle())
            arrow("chevron.up", "Up", .up, x: 0, y: -94)
            arrow("chevron.down", "Down", .down, x: 0, y: 94)
            arrow("chevron.left", "Left", .left, x: -94, y: 0)
            arrow("chevron.right", "Right", .right, x: 94, y: 0)
            Button { model.press(.ok) } label: { Text("OK").font(.title3.weight(.semibold)) }
                .buttonStyle(GlassButtonStyle(shape: Circle(), width: 112, height: 112, tint: Color.white.opacity(0.12)))
        }
        .frame(width: 280, height: 280)
    }

    private func arrow(_ icon: String, _ label: String, _ key: TVKey, x: CGFloat, y: CGFloat) -> some View {
        Button { model.press(key) } label: {
            Image(systemName: icon).font(.system(size: 22, weight: .semibold)).frame(width: 76, height: 76).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .offset(x: x, y: y)
    }

    private func colorKey(_ color: ColorKey) -> some View {
        let code = tv.code(for: color)
        let name = KeyChoice.choices(for: tv.kind).first { $0.code == code }?.name ?? "Key \(code)"
        return VStack(spacing: 5) {
            Button { model.press(color) } label: { Capsule().fill(color.color).frame(width: 30, height: 9) }
                .buttonStyle(.pill(height: 40))
                .accessibilityLabel("\(color.rawValue.capitalized) key: \(name)")
            Text(name).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .frame(width: 66)
    }

    // MARK: Volume

    private var volume: some View {
        VStack(spacing: 10) {
            VStack(spacing: 0) {
                volumeButton("plus", "Volume up", .volumeUp)
                Text(model.volume.map { "VOL \($0)" } ?? "VOL").font(.caption.weight(.semibold)).monospacedDigit()
                volumeButton("minus", "Volume down", .volumeDown)
            }
            .frame(width: 62)
            .glass(in: Capsule())
            key(model.isMuted ? "speaker.slash.fill" : "speaker.slash", model.isMuted ? "Unmute" : "Mute", .mute,
                tint: model.isMuted ? Color.orange.opacity(0.6) : nil)
        }
    }

    private func volumeButton(_ icon: String, _ label: String, _ key: TVKey) -> some View {
        Button { model.press(key) } label: {
            Image(systemName: icon).font(.system(size: 18)).frame(width: 56, height: 60).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    // MARK: Shortcuts and typing

    private var side: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("KEYBOARD SHORTCUTS").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            ForEach([("← ↑ → ↓", "Navigate"), ("Return", "OK"), ("Esc", "Back"), ("Space", "Play / pause"), ("0 – 9", "Channel"), ("F10 – F12", "Volume")], id: \.0) { keys, action in
                HStack {
                    Text(keys).fontWeight(.semibold).padding(.horizontal, 6)
                        .background(Color.white.opacity(0.14), in: RoundedRectangle(cornerRadius: 5))
                    Spacer()
                    Text(action)
                }
                .font(.callout)
            }
            Text("TYPE ON TV").font(.caption.weight(.semibold)).foregroundStyle(.secondary).padding(.top, 6)
            if model.keyboardShown {
                TextField("Type here", text: $model.typed)
                    .textFieldStyle(.roundedBorder)
                    .focused($isTyping)
                    .onChange(of: model.typed) { _ in model.typedChanged() }
                    .onSubmit { model.submitTyped() }
                    .onAppear { isTyping = true }
                    .onChange(of: isTyping) { focused in if focused { moveCursorToEnd() } }
                if let note = model.typingNote { Text(note).font(.caption).foregroundStyle(.orange) }
            } else {
                Text("Opens with the TV keyboard, or press any letter").font(.caption).foregroundStyle(.secondary)
                Button("Type now") { model.openTypeBox() }.buttonStyle(.link).font(.caption)
            }
        }
        .padding(16)
        .frame(width: 236)
        .glass(in: RoundedRectangle(cornerRadius: 18))
    }

    /// Focusing a text box selects its text, so the next letter would replace the first one.
    private func moveCursorToEnd() {
        DispatchQueue.main.async {
            guard let editor = NSApp.keyWindow?.firstResponder as? NSTextView else { return }
            editor.setSelectedRange(NSRange(location: (editor.string as NSString).length, length: 0))
        }
    }

    private var quickLaunch: some View {
        HStack(spacing: 6) {
            Text("QUICK LAUNCH").font(.caption.weight(.semibold)).foregroundStyle(.secondary).padding(.horizontal, 8)
            ForEach(QuickApp.all) { app in
                Button { model.launch(app) } label: {
                    Text(app.name).padding(.horizontal, 14).frame(height: 32)
                        .background(Color.white.opacity(0.12), in: Capsule()).contentShape(Capsule())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(7)
        .glass(in: Capsule())
    }
}
