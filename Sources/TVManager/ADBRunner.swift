import Foundation

struct ADBOutput {
    var status: Int32
    var stdout: Data
    var stderr: String
    var text: String { String(decoding: stdout, as: UTF8.self) }
    /// adb reports some failures on stdout and some on stderr.
    var combined: String {
        [text, stderr].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }.joined(separator: "\n")
    }
}

enum ADBError: LocalizedError, Equatable {
    case notInstalled
    case disconnected
    case unauthorized
    case timedOut
    case failed(String)

    var errorDescription: String? {
        switch self {
        case .notInstalled: return "The adb tool wasn't found on this Mac."
        case .disconnected: return "The TV is no longer connected. Check that it's on, then connect again."
        case .unauthorized: return "The TV hasn't allowed this Mac yet. Accept the debugging prompt on the TV."
        case .timedOut: return "The TV didn't answer in time."
        case .failed(let message): return message
        }
    }
}

/// Runs the adb command line tool.
///
/// Output goes to temporary files, not pipes: the first adb command starts a background
/// server that can inherit a pipe and keep it open, which would make a pipe read hang.
struct ADBRunner {
    let executable: URL

    /// Lets a cancelled task stop a process, whether or not it has started yet.
    private final class Handle: @unchecked Sendable {
        private let lock = NSLock()
        private var process: Process?
        private var stopped = false
        private var expired = false

        var didExpire: Bool { lock.lock(); defer { lock.unlock() }; return expired }

        func start(_ newProcess: Process) throws {
            lock.lock(); defer { lock.unlock() }
            if stopped { throw CancellationError() }
            try newProcess.run()
            process = newProcess
        }

        func stop(expired: Bool = false) {
            lock.lock(); defer { lock.unlock() }
            stopped = true
            if let process, process.isRunning {
                self.expired = expired
                process.terminate()
            }
        }
    }

    func run(_ arguments: [String], timeout: TimeInterval? = 20) async throws -> ADBOutput {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("tvmanager-" + UUID().uuidString)
        let outURL = base.appendingPathExtension("out"), errURL = base.appendingPathExtension("err")
        for url in [outURL, errURL] {
            FileManager.default.createFile(atPath: url.path, contents: nil, attributes: [.posixPermissions: 0o600])
        }
        defer { for url in [outURL, errURL] { try? FileManager.default.removeItem(at: url) } }

        let out = try FileHandle(forWritingTo: outURL), err = try FileHandle(forWritingTo: errURL)
        defer { try? out.close(); try? err.close() }

        let process = Process()
        process.executableURL = executable
        process.arguments = arguments
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = out
        process.standardError = err

        let handle = Handle()
        let timer = timeout.map { seconds in
            Task {
                try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
                handle.stop(expired: true)
            }
        }
        defer { timer?.cancel() }

        let status: Int32 = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                process.terminationHandler = { continuation.resume(returning: $0.terminationStatus) }
                do { try handle.start(process) } catch {
                    process.terminationHandler = nil
                    continuation.resume(throwing: error)
                }
            }
        } onCancel: { handle.stop() }

        if handle.didExpire { throw ADBError.timedOut }
        try Task.checkCancellation()
        return ADBOutput(status: status,
                         stdout: (try? Data(contentsOf: outURL)) ?? Data(),
                         stderr: (try? String(contentsOf: errURL, encoding: .utf8)) ?? "")
    }

    /// Looks for adb in the app itself, then in the usual install locations.
    static func locate(custom: String? = nil) -> URL? {
        let home = FileManager.default.homeDirectoryForCurrentUser.path
        let paths = [custom,
                     Bundle.main.resourceURL?.appendingPathComponent("adb").path,
                     home + "/Library/Android/sdk/platform-tools/adb",
                     "/opt/homebrew/bin/adb",
                     "/usr/local/bin/adb"].compactMap { $0 }
        return paths.first { path in
            var isDirectory: ObjCBool = false
            return FileManager.default.fileExists(atPath: path, isDirectory: &isDirectory)
                && !isDirectory.boolValue && FileManager.default.isExecutableFile(atPath: path)
        }.map { URL(fileURLWithPath: $0) }
    }
}
