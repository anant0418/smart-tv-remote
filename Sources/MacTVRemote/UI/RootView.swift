import SwiftUI
import TVManager

struct RootView: View {
    @ObservedObject var model: RemoteModel
    @Binding var isCollapsed: Bool
    @State private var isAdding = false
    @State private var renaming: SavedTV?
    @State private var newName = ""
    @State private var removing: SavedTV?

    var body: some View {
        HStack(spacing: 0) {
            sidebar
            Divider()
            content.frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(minWidth: 860, minHeight: 640)
        .background(background)
        .ignoresSafeArea()
        .preferredColorScheme(.dark)
        .sheet(isPresented: $isAdding) { AddTVView(model: model, isPresented: $isAdding) }
        .alert("Rename TV", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Name", text: $newName)
            Button("Rename") { if let renaming { model.rename(renaming.id, to: newName) } }
            Button("Cancel", role: .cancel) {}
        }
        .confirmationDialog("Remove \(removing?.name ?? "this TV")?",
                            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            presenting: removing) { tv in
            Button("Remove", role: .destructive) { model.remove(tv.id) }
        } message: { _ in
            Text("You’ll need to pair again to use it.")
        }
        .alert("The TV didn’t do that", isPresented: Binding(get: { model.problem != nil }, set: { if !$0 { model.problem = nil } })) {
            Button("OK") {}
        } message: {
            Text(model.problem ?? "")
        }
        .onAppear { if model.tvs.isEmpty { isAdding = true } }
    }

    /// Whatever is behind the window shows through, blurred. The tint keeps text readable over a bright desktop.
    private var background: some View {
        ZStack {
            WindowGlass()
            Color(red: 0.08, green: 0.09, blue: 0.14).opacity(0.38)
        }
    }

    // MARK: Sidebar

    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 4) {
            // Leaves room for the window's own buttons.
            HStack {
                Spacer()
                Button { isCollapsed.toggle() } label: { Image(systemName: "sidebar.left") }
                    .buttonStyle(.plain)
                    .accessibilityLabel(isCollapsed ? "Show sidebar" : "Hide sidebar")
                if isCollapsed { Spacer() }
            }
            .padding(.top, isCollapsed ? 40 : 14)
            .padding(.bottom, 14)
            if !isCollapsed {
                Text("MY TVS").font(.caption.weight(.semibold)).foregroundStyle(.secondary).padding(.horizontal, 8)
            }
            ForEach(model.tvs) { tv in
                row(icon: "tv", title: tv.name, detail: detail(tv), isSelected: tv.id == model.selectedID) { model.select(tv.id) }
                    .contextMenu {
                        Button("Rename…") { newName = tv.name; renaming = tv }
                        Button("Remove…", role: .destructive) { removing = tv }
                    }
            }
            row(icon: "plus", title: "Add a TV…", detail: nil, isSelected: false) { isAdding = true }
            Spacer()
        }
        .padding(12)
        .frame(width: isCollapsed ? 88 : 236)
        .background(Color.white.opacity(0.06))
    }

    private func detail(_ tv: SavedTV) -> String {
        guard tv.id == model.selectedID else { return tv.kind.label }
        switch model.status {
        case .connected: return "\(tv.kind.label) · Connected"
        case .connecting: return "\(tv.kind.label) · Connecting"
        case .needsPairing: return "\(tv.kind.label) · Pair again"
        case .idle, .waiting: return "\(tv.kind.label) · Not connected"
        }
    }

    private func row(icon: String, title: String, detail: String?, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon).frame(width: 20)
                if !isCollapsed {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(title).fontWeight(isSelected ? .semibold : .regular).lineLimit(1)
                        if let detail { Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                    }
                    Spacer(minLength: 0)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(10)
            .background(isSelected ? Color.accentColor.opacity(0.6) : Color.clear, in: RoundedRectangle(cornerRadius: 12))
            .contentShape(RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
        .help(title)
        .accessibilityLabel([title, detail].compactMap { $0 }.joined(separator: ", "))
    }

    // MARK: Content

    @ViewBuilder private var content: some View {
        if let tv = model.selected {
            VStack(spacing: 16) {
                header(tv)
                switch model.tab {
                case .trackpad: TrackpadView(model: model, tv: tv)
                case .remote: RemoteView(model: model, tv: tv)
                case .manage:
                    if tv.kind == .android {
                        TVManagerView(tvName: tv.name, host: tv.host).id(tv.host)
                    } else {
                        LGAppsView(model: model)
                    }
                }
            }
            .padding(EdgeInsets(top: 22, leading: 20, bottom: 20, trailing: 24))
        } else {
            VStack(spacing: 14) {
                Image(systemName: "tv").font(.system(size: 44)).foregroundStyle(.secondary)
                Text("Add your first TV").font(.title2)
                Button("Add a TV…") { isAdding = true }.buttonStyle(.pill(width: nil, height: 36, tint: .accentColor))
            }
        }
    }

    private func header(_ tv: SavedTV) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(tv.name).font(.title2.bold()).lineLimit(1)
                statusLine(tv).font(.caption)
            }
            Spacer()
            Picker("Section", selection: $model.tab) {
                Text("Trackpad").tag(RemoteModel.Tab.trackpad)
                Text("Remote").tag(RemoteModel.Tab.remote)
                Text(tv.kind == .android ? "Apps & Files" : "Apps").tag(RemoteModel.Tab.manage)
            }
            .pickerStyle(.segmented).labelsHidden().frame(width: 260)
            Button("Input") { model.press(.input) }.buttonStyle(.pill(width: nil, height: 36)).disabled(!model.isConnected)
            Button("Settings") { model.press(.settings) }.buttonStyle(.pill(width: nil, height: 36)).disabled(!model.isConnected)
            Button { model.power() } label: { Image(systemName: "power").fontWeight(.bold) }
                .buttonStyle(GlassButtonStyle(shape: Circle(), width: 38, height: 38, tint: Color.red.opacity(0.7)))
                .accessibilityLabel("Power")
        }
    }

    @ViewBuilder private func statusLine(_ tv: SavedTV) -> some View {
        switch model.status {
        case .connected: Text("\(Text("●").foregroundColor(.green)) Connected · \(tv.host)")
        case .connecting: Text("Connecting to \(tv.host)…")
        case .idle: Text("Not connected")
        case .waiting(let reason): Text(reason).foregroundStyle(.orange).lineLimit(3)
        case .needsPairing:
            HStack {
                Text("The TV doesn’t recognise this Mac.").foregroundStyle(.orange)
                Button("Pair Again…") { isAdding = true }
                Button("Try Again") { model.reconnect() }
            }
        }
    }
}

private struct LGAppsView: View {
    @ObservedObject var model: RemoteModel
    @State private var search = ""

    private var shown: [LGApp] {
        search.isEmpty ? model.lgApps : model.lgApps.filter { $0.name.localizedCaseInsensitiveContains(search) }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                TextField("Search apps", text: $search).textFieldStyle(.roundedBorder)
                Button("Refresh") { model.loadLGApps() }
            }
            List(shown) { app in
                HStack {
                    Text(app.name)
                    Spacer()
                    Button("Open") { model.open(app) }
                }
            }
            Text("LG TVs let the Mac open apps, but not install them, copy files or take screenshots.")
                .font(.caption).foregroundStyle(.secondary)
        }
        .disabled(!model.isConnected)
        .task(id: model.isConnected) { if model.isConnected { model.loadLGApps() } }
    }
}
