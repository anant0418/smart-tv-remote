import SwiftUI

struct CustomizeKeysView: View {
    @ObservedObject var model: RemoteModel
    let tv: SavedTV
    @Binding var isPresented: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Customize keys for \(tv.name)").font(.headline)
            ForEach(ColorKey.allCases, id: \.self) { key in
                HStack(spacing: 12) {
                    Capsule().fill(key.color).frame(width: 30, height: 9)
                    Picker("\(key.rawValue.capitalized) key", selection: Binding(
                        get: { model.selected?.code(for: key) ?? tv.code(for: key) },
                        set: { model.setColorKey(key, code: $0) })) {
                        ForEach(KeyChoice.choices(for: tv.kind)) { Text($0.name).tag($0.code) }
                    }
                    Button("Test") { model.press(key) }.disabled(!model.isConnected)
                }
            }
            Text("Not every TV or app responds to every key. Use Test while something is playing.").font(.caption).foregroundStyle(.secondary)
            HStack {
                Spacer()
                Button("Done") { isPresented = false }.keyboardShortcut(.defaultAction)
            }
        }
        .padding(20)
        .frame(width: 420)
    }
}
