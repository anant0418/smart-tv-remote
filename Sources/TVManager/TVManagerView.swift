import AppKit
import SwiftUI

/// App management, file transfer and device tools for one Android TV.
///
/// Give it a new `.id(host)` when the selected TV changes.
public struct TVManagerView: View {
    private enum Tab: String, CaseIterable { case apps = "Apps", files = "Files", device = "Device" }

    @StateObject private var model: TVManagerModel
    @State private var tab = Tab.apps
    private let tvName: String?
    private let hasFixedHost: Bool

    /// - Parameters:
    ///   - tvName: Shown in the header.
    ///   - host: The TV's IP address. Leave it nil to let the person type one.
    public init(tvName: String? = nil, host: String? = nil) {
        self.tvName = tvName
        hasFixedHost = host != nil
        _model = StateObject(wrappedValue: TVManagerModel(host: host))
    }

    public var body: some View {
        VStack(spacing: 0) {
            switch model.phase {
            case .needsADB: ADBSetupView(model: model)
            case .disconnected: ConnectView(model: model, hasFixedHost: hasFixedHost)
            case .connecting: waiting("Connecting to the TV…", detail: nil)
            case .waitingForApproval:
                waiting("Look at your TV", detail: "Choose “Always allow from this computer”, then Allow.")
            case .connected: connected
            }
        }
        .frame(minWidth: 560, minHeight: 440)
        .alert("Something went wrong", isPresented: Binding(get: { model.errorMessage != nil }, set: { if !$0 { model.errorMessage = nil } })) {
            Button("OK") {}
        } message: {
            Text(model.errorMessage ?? "")
        }
    }

