import AppKit
import Combine
import CryptoKit
import Foundation

/// Gets new versions of the app from its GitHub releases.
@MainActor
final class Updater: ObservableObject {
    struct Notice: Equatable { var title: String, message: String, canInstall = false }

    @Published var alert: Notice?
    @Published private(set) var isWorking = false
    @Published private var available: Release?
    @Published private var isInstalling = false

    private var current: String { Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0" }

    var menuTitle: String {
        if isInstalling { return "Updating…" }
        if isWorking { return "Checking for Updates…" }
        return available.map { "Update to \($0.version)…" } ?? "Check for Updates…"
    }

    private enum UpdateError: LocalizedError {
        case message(String)
        var errorDescription: String? { if case .message(let text) = self { return text } else { return nil } }
    }

    private func fetch() async throws -> Release? {
        var request = URLRequest(url: Release.latest, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        // 404 means nothing has been published yet.
        if status == 404 { return nil }
        guard status == 200, let release = Release.parse(data) else { throw UpdateError.message("GitHub didn’t give a usable answer. Try again later.") }
        return Release.isNewer(release.version, than: current) ? release : nil
    }

    /// Runs when the app opens. It only changes the menu, so it never interrupts.
    func checkQuietly() async { available = try? await fetch() }

    func check() {
        guard !isWorking else { return }
        isWorking = true
        Task {
            defer { isWorking = false }
            do {
                available = try await fetch()
                if let available {
                    alert = Notice(title: "Version \(available.version) is available", message: "You have \(current). Your TVs stay paired.", canInstall: true)
                } else {
                    alert = Notice(title: "You’re up to date", message: "Mac TV Remote \(current) is the newest version.")
                }
            } catch { alert = Notice(title: "Couldn’t check for updates", message: error.localizedDescription) }
        }
    }

    func install() {
        guard let release = available, !isWorking else { return }
        isWorking = true
        isInstalling = true
        Task {
            do {
                let app = Bundle.main.bundleURL
                try await Self.replace(app, with: release)
                Self.reopen(app)
            } catch {
                alert = Notice(title: "Couldn’t update", message: error.localizedDescription + " Your current version still works.")
            }
            isInstalling = false
            isWorking = false
        }
    }

    private nonisolated static func replace(_ app: URL, with release: Release) async throws {
        guard app.pathExtension == "app", !app.path.contains("/AppTranslocation/") else {
            throw UpdateError.message("Move Mac TV Remote to the Applications folder, open it from there, and try again.")
        }
        let (file, response) = try await URLSession.shared.download(from: release.download)
        // A folder on the same disk as the app, so the swap is a single move.
        let work = try FileManager.default.url(for: .itemReplacementDirectory, in: .userDomainMask, appropriateFor: app, create: true)
        defer {
            try? FileManager.default.removeItem(at: file)
            try? FileManager.default.removeItem(at: work)
        }
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw UpdateError.message("The download failed.") }
        let hash = SHA256.hash(data: try Data(contentsOf: file)).map { String(format: "%02x", $0) }.joined()
        guard hash == release.sha256 else { throw UpdateError.message("The download was damaged.") }

        try run("/usr/bin/ditto", ["-x", "-k", file.path, work.path])
        let new = work.appendingPathComponent("Mac TV Remote.app")
        guard let bundle = Bundle(url: new), bundle.bundleIdentifier == Bundle.main.bundleIdentifier,
              bundle.infoDictionary?["CFBundleShortVersionString"] as? String == release.version else {
            throw UpdateError.message("The download isn’t the version it should be.")
        }
        try run("/usr/bin/codesign", ["--verify", "--deep", "--strict", new.path])
        _ = try FileManager.default.replaceItemAt(app, withItemAt: new)
    }

    private nonisolated static func run(_ tool: String, _ arguments: [String]) throws {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: tool)
        process.arguments = arguments
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { throw UpdateError.message("The new version couldn’t be opened.") }
    }

    /// Waits for this copy to quit, then opens the new one.
    private static func reopen(_ app: URL) {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/sh")
        process.arguments = ["-c", "while kill -0 \"$1\" 2>/dev/null; do sleep 0.2; done; open \"$2\"", "sh",
                             String(ProcessInfo.processInfo.processIdentifier), app.path]
        try? process.run()
        NSApp.terminate(nil)
    }
}
