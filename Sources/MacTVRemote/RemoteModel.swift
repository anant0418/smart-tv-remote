import AppKit
import Combine
import Foundation

@MainActor
final class RemoteModel: ObservableObject {
    enum Status: Equatable {
        case idle, connecting, connected
        /// Still trying, with the reason the last try failed.
        case waiting(String)
        case needsPairing
    }

    enum Pairing: Equatable {
        case idle
        case working(String)
        case enterCode(wasWrong: Bool)
        case allowOnTV
        case failed(String)
    }

    @Published private(set) var tvs: [SavedTV] = []
    @Published private(set) var selectedID: UUID?
    @Published private(set) var status = Status.idle
    @Published private(set) var volume: Int?
    @Published private(set) var isMuted = false
    @Published private(set) var currentApp: String?
    /// Whether the type box is open.
    @Published private(set) var keyboardShown = false
    /// Why typing may not be reaching the TV, shown under the type box.
    @Published private(set) var typingNote: String?
    @Published private(set) var digits = ""
    @Published private(set) var lgApps: [LGApp] = []
    @Published var typed = ""
    @Published var problem: String?
    /// The trackpad view (design T1) is the default; the classic remote (H3) is one click away.
    @Published var tab = Tab.trackpad

    @Published private(set) var found: [FoundTV] = []
    @Published private(set) var isSearching = false
    @Published private(set) var pairing = Pairing.idle

    enum Tab: Hashable { case trackpad, remote, manage }

    private var session: TVSession?
    private var connection: Task<Void, Never>?
    private var pairingTask: Task<Void, Never>?
    private var androidPairing: AndroidPairing?
    private var sentText = ""
    private var digitsTimer: Task<Void, Never>?
    private var commands: AsyncStream<(TVSession) async throws -> Void>.Continuation?
    private var discovery: Discovery?
    private var keyboard: KeyboardMonitor?
    private var volumeKeys: VolumeKeys?
    private var activation: AnyCancellable?

    var selected: SavedTV? { tvs.first { $0.id == selectedID } }
    var isConnected: Bool { status == .connected }

