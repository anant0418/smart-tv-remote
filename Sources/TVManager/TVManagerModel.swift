import Combine
import Foundation

@MainActor
final class TVManagerModel: ObservableObject {
    enum Phase: Equatable { case needsADB, disconnected, connecting, waitingForApproval, connected }

    struct Activity: Equatable {
        var title: String
        /// nil when the size isn't known, such as for a folder or an install.
        var progress: Double?
    }

    @Published var phase: Phase = .disconnected
    @Published var host: String
    @Published var port = "5555"
    @Published var errorMessage: String?
    @Published var notice: String?
    @Published var activity: Activity?

    @Published var apps: [TVApp] = []
    @Published var locations: [String] = [TVDevice.internalStorage]
    @Published var directory = TVDevice.internalStorage
    @Published var files: [TVFile] = []
    @Published var info: TVInfo?
    @Published var screenshot: Data?

    private var runner: ADBRunner?
    private var device: TVDevice?
    private var connection: Task<Void, Never>?
    private var job: Task<Void, Never>?
    private let defaults: UserDefaults
    private static let adbPathKey = "TVManager.adbPath"
    private static let hostKey = "TVManager.lastHost"

    init(host: String?, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.host = host ?? defaults.string(forKey: Self.hostKey) ?? ""
        findADB()
    }

    var isBusy: Bool { activity != nil }

    // MARK: Setup

    func findADB() {
        runner = ADBRunner.locate(custom: defaults.string(forKey: Self.adbPathKey)).map { ADBRunner(executable: $0) }
        if runner == nil { phase = .needsADB } else if phase == .needsADB { phase = .disconnected }
    }

    func useADB(at url: URL) {
        guard ADBRunner.locate(custom: url.path)?.path == url.path else {
            errorMessage = "That file can't be run. Choose the file named adb inside the platform-tools folder."
            return
        }
        defaults.set(url.path, forKey: Self.adbPathKey)
        findADB()
    }

    // MARK: Connection

    func connect() {
        guard let runner else { return }
        let host = host.trimmingCharacters(in: .whitespaces)
        guard let port = Int(port.trimmingCharacters(in: .whitespaces)) else {
            errorMessage = "Enter a port number. Most TVs use 5555."
            return
        }
        connection?.cancel()
        phase = .connecting
        connection = Task {
            do {
                // A TV with wireless debugging announces its current port; otherwise use the one entered.
                let announced = await TVDevice.announcedPort(runner: runner, host: host)
                let device = try await TVDevice.connect(runner: runner, host: host, port: announced ?? port)
                try await waitUntilReady(device)
                try Task.checkCancellation()
                self.device = device
                defaults.set(host, forKey: Self.hostKey)
                phase = .connected
                await loadEverything()
            } catch {
                guard !Task.isCancelled else { return }
                phase = .disconnected
                errorMessage = Self.describe(error)
            }
        }
    }

    /// The TV asks once whether to trust this Mac. Gives the person two minutes to accept.
    private func waitUntilReady(_ device: TVDevice) async throws {
        for _ in 0..<120 {
            switch try await device.state() {
            case "device": return
            case "unauthorized", "authorizing", "connecting": phase = .waitingForApproval
            case nil, "offline":
                // adb drops a connection that failed to authenticate, so ask again.
                _ = try await device.runner.run(["connect", device.serial])
            default: break
            }
            try await Task.sleep(nanoseconds: 1_000_000_000)
            try Task.checkCancellation()
        }
        throw ADBError.unauthorized
    }

    func cancelConnection() {
        connection?.cancel()
        phase = .disconnected
    }

    func pair(port: String, code: String) {
        guard let runner else { return }
        let host = host.trimmingCharacters(in: .whitespaces)
        phase = .connecting
        connection = Task {
            do {
                try await TVDevice.pair(runner: runner, host: host, port: Int(port.trimmingCharacters(in: .whitespaces)) ?? 0,
                                        code: code.filter { !$0.isWhitespace })
                guard !Task.isCancelled else { return }
                connect()
            } catch {
                guard !Task.isCancelled else { return }
                phase = .disconnected
                errorMessage = Self.describe(error)
            }
        }
    }

    func disconnect() {
        job?.cancel()
        connection?.cancel()
        let old = device
        reset()
        Task { await old?.disconnect() }
    }