    private func waiting(_ title: String, detail: String?) -> some View {
        VStack(spacing: 12) {
            ProgressView()
            Text(title).font(.title3)
            if let detail { Text(detail).foregroundStyle(.secondary) }
            Button("Cancel") { model.cancelConnection() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var connected: some View {
        VStack(spacing: 0) {
            HStack {
                VStack(alignment: .leading) {
                    Text(tvName ?? model.info?.model ?? "Android TV").font(.headline)
                    Text("Connected to \(model.host)").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Picker("Section", selection: $tab) {
                    ForEach(Tab.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented).labelsHidden().frame(width: 240)
                Spacer()
                Button("Disconnect") { model.disconnect() }
            }
            .padding()
            Divider()
            Group {
                switch tab {
                case .apps: AppsView(model: model)
                case .files: FilesView(model: model)
                case .device: DeviceView(model: model)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            statusBar
        }
    }

    @ViewBuilder private var statusBar: some View {
        if let activity = model.activity {
            Divider()
            HStack(spacing: 12) {
                Text(activity.title).lineLimit(1)
                if let progress = activity.progress {
                    ProgressView(value: progress)
                    Text(progress.formatted(.percent.precision(.fractionLength(0)))).monospacedDigit()
                } else {
                    ProgressView().controlSize(.small)
                    Spacer()
                }
                Button("Cancel") { model.cancelJob() }
            }
            .padding(10)
        } else if let notice = model.notice {
            Divider()
            HStack {
                Text(notice).lineLimit(1)
                Spacer()
                Button("Dismiss") { model.notice = nil }
            }
            .padding(10)
        }
    }
}

// MARK: - Setup

private struct ADBSetupView: View {
    @ObservedObject var model: TVManagerModel

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Install Google’s adb tool").font(.title2)
            Text("Managing apps and files uses adb, which isn’t on this Mac yet. If you have Homebrew, run this in Terminal:")
            Text("brew install --cask android-platform-tools")
                .font(.body.monospaced()).textSelection(.enabled)
            Text("Or download SDK Platform-Tools from developer.android.com, unzip it, and choose the adb file.")
            HStack {
                Button("Check Again") { model.findADB() }.keyboardShortcut(.defaultAction)
                Button("Choose adb…") {
                    if let url = chooseFiles(message: "Choose the adb file", multiple: false).first { model.useADB(at: url) }
                }
            }
        }
        .frame(maxWidth: 460, maxHeight: .infinity)
        .padding()
    }
}

private struct ConnectView: View {
    @ObservedObject var model: TVManagerModel
    let hasFixedHost: Bool
    @State private var pairingPort = ""
    @State private var pairingCode = ""

    var body: some View {
        Form {
            Section("Turn on debugging on the TV, once") {
                Text("1. In Settings, open System, then About, and press OK on “Android TV OS build” 7 times.")
                Text("2. Go back to System and open Developer options.")
                Text("3. Turn on USB debugging. If you see Wireless debugging or Network debugging, turn that on too.")
            }
            Section("Connect") {
                if !hasFixedHost { TextField("TV’s IP address", text: $model.host) }
                TextField("Port", text: $model.port)
                Button("Connect") { model.connect() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(model.host.isEmpty)
            }
            Section("If your TV has Wireless debugging") {
                Text("Pair first: open Wireless debugging on the TV, choose “Pair device with pairing code”, and enter what it shows.")
                    .foregroundStyle(.secondary)
                TextField("Pairing port", text: $pairingPort)
                TextField("6-digit code", text: $pairingCode)
                Button("Pair and Connect") { model.pair(port: pairingPort, code: pairingCode) }
                    .disabled(model.host.isEmpty || pairingPort.isEmpty || pairingCode.isEmpty)
            }
        }
        .formStyle(.grouped)
    }
}

// MARK: - Apps

private struct AppsView: View {
    @ObservedObject var model: TVManagerModel
    @State private var search = ""
    @State private var showSystem = false
    @State private var toUninstall: TVApp?

    private var shown: [TVApp] {
        model.apps.filter { app in
            (showSystem || app.isUserApp) && (search.isEmpty
                || app.name.localizedCaseInsensitiveContains(search)
                || app.package.localizedCaseInsensitiveContains(search))
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                TextField("Search apps", text: $search).textFieldStyle(.roundedBorder)
                Toggle("Built-in apps", isOn: $showSystem)
                Button("Refresh") { Task { await model.loadApps() } }
                Button("Install APK…") {
                    let urls = chooseFiles(message: "Choose the APK files to install", multiple: true)
                    if !urls.isEmpty { model.install(urls) }
                }
                .disabled(model.isBusy)
            }
            .padding(10)
            List(shown) { app in
                HStack {
                    VStack(alignment: .leading) {
                        Text(app.isDisabled ? "\(app.name) (disabled)" : app.name)
                        Text(app.package).font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Open") { model.open(app) }.disabled(app.isDisabled)
                    Button("Force Stop") { model.forceStop(app) }
                    if app.isUserApp {
                        Button("Uninstall", role: .destructive) { toUninstall = app }.disabled(model.isBusy)
                    }
                }
            }
            .dropDestination(for: URL.self) { urls, _ in
                model.install(urls)
                return true
            }
        }
        .confirmationDialog("Uninstall \(toUninstall?.name ?? "this app")?",
                            isPresented: Binding(get: { toUninstall != nil }, set: { if !$0 { toUninstall = nil } }),
                            presenting: toUninstall) { app in
            Button("Uninstall", role: .destructive) { model.uninstall(app) }
        } message: { app in
            Text("This removes \(app.package) and its data from the TV.")
        }
    }
}

// MARK: - Files

private struct FilesView: View {
    @ObservedObject var model: TVManagerModel

    private func label(for location: String) -> String {
        location == TVDevice.internalStorage ? "Internal storage" : "Drive " + (location as NSString).lastPathComponent
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button { model.goUp() } label: { Image(systemName: "chevron.up") }
                    .disabled(!model.canGoUp)
                    .accessibilityLabel("Go to the enclosing folder")
                Menu("Storage") {
                    ForEach(model.locations, id: \.self) { location in
                        Button(label(for: location)) { model.go(to: location) }
                    }
                }
                .fixedSize()
                Text(model.directory).lineLimit(1).truncationMode(.head).foregroundStyle(.secondary)
                Spacer()
                Button("Refresh") { Task { await model.loadLocations(); await model.loadFiles() } }
                Button("Send Files…") {
                    let urls = chooseFiles(message: "Choose what to send to the TV", multiple: true, folders: true)
                    if !urls.isEmpty { model.upload(urls) }
                }
                .disabled(model.isBusy)
            }
            .padding(10)
            List(model.files) { file in
                HStack {
                    Image(systemName: file.isDirectory ? "folder.fill" : "doc")
                    if file.isDirectory {
                        Button(file.name) { model.go(to: file.path) }.buttonStyle(.plain)
                    } else {
                        Text(file.name)
                    }
                    Spacer()
                    if !file.isDirectory {
                        Text(file.size.formatted(.byteCount(style: .file))).foregroundStyle(.secondary)
                    }
                    Text(file.modified.formatted(date: .abbreviated, time: .omitted)).foregroundStyle(.secondary)
                    Button("Copy to Mac…") {
                        if let folder = chooseFolder(message: "Choose where to save \(file.name)") {
                            model.download(file, to: folder)
                        }
                    }
                    .disabled(model.isBusy)
                }
            }
            .overlay { if model.files.isEmpty { Text("Nothing here. Drop files to send them.").foregroundStyle(.secondary) } }
            .dropDestination(for: URL.self) { urls, _ in
                model.upload(urls)
                return true
            }
        }
    }
}

// MARK: - Device

private struct DeviceView: View {
    @ObservedObject var model: TVManagerModel
    @State private var confirmRestart = false

    private func bytes(_ available: Int64, of total: Int64) -> String {
        "\(available.formatted(.byteCount(style: .file))) free of \(total.formatted(.byteCount(style: .file)))"
    }

    private func used(_ available: Int64, of total: Int64) -> Double {
        total > 0 ? Double(total - available) / Double(total) : 0
    }

    var body: some View {
        Form {
            if let info = model.info {
                Section("About") {
                    LabeledContent("Model", value: "\(info.manufacturer) \(info.model)")
                    LabeledContent("Android", value: "\(info.androidVersion) (API \(info.apiLevel))")
                    LabeledContent("Resolution", value: info.resolution)
                    LabeledContent("On for", value: Duration.seconds(info.uptime).formatted(.units(allowed: [.days, .hours, .minutes], width: .wide)))
                }
                Section("Storage and memory") {
                    LabeledContent("Storage", value: bytes(info.storageAvailable, of: info.storageTotal))
                    ProgressView(value: used(info.storageAvailable, of: info.storageTotal))
                    LabeledContent("Memory", value: bytes(info.memoryAvailable, of: info.memoryTotal))
                    ProgressView(value: used(info.memoryAvailable, of: info.memoryTotal))
                }
            }
            Section("Tools") {
                HStack {
                    Button("Take Screenshot") { model.takeScreenshot() }.disabled(model.isBusy)
                    Button("Restart TV…") { confirmRestart = true }.disabled(model.isBusy)
                    Button("Refresh") { Task { await model.loadInfo() } }
                }
                if let data = model.screenshot, let image = NSImage(data: data) {
                    Image(nsImage: image).resizable().scaledToFit().frame(maxHeight: 320)
                    Button("Save Screenshot…") { save(data) }
                    Text("Protected video, such as Netflix, shows as black.").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .formStyle(.grouped)
        .confirmationDialog("Restart the TV?", isPresented: $confirmRestart) {
            Button("Restart") { model.restart() }
        } message: {
            Text("This stops whatever is playing. You’ll need to connect again when the TV is back on.")
        }
    }

    private func save(_ data: Data) {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = "TV screenshot.png"
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do { try data.write(to: url, options: .atomic) } catch { model.errorMessage = error.localizedDescription }
    }
}

// MARK: - Panels

@MainActor
private func chooseFiles(message: String, multiple: Bool, folders: Bool = false) -> [URL] {
    let panel = NSOpenPanel()
    panel.message = message
    panel.allowsMultipleSelection = multiple
    panel.canChooseDirectories = folders
    return panel.runModal() == .OK ? panel.urls : []
}

@MainActor
private func chooseFolder(message: String) -> URL? {
    let panel = NSOpenPanel()
    panel.message = message
    panel.canChooseFiles = false
    panel.canChooseDirectories = true
    panel.canCreateDirectories = true
    return panel.runModal() == .OK ? panel.url : nil
}
