import Foundation

struct TVApp: Identifiable, Hashable {
    var package: String
    var isUserApp: Bool
    var isDisabled: Bool
    var id: String { package }
    var name: String { TVApp.displayName(for: package) }

    /// adb can't read an app's real title, so well-known apps are named here
    /// and the rest get a readable form of their package name.
    static func displayName(for package: String) -> String {
        if let known = knownNames[package] { return known }
        let skip: Set<String> = ["com", "org", "net", "tv", "android", "androidtv", "app", "google", "apps", "leanback", "atv", "ninja", "client"]
        let parts = package.split(separator: ".").map(String.init)
        let word = parts.last { !skip.contains($0.lowercased()) } ?? parts.last ?? package
        return word.replacingOccurrences(of: "_", with: " ").capitalized
    }

    private static let knownNames = [
        "com.google.android.youtube.tv": "YouTube",
        "com.google.android.youtube.tvmusic": "YouTube Music",
        "com.netflix.ninja": "Netflix",
        "com.amazon.amazonvideo.livingroom": "Prime Video",
        "com.disney.disneyplus": "Disney+",
        "com.spotify.tv.android": "Spotify",
        "com.plexapp.android": "Plex",
        "org.videolan.vlc": "VLC",
        "org.xbmc.kodi": "Kodi",
        "com.apple.atve.androidtv.appletv": "Apple TV",
        "com.android.vending": "Google Play Store",
        "com.android.tv.settings": "Settings"
    ]
}

struct TVFile: Identifiable, Hashable {
    var name: String
    var path: String
    var isDirectory: Bool
    var size: Int64
    var modified: Date
    var id: String { path }
}

struct TVInfo: Equatable {
    var model = "", manufacturer = "", androidVersion = "", apiLevel = "", resolution = ""
    var memoryTotal: Int64 = 0, memoryAvailable: Int64 = 0
    var storageTotal: Int64 = 0, storageAvailable: Int64 = 0
    var uptime: TimeInterval = 0
}

/// One Android TV, reached over network debugging.
struct TVDevice {
    let runner: ADBRunner
    let serial: String

    // MARK: Connecting