    init() {
        load()
        let discovery = Discovery(onFound: { [weak self] in self?.add($0) }, onSearching: { [weak self] in self?.isSearching = $0 })
        self.discovery = discovery
        discovery.start()
        let canUseKeys = { [weak self] in NSApp.isActive && self?.isConnected == true && (self?.tab == .remote || self?.tab == .trackpad) }
        keyboard = KeyboardMonitor(isActive: canUseKeys, onKey: { [weak self] in self?.press($0) }, onLetter: { [weak self] in self?.typeLetter($0) })
        volumeKeys = VolumeKeys(isActive: { [weak self] in NSApp.isActive && self?.isConnected == true }) { [weak self] in self?.press($0) }
        activation = NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification).sink { [weak self] _ in
            Task { @MainActor [weak self] in if self?.isConnected == true { self?.volumeKeys?.enable() } }
        }
        if let id = selectedID { select(id) }
    }

    // MARK: Saved TVs

    private struct Store: Codable { var tvs: [SavedTV], selected: UUID? }
    private static func storeFile() throws -> URL { try AppFiles.folder().appendingPathComponent("tvs.json") }

    private func load() {
        guard let data = try? Data(contentsOf: Self.storeFile()), let store = try? JSONDecoder().decode(Store.self, from: data) else { return }
        tvs = store.tvs
        selectedID = store.tvs.contains { $0.id == store.selected } ? store.selected : store.tvs.first?.id
    }

    private func save() {
        do {
            let file = try Self.storeFile()
            try JSONEncoder().encode(Store(tvs: tvs, selected: selectedID)).write(to: file, options: .atomic)
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
        } catch { problem = "Couldn't save your TVs: \(error.localizedDescription)" }
    }

    private func update(_ id: UUID, _ change: (inout SavedTV) -> Void) {
        guard let index = tvs.firstIndex(where: { $0.id == id }) else { return }
        change(&tvs[index])
        save()
    }

    func setColorKey(_ key: ColorKey, code: String) {
        if let id = selectedID { update(id) { $0.colorKeys[key.rawValue] = code } }
    }

    func rename(_ id: UUID, to name: String) {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !name.isEmpty { update(id) { $0.name = name } }
    }

    func remove(_ id: UUID) {
        let wasSelected = id == selectedID
        tvs.removeAll { $0.id == id }
        if wasSelected {
            disconnect()
            selectedID = nil
            if let next = tvs.first { select(next.id) }
        }
        save()
    }

    private func isPaired(_ tv: FoundTV) -> Bool { tvs.contains { $0.kind == tv.kind && $0.host == tv.host } }
    func pairedLabel(_ tv: FoundTV) -> String { isPaired(tv) ? "\(tv.kind.label) · Paired" : tv.kind.label }

    private func add(_ tv: FoundTV) {
        if let index = found.firstIndex(where: { $0.id == tv.id }) { found[index] = tv } else { found.append(tv) }
        // A router can give a TV a new address. Follow it when exactly one saved TV has this name.
        let matches = tvs.filter { $0.kind == tv.kind && $0.name == tv.name }
        if matches.count == 1, !isPaired(tv), tv.name != "LG TV" {
            update(matches[0].id) { $0.host = tv.host }
            if matches[0].id == selectedID, !isConnected { select(matches[0].id) }
        }
    }

    // MARK: Connection

    func select(_ id: UUID) {
        disconnect()
        selectedID = id
        save()
        connection = Task { await stayConnected(to: id) }
    }

    func reconnect() { if let id = selectedID { select(id) } }

    private func disconnect() {
        connection?.cancel()
        connection = nil
        commands?.finish()
        commands = nil
        session?.close()
        session = nil
        status = .idle
        resetState()
    }

    private func resetState() {
        volume = nil; isMuted = false; currentApp = nil; keyboardShown = false; typingNote = nil; lgApps = []; digits = ""
        clearTyped()
    }

    private func open(_ tv: SavedTV) async throws -> TVSession {
        let id = tv.id
        let onEvent: @Sendable (TVEvent) -> Void = { [weak self] event in
            Task { @MainActor [weak self] in self?.handle(event, from: id) }
        }
        switch tv.kind {
        case .android:
            let identity = try await Task.detached { try AndroidIdentity.load() }.value
            return try await AndroidClient.connect(host: tv.host, dial: NetworkStream.dial(identity: identity.identity), onEvent: onEvent)
        case .lg:
            let asked: @Sendable () -> Void = { [weak self] in
                Task { @MainActor [weak self] in if self?.selectedID == id { self?.status = .waiting("The TV is asking again. Choose Allow on the TV.") } }
            }
            let result = try await LGClient.connect(host: tv.host, key: tv.clientKey, dial: NetworkStream.dial(), onPrompt: asked, onEvent: onEvent)
            if result.key != tv.clientKey { update(id) { $0.clientKey = result.key } }
            return result.client
        }
    }

    private func stayConnected(to id: UUID) async {
        var rejections = 0
        while !Task.isCancelled {
            guard let tv = tvs.first(where: { $0.id == id }) else { return }
            if case .waiting = status {} else { status = .connecting }
            do {
                let session = try await open(tv)
                if Task.isCancelled { session.close(); return }
                rejections = 0
                begin(session)
                if tv.kind == .lg { Task { await learnHardwareAddress(id, host: tv.host) } }
                await session.waitUntilClosed()
                if Task.isCancelled { return }
                end()
                status = .waiting("The TV disconnected. Trying again…")
            } catch {
                if Task.isCancelled { return }
                // One hang-up can be a TV that's still starting. Several in a row mean it doesn't know this Mac.
                if (error as? TVError) == .needsPairing, tv.kind == .android { rejections += 1 } else { rejections = 0 }
                if rejections >= 4 || (error as? TVError) == .declined {
                    status = .needsPairing
                    return
                }
                status = .waiting(rejections > 0 ? "The TV hung up. Trying again…" : error.localizedDescription)
            }
            try? await Task.sleep(nanoseconds: 3_000_000_000)
        }
    }

    private func begin(_ session: TVSession) {
        self.session = session
        status = .connected
        // One queue, so keys reach the TV in the order they were pressed.
        let (stream, continuation) = AsyncStream.makeStream(of: ((TVSession) async throws -> Void).self)
        commands = continuation
        Task { [weak self] in
            for await command in stream {
                do { try await command(session) } catch {
                    if (error as? TVError) != .closed { self?.problem = error.localizedDescription }
                }
            }
        }
        if NSApp.isActive { volumeKeys?.enable() }
    }

    private func end() {
        commands?.finish()
        commands = nil
        session = nil
        resetState()
    }

    private func learnHardwareAddress(_ id: UUID, host: String) async {
        if let mac = await LocalNetwork.hardwareAddress(of: host), tvs.first(where: { $0.id == id })?.mac != mac {
            update(id) { $0.mac = mac }
        }
    }

    private func handle(_ event: TVEvent, from id: UUID) {
        guard id == selectedID else { return }
        switch event {
        case .volume(let level, let muted): volume = level; isMuted = muted
        case .app(let app):
            // Moving to another app on the TV closes its keyboard.
            if let currentApp, currentApp != app { closeTypeBox() }
            currentApp = app
        case .keyboard(let shown):
            if shown { keyboardShown = true; typingNote = nil } else { closeTypeBox() }
        case .power: break
        }
    }

    // MARK: Commands

    private func send(_ command: @escaping (TVSession) async throws -> Void) { commands?.yield(command) }

    func press(_ key: TVKey) {
        if key == .back { closeTypeBox() }
        if case .digit(let number) = key { show(number) }
        send { try await $0.press(key) }
    }

    func press(_ color: ColorKey) { if let tv = selected { press(.custom(tv.code(for: color))) } }
    func launch(_ app: QuickApp) { send { try await $0.launch(app) } }

    func power() {
        if isConnected { press(.power) } else if let mac = selected?.mac, selected?.kind == .lg {
            Task { await LocalNetwork.wake(mac) }
            reconnect()
        } else {
            reconnect()
        }
    }

    private func show(_ digit: Int) {
        digits = String((digits + String(digit)).suffix(4))
        digitsTimer?.cancel()
        digitsTimer = Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !Task.isCancelled { digits = "" }
        }
    }

    // MARK: Typing

    /// Opens the box by hand, for when the TV doesn't say that its keyboard is open.
    func openTypeBox() {
        guard !keyboardShown else { return }
        keyboardShown = true
        typingNote = "If nothing appears on the TV, select its search box first."
    }

    /// A letter typed anywhere in the window opens the box and is sent too.
    func typeLetter(_ letter: String) {
        openTypeBox()
        typed += letter
        typedChanged()
    }

    private func closeTypeBox() {
        keyboardShown = false
        typingNote = nil
        clearTyped()
    }

    private func clearTyped() { sentText = ""; typed = "" }

    func typedChanged() {
        let change = textChange(from: sentText, to: typed)
        guard change.delete > 0 || !change.insert.isEmpty else { return }
        sentText = typed
        send { [weak self] session in
            do { try await session.type(insert: change.insert, delete: change.delete) } catch TVError.message {
                Task { @MainActor [weak self] in self?.noteTypingRefused() }
            }
        }
    }

    private func noteTypingRefused() {
        if keyboardShown { typingNote = "The TV didn’t take the text. Select a search box on the TV, then type again. Some apps use their own keyboard and don’t accept typing." }
    }

    func submitTyped() {
        typedChanged()
        send { try await $0.pressEnter() }
        closeTypeBox()
    }

    // MARK: LG apps

    func loadLGApps() {
        send { [weak self] session in
            guard let apps = try await (session as? LGClient)?.apps() else { return }
            Task { @MainActor [weak self] in self?.lgApps = apps }
        }
    }

    func open(_ app: LGApp) { send { try await ($0 as? LGClient)?.launch(id: app.id) } }

    // MARK: Pairing

    func search() { discovery?.start() }

    func pair(_ tv: FoundTV) {
        cancelPairing()
        pairing = .working("Connecting to \(tv.name)…")
        pairingTask = Task {
            do {
                switch tv.kind {
                case .android:
                    let identity = try await Task.detached { try AndroidIdentity.load() }.value
                    let started = try await AndroidPairing.start(host: tv.host, clientKey: identity.publicKey,
                                                                 dial: NetworkStream.dial(identity: identity.identity), sha256: { AndroidIdentity.sha256($0) })
                    if Task.isCancelled { started.cancel(); return }
                    androidPairing = started
                    pairing = .enterCode(wasWrong: false)
                case .lg:
                    let step: @Sendable (String) -> Void = { [weak self] text in
                        Task { @MainActor [weak self] in if case .working? = self?.pairing { self?.pairing = .working(text) } }
                    }
                    let prompt: @Sendable () -> Void = { [weak self] in Task { @MainActor [weak self] in if self?.pairingTask != nil { self?.pairing = .allowOnTV } } }
                    let result = try await LGClient.connect(host: tv.host, key: nil, dial: NetworkStream.dial(), step: step, onPrompt: prompt, onEvent: { _ in })
                    result.client.close()
                    if Task.isCancelled { return }
                    finishPairing(tv, key: result.key)
                }
            } catch { failPairing(error) }
        }
    }

    func submit(code: String, for tv: FoundTV) {
        guard let started = androidPairing else { return }
        let code = code.filter { !$0.isWhitespace }.uppercased()
        pairing = .working("Checking the code…")
        pairingTask = Task {
            do {
                try await started.finish(code: code)
                if Task.isCancelled { return }
                androidPairing = nil
                finishPairing(tv, key: nil)
            } catch {
                // A mistyped code is noticed before it's sent, so the code on the TV still works.
                if (error as? TVError) == .wrongCode, !Task.isCancelled { pairing = .enterCode(wasWrong: true) } else { failPairing(error) }
            }
        }
    }

    private func finishPairing(_ tv: FoundTV, key: String?) {
        pairingTask = nil
        pairing = .idle
        if let index = tvs.firstIndex(where: { $0.kind == tv.kind && $0.host == tv.host }) {
            if let key { tvs[index].clientKey = key }
            select(tvs[index].id)
        } else {
            let saved = SavedTV(kind: tv.kind, name: tv.name, host: tv.host, clientKey: key)
            tvs.append(saved)
            select(saved.id)
        }
        pairedCount += 1
    }

    /// Goes up each time pairing works, so the pairing window knows to close.
    @Published private(set) var pairedCount = 0

    private func failPairing(_ error: Error) {
        guard !Task.isCancelled else { return }
        pairingTask = nil
        androidPairing?.cancel()
        androidPairing = nil
        let reason = (error as? TVError) == .needsPairing ? "The TV hung up before pairing. Try again." : error.localizedDescription
        pairing = .failed(reason)
    }

    func cancelPairing() {
        pairingTask?.cancel()
        pairingTask = nil
        androidPairing?.cancel()
        androidPairing = nil
        pairing = .idle
    }
}