    private func reset() {
        device = nil
        phase = .disconnected
        apps = []; files = []; info = nil; screenshot = nil; notice = nil
        directory = TVDevice.internalStorage
        locations = [TVDevice.internalStorage]
    }

    // MARK: Loading

    private func loadEverything() async {
        await loadApps()
        await loadLocations()
        await loadFiles()
        await loadInfo()
    }

    func loadApps() async { await attempt { self.apps = try await $0.apps() } }
    func loadLocations() async { await attempt { self.locations = try await $0.storageLocations() } }
    func loadInfo() async { await attempt { self.info = try await $0.info() } }

    func loadFiles() async {
        let wanted = directory
        await attempt {
            let loaded = try await $0.files(in: wanted)
            // Ignore a slow answer for a folder the person has already left.
            if self.directory == wanted { self.files = loaded }
        }
    }

    func go(to path: String) {
        directory = path
        files = []
        Task { await loadFiles() }
    }

    var canGoUp: Bool { !locations.contains(directory) }
    func goUp() { if canGoUp { go(to: (directory as NSString).deletingLastPathComponent) } }

    // MARK: Actions

    func open(_ app: TVApp) { Task { await attempt { try await $0.open(app) } } }

    func forceStop(_ app: TVApp) {
        Task { await attempt { try await $0.forceStop(app); self.notice = "Stopped \(app.name)." } }
    }

    func uninstall(_ app: TVApp) {
        start("Uninstalling \(app.name)…") {
            try await $0.uninstall(app)
            self.notice = "Uninstalled \(app.name)."
            await self.loadApps()
        }
    }

    func install(_ urls: [URL]) {
        let apks = urls.filter { $0.pathExtension.lowercased() == "apk" }
        guard !apks.isEmpty else { errorMessage = "Choose a file that ends in .apk."; return }
        start("Installing…") { device in
            for apk in apks {
                self.activity = Activity(title: "Installing \(apk.lastPathComponent)…")
                try await device.install(apk)
            }
            self.notice = apks.count == 1 ? "Installed \(apks[0].lastPathComponent)." : "Installed \(apks.count) apps."
            await self.loadApps()
        }
    }

    func upload(_ urls: [URL]) {
        let target = directory
        guard !urls.isEmpty else { return }
        start("Sending…") { device in
            for url in urls {
                self.activity = Activity(title: "Sending \(url.lastPathComponent)…")
                _ = try await device.upload(url, to: target, progress: { self.reportProgress($0) })
            }
            self.notice = urls.count == 1 ? "Sent \(urls[0].lastPathComponent) to the TV." : "Sent \(urls.count) items to the TV."
            await self.loadFiles()
        }
    }

    func download(_ file: TVFile, to folder: URL) {
        start("Copying \(file.name)…") {
            let saved = try await $0.download(file, to: folder, progress: { self.reportProgress($0) })
            self.notice = "Saved \(saved.lastPathComponent) in \(folder.lastPathComponent)."
        }
    }

    func takeScreenshot() {
        start("Taking a screenshot…") { self.screenshot = try await $0.screenshot() }
    }

    func restart() {
        start("Restarting the TV…") {
            try await $0.restart()
            self.reset()
        }
    }

    func cancelJob() { job?.cancel() }

    private nonisolated func reportProgress(_ value: Double) {
        Task { @MainActor in if self.activity != nil { self.activity?.progress = value } }
    }

    // MARK: Helpers

    /// Runs one long job at a time, with a title and a Cancel button.
    private func start(_ title: String, _ work: @escaping @MainActor (TVDevice) async throws -> Void) {
        guard !isBusy else { errorMessage = "Wait for the current job to finish, or cancel it."; return }
        notice = nil
        activity = Activity(title: title)
        job = Task {
            await attempt(work)
            activity = nil
        }
    }

    private func attempt(_ work: @MainActor (TVDevice) async throws -> Void) async {
        guard let device else { return }
        do { try await work(device) } catch {
            guard !(error is CancellationError), !Task.isCancelled else { return }
            if case ADBError.disconnected = error { reset() }
            errorMessage = Self.describe(error)
        }
    }

    private static func describe(_ error: Error) -> String {
        (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
    }
}
