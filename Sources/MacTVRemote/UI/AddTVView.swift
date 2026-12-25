import SwiftUI

struct AddTVView: View {
    @ObservedObject var model: RemoteModel
    @Binding var isPresented: Bool
    @State private var picked: FoundTV?
    @State private var kind = TVKind.lg
    @State private var address = ""
    @State private var code = ""
    @FocusState private var isCodeFocused: Bool

    private var isValidAddress: Bool {
        let parts = address.trimmingCharacters(in: .whitespaces).split(separator: ".", omittingEmptySubsequences: false)
        return parts.count == 4 && parts.allSatisfy { UInt8($0) != nil }
    }

    var body: some View {
        VStack(spacing: 0) {
            Text("Add a TV").font(.headline).padding(14)
            Divider()
            HStack(spacing: 0) {
                pick.padding(20).frame(width: 300)
                Divider()
                pair.padding(20).frame(maxWidth: .infinity)
            }
        }
        .frame(width: 740, height: 480)
        .onAppear { model.search() }
        .onDisappear { model.cancelPairing() }
        .onChange(of: model.pairedCount) { _ in isPresented = false }
    }

    private func start(_ tv: FoundTV) {
        picked = tv
        code = ""
        model.pair(tv)
    }

    private var pick: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("1 · Pick your TV").font(.headline)
                Spacer()
                if model.isSearching {
                    ProgressView().controlSize(.small)
                } else {
                    Button("Search Again") { model.search() }.controlSize(.small)
                }
            }
            ScrollView {
                VStack(spacing: 8) {
                    ForEach(model.found) { tv in
                        Button { start(tv) } label: {
                            HStack(spacing: 10) {
                                Image(systemName: picked?.id == tv.id ? "largecircle.fill.circle" : "circle")
                                VStack(alignment: .leading) {
                                    Text(tv.name).fontWeight(.semibold).lineLimit(1)
                                    Text("\(tv.host) · \(model.pairedLabel(tv))").font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 0)
                            }
                            .padding(10)
                            .background(Color.white.opacity(picked?.id == tv.id ? 0.16 : 0.05), in: RoundedRectangle(cornerRadius: 10))
                            .contentShape(RoundedRectangle(cornerRadius: 10))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            Text("Not listed? Make sure the TV is on and on this Wi-Fi, or enter its IP address:").font(.caption).foregroundStyle(.secondary)
            Picker("Type", selection: $kind) {
                Text("Android / Google TV").tag(TVKind.android)
                Text("LG webOS").tag(TVKind.lg)
            }
            .pickerStyle(.segmented).labelsHidden()
            HStack {
                TextField("Such as 192.168.1.50", text: $address).textFieldStyle(.roundedBorder)
                Button("Use") {
                    let host = address.trimmingCharacters(in: .whitespaces)
                    start(model.found.first { $0.host == host && $0.kind == kind } ?? FoundTV(kind: kind, name: kind.label, host: host))
                }
                .disabled(!isValidAddress)
            }
        }
    }

    private var pair: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(picked?.kind == .android ? "2 · Enter the code on your TV" : "2 · Allow this Mac on your TV").font(.headline)
            Group {
                switch model.pairing {
                case .idle: message("hand.point.left", "Pick a TV to start.")
                case .working(let step):
                    HStack(spacing: 12) { ProgressView(); Text(step) }
                case .allowOnTV:
                    message("hand.tap", "Look at the TV and choose Allow or Yes with its own remote. You have 90 seconds.")
                case .enterCode(let wasWrong):
                    VStack(spacing: 12) {
                        TextField("6 characters", text: $code)
                            .font(.system(size: 28, weight: .semibold).monospaced())
                            .multilineTextAlignment(.center)
                            .textFieldStyle(.roundedBorder)
                            .frame(width: 220)
                            .focused($isCodeFocused)
                            .onAppear { isCodeFocused = true }
                            .onSubmit { submit() }
                        if wasWrong { Text("That doesn’t match the TV. Check the code and try again.").foregroundStyle(.orange) }
                    }
                case .failed(let reason): message("exclamationmark.triangle", reason)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 170)
            .background(Color.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 12))
            Spacer()
            Text("You only do this once. The Mac keeps the TV’s permission.").font(.caption).foregroundStyle(.secondary)
            HStack {
                Spacer()
                if let picked, case .failed = model.pairing { Button("Try Again") { start(picked) } }
                Button("Cancel", role: .cancel) { isPresented = false }.keyboardShortcut(.cancelAction)
                if case .enterCode = model.pairing {
                    Button("Pair") { submit() }.keyboardShortcut(.defaultAction).disabled(code.filter { !$0.isWhitespace }.count != 6)
                }
            }
        }
    }

    private func submit() { if let picked { model.submit(code: code, for: picked) } }

    private func message(_ icon: String, _ text: String) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon).font(.system(size: 28)).foregroundStyle(.secondary)
            Text(text).textSelection(.enabled)
        }
        .padding()
    }
}