    static func isValidHost(_ host: String) -> Bool {
        host.range(of: #"^[A-Za-z0-9][A-Za-z0-9.\-]*$"#, options: .regularExpression) != nil
    }

    static func connect(runner: ADBRunner, host: String, port: Int) async throws -> TVDevice {
        guard isValidHost(host), (1...65535).contains(port) else {
            throw ADBError.failed("Enter the TV's IP address, such as 192.168.1.20, and a port.")
        }
        _ = try await runner.run(["start-server"])
        let serial = "\(host):\(port)"
        let result = try await runner.run(["connect", serial])
        let text = result.combined.lowercased()
        // "failed to authenticate" means the prompt is on the TV's screen; the caller polls state().
        guard text.contains("connected to") || text.contains("failed to authenticate") else {
            throw ADBError.failed(result.combined.isEmpty ? "Couldn't reach the TV." : result.combined)
        }
        return TVDevice(runner: runner, serial: serial)
    }

    static func pair(runner: ADBRunner, host: String, port: Int, code: String) async throws {
        guard isValidHost(host), (1...65535).contains(port) else {
            throw ADBError.failed("Enter the pairing port shown on the TV.")
        }
        guard code.range(of: #"^[0-9]{6}$"#, options: .regularExpression) != nil else {
            throw ADBError.failed("The pairing code has 6 digits.")
        }
        _ = try await runner.run(["start-server"])
        let result = try await runner.run(["pair", "\(host):\(port)", code])
        guard result.combined.lowercased().contains("successfully paired") else {
            throw ADBError.failed("Pairing didn't work. Check the port and code on the TV: both change each time.\n" + result.combined)
        }
    }

    /// Newer TVs use a changing port for wireless debugging and announce it on the network.
    static func announcedPort(runner: ADBRunner, host: String) async -> Int? {
        guard let result = try? await runner.run(["mdns", "services"], timeout: 6) else { return nil }
        return parseAnnouncedPort(result.text, host: host)
    }

    static func parseAnnouncedPort(_ text: String, host: String) -> Int? {
        for line in text.split(whereSeparator: \.isNewline) where line.contains("_adb-tls-connect._tcp") {
            guard let address = line.split(whereSeparator: \.isWhitespace).last,
                  let colon = address.lastIndex(of: ":"), address[..<colon] == host else { continue }
            return Int(address[address.index(after: colon)...])
        }
        return nil
    }

    /// "device" when ready, "unauthorized" while the TV shows its prompt, nil when gone.
    func state() async throws -> String? {
        Self.parseState(try await runner.run(["devices"]).text, serial: serial)
    }

    static func parseState(_ text: String, serial: String) -> String? {
        for line in text.split(whereSeparator: \.isNewline) {
            let parts = line.split(whereSeparator: \.isWhitespace)
            if parts.count >= 2, parts[0] == serial { return String(parts[1]) }
        }
        return nil
    }

    func disconnect() async { _ = try? await runner.run(["disconnect", serial], timeout: 5) }

    // MARK: Running commands

    static func quote(_ value: String) -> String {
        "'" + value.replacingOccurrences(of: "'", with: "'\\''") + "'"
    }

    @discardableResult
    private func adb(_ arguments: [String], timeout: TimeInterval? = 20, allowFailure: Bool = false) async throws -> ADBOutput {
        let result = try await runner.run(["-s", serial] + arguments, timeout: timeout)
        let error = result.stderr.lowercased()
        if result.status != 0 {
            if error.contains("unauthorized") { throw ADBError.unauthorized }
            if error.contains("device offline") || error.contains("device '\(serial)' not found")
                || error.contains("no devices") || error.contains("error: closed") { throw ADBError.disconnected }
            if !allowFailure {
                throw ADBError.failed(result.combined.isEmpty ? "The TV refused that." : result.combined)
            }
        }
        return result
    }

    @discardableResult
    private func shell(_ command: String, allowFailure: Bool = false) async throws -> ADBOutput {
        try await adb(["shell", command], allowFailure: allowFailure)
    }

    // MARK: Apps

    func apps() async throws -> [TVApp] {
        let all = Self.parsePackages(try await shell("pm list packages").text)
        let user = Self.parsePackages(try await shell("pm list packages -3").text)
        let disabled = Self.parsePackages(try await shell("pm list packages -d").text)
        return all.map { TVApp(package: $0, isUserApp: user.contains($0), isDisabled: disabled.contains($0)) }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    static func parsePackages(_ text: String) -> Set<String> {
        Set(text.split(whereSeparator: \.isNewline).compactMap { line in
            guard line.hasPrefix("package:") else { return nil }
            let name = line.dropFirst("package:".count).trimmingCharacters(in: .whitespaces)
            return isValidPackage(name) ? name : nil
        })
    }

    static func isValidPackage(_ name: String) -> Bool {
        name.range(of: #"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)*$"#, options: .regularExpression) != nil
    }

    func open(_ app: TVApp) async throws {
        for category in ["LEANBACK_LAUNCHER", "LAUNCHER"] {
            let result = try await shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.\(category) \(Self.quote(app.package))", allowFailure: true)
            guard let component = Self.parseComponent(result.text, package: app.package) else { continue }
            let started = try await shell("am start -n \(Self.quote(component))")
            if started.combined.contains("Error") { throw ADBError.failed(started.combined) }
            return
        }
        throw ADBError.failed("\(app.name) has no screen to open. It probably runs in the background.")
    }

    static func parseComponent(_ text: String, package: String) -> String? {
        text.split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .last { $0.hasPrefix(package + "/") }
    }

    func forceStop(_ app: TVApp) async throws { try await shell("am force-stop \(Self.quote(app.package))") }

    func uninstall(_ app: TVApp) async throws {
        try Self.checkSuccess(await adb(["uninstall", app.package], timeout: 60, allowFailure: true))
    }

    /// Installs an app, or updates it and keeps its data.
    func install(_ apk: URL) async throws {
        try Self.checkSuccess(await adb(["install", "-r", apk.path], timeout: nil, allowFailure: true))
    }

    static func checkSuccess(_ result: ADBOutput) throws {
        if result.combined.split(whereSeparator: \.isNewline).contains(where: { $0.hasPrefix("Success") }) { return }
        let text = result.combined
        let reasons = [
            ("INSTALL_FAILED_INSUFFICIENT_STORAGE", "The TV doesn't have enough free storage."),
            ("INSTALL_FAILED_UPDATE_INCOMPATIBLE", "The TV has a version of this app from a different developer. Uninstall it first, which also removes its data."),
            ("INSTALL_FAILED_VERSION_DOWNGRADE", "The TV already has a newer version of this app."),
            ("INSTALL_FAILED_NO_MATCHING_ABIS", "This APK is made for a different type of processor."),
            ("INSTALL_FAILED_OLDER_SDK", "This app needs a newer Android version than the TV has."),
            ("INSTALL_FAILED_MISSING_SPLIT", "This APK is only one part of a split app. You need the full APK."),
            ("INSTALL_PARSE_FAILED", "This file isn't a valid APK."),
            ("DELETE_FAILED_DEVICE_POLICY_MANAGER", "This app is a device administrator. Turn that off on the TV first.")
        ]
        let message = reasons.first { text.contains($0.0) }?.1
        throw ADBError.failed(message ?? (text.isEmpty ? "The TV didn't say why it failed." : text))
    }

    // MARK: Files

    static let internalStorage = "/sdcard"

    /// Internal storage, plus any USB drive or memory card.
    func storageLocations() async throws -> [String] {
        let names = try await shell("ls /storage", allowFailure: true).text
            .split(whereSeparator: \.isWhitespace).map(String.init)
        return [Self.internalStorage] + names.filter { !["emulated", "self"].contains($0) }.map { "/storage/" + $0 }
    }

    func files(in directory: String) async throws -> [TVFile] {
        // An empty folder makes `stat` fail, so a separate marker shows that the folder opened.
        let result = try await shell("cd \(Self.quote(directory)) && echo TVM_OK && stat -L -c '%f|%s|%Y|%n' -- * 2>/dev/null", allowFailure: true)
        guard result.text.hasPrefix("TVM_OK") else {
            throw ADBError.failed("The TV doesn't allow access to this folder.")
        }
        return Self.parseFiles(result.text, directory: directory)
    }

    static func parseFiles(_ text: String, directory: String) -> [TVFile] {
        text.split(whereSeparator: \.isNewline).compactMap { line -> TVFile? in
            let parts = line.split(separator: "|", maxSplits: 3, omittingEmptySubsequences: false).map(String.init)
            guard parts.count == 4, let mode = UInt32(parts[0], radix: 16),
                  let size = Int64(parts[1]), let time = TimeInterval(parts[2]) else { return nil }
            return TVFile(name: parts[3], path: directory + "/" + parts[3], isDirectory: mode & 0xF000 == 0x4000,
                          size: size, modified: Date(timeIntervalSince1970: time))
        }.sorted {
            if $0.isDirectory != $1.isDirectory { return $0.isDirectory }
            return $0.name.localizedStandardCompare($1.name) == .orderedAscending
        }
    }

    /// "Movie.mp4" becomes "Movie 2.mp4" when the name is taken, so nothing is overwritten.
    static func freeName(_ name: String, taken: (String) -> Bool) -> String {
        guard taken(name) else { return name }
        let ext = (name as NSString).pathExtension, stem = (name as NSString).deletingPathExtension
        var number = 2
        while true {
            let candidate = "\(stem) \(number)" + (ext.isEmpty ? "" : "." + ext)
            if !taken(candidate) { return candidate }
            number += 1
        }
    }

    func upload(_ source: URL, to directory: String, progress: @escaping @Sendable (Double) -> Void) async throws -> String {
        let existing = Set(try await shell("cd \(Self.quote(directory)) && ls -A").text
            .split(whereSeparator: \.isNewline).map { $0.lowercased() })
        let name = Self.freeName(source.lastPathComponent) { existing.contains($0.lowercased()) }
        let target = directory + "/" + name
        let values = try source.resourceValues(forKeys: [.fileSizeKey, .isDirectoryKey])
        let total = values.isDirectory == true ? 0 : Int64(values.fileSize ?? 0)
        do {
            try await transfer(["push", source.path, target], total: total, progress: progress) {
                let text = try? await shell("stat -c %s \(Self.quote(target))", allowFailure: true).text
                return text.flatMap { Int64($0.trimmingCharacters(in: .whitespacesAndNewlines)) }
            }
        } catch {
            // The name was free before this transfer, so what is there now is only the unfinished copy.
            let cleanup = Task { _ = try? await shell("rm -rf -- \(Self.quote(target))", allowFailure: true) }
            await cleanup.value
            throw error
        }
        if total > 0 {
            // Helps media apps on older Android versions notice the new file.
            let url = URL(fileURLWithPath: target).absoluteString
            _ = try? await shell("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d \(Self.quote(url))", allowFailure: true)
        }
        return name
    }

    func download(_ file: TVFile, to folder: URL, progress: @escaping @Sendable (Double) -> Void) async throws -> URL {
        let name = Self.freeName(file.name) {
            FileManager.default.fileExists(atPath: folder.appendingPathComponent($0).path)
        }
        let target = folder.appendingPathComponent(name)
        do {
            try await transfer(["pull", file.path, target.path], total: file.isDirectory ? 0 : file.size, progress: progress) {
                (try? FileManager.default.attributesOfItem(atPath: target.path)[.size] as? NSNumber)?.int64Value
            }
        } catch {
            try? FileManager.default.removeItem(at: target)
            throw error
        }
        return target
    }

    /// adb shows progress only in a terminal, so this watches the size of the copy instead.
    private func transfer(_ arguments: [String], total: Int64, progress: @escaping @Sendable (Double) -> Void,
                          copied: @escaping @Sendable () async -> Int64?) async throws {
        let watcher = Task {
            while total > 0, !Task.isCancelled {
                try await Task.sleep(nanoseconds: 700_000_000)
                if let done = await copied(), !Task.isCancelled { progress(min(1, Double(done) / Double(total))) }
            }
        }
        defer { watcher.cancel() }
        try await adb(arguments, timeout: nil)
    }

    // MARK: Device

    func info() async throws -> TVInfo {
        let command = """
        getprop ro.product.model; echo TVM_SEP; getprop ro.product.manufacturer; echo TVM_SEP; \
        getprop ro.build.version.release; echo TVM_SEP; getprop ro.build.version.sdk; echo TVM_SEP; \
        wm size; echo TVM_SEP; cat /proc/meminfo; echo TVM_SEP; df -k /data; echo TVM_SEP; cat /proc/uptime
        """
        return Self.parseInfo(try await shell(command, allowFailure: true).text)
    }

    static func parseInfo(_ text: String) -> TVInfo {
        let parts = text.components(separatedBy: "TVM_SEP").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        guard parts.count == 8 else { return TVInfo() }
        var info = TVInfo(model: parts[0], manufacturer: parts[1], androidVersion: parts[2], apiLevel: parts[3])
        info.resolution = parts[4].split(whereSeparator: \.isWhitespace).last.map(String.init) ?? ""
        for line in parts[5].split(whereSeparator: \.isNewline) {
            let words = line.split(whereSeparator: \.isWhitespace)
            guard words.count >= 2, let kilobytes = Int64(words[1]) else { continue }
            if words[0] == "MemTotal:" { info.memoryTotal = kilobytes * 1024 }
            if words[0] == "MemAvailable:" { info.memoryAvailable = kilobytes * 1024 }
        }
        // Long device names can wrap onto their own line, so count columns from the end.
        let columns = parts[6].split(whereSeparator: \.isNewline).dropFirst().joined(separator: " ")
            .split(whereSeparator: \.isWhitespace)
        if columns.count >= 5 {
            info.storageTotal = (Int64(columns[columns.count - 5]) ?? 0) * 1024
            info.storageAvailable = (Int64(columns[columns.count - 3]) ?? 0) * 1024
        }
        info.uptime = parts[7].split(separator: " ").first.flatMap { TimeInterval($0) } ?? 0
        return info
    }

    /// A PNG of the screen. Protected video shows as black.
    func screenshot() async throws -> Data {
        let data = try await adb(["exec-out", "screencap", "-p"], timeout: 30).stdout
        guard data.starts(with: [0x89, 0x50, 0x4E, 0x47]) else { throw ADBError.failed("The TV didn't return a screenshot.") }
        return data
    }

    func restart() async throws { try await adb(["reboot"]) }
}
