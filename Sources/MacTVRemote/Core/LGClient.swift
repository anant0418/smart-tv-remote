import Foundation

/// Controls an LG webOS TV.
actor LGClient: TVSession {
    typealias JSON = [String: Any]

    private nonisolated let socket: WebSocket
    private nonisolated let inbox: Inbox
    private let host: String
    private let dial: Dial
    private let onEvent: @Sendable (TVEvent) -> Void
    private var waiting: [String: CheckedContinuation<Data, Error>] = [:]
    private var subscriptions: [String: @Sendable (JSON) -> Void] = [:]
    private var nextID = 0
    private var reader: Task<Void, Never>?
    private var heartbeat: Task<Void, Never>?
    private var pointer: WebSocket?
    private var isPlaying = true
    private var isClosed = false

    private init(socket: WebSocket, inbox: Inbox, host: String, dial: @escaping Dial, onEvent: @escaping @Sendable (TVEvent) -> Void) {
        self.socket = socket
        self.inbox = inbox
        self.host = host
        self.dial = dial
        self.onEvent = onEvent
    }

    // MARK: Connecting

    /// Says hello on the secure port, then on the plain one. Some TVs accept a connection but never answer on it.
    private static func openSocket(host: String, dial: Dial, step: @Sendable (String) -> Void) async throws -> WebSocket {
        var lastError: Error = TVError.closed
        for (port, secure) in [(3001, true), (3000, false)] {
            step("Connecting on port \(port)…")
            do {
                let socket = try await WebSocket.open(host: host, port: port, secure: secure, dial: dial)
                step("Connected. Saying hello to the TV…")
                do {
                    try await socket.send(#"{"id":"hello","type":"hello","payload":{}}"#)
                    let reply = try await withTimeout(8, closing: socket.stream) { try await receive(socket) }
                    guard reply["type"] as? String == "hello" else { throw TVError.message("The TV sent an unexpected answer.") }
                    return socket
                } catch {
                    socket.close()
                    throw error
                }
            } catch {
                try Task.checkCancellation()
                lastError = error
            }
        }
        throw lastError
    }

    private static func receive(_ socket: WebSocket) async throws -> JSON {
        try JSONSerialization.jsonObject(with: await socket.receive()) as? JSON ?? [:]
    }

    /// True when an LG TV answers at this address.
    static func answers(host: String, dial: Dial) async -> Bool {
        guard let socket = try? await openSocket(host: host, dial: dial, step: { _ in }) else { return false }
        socket.close()
        return true
    }

    /// Connects, and pairs if there's no key yet. `onPrompt` is called when the TV asks its viewer to allow this Mac.
    ///
    /// The order follows the Terminal test that made this LG (webOS 4.10) show its prompt: hello, then
    /// straight away the unsigned request. A TV that never answers hello is asked anyway after 3 s, and
    /// one that stays silent on a request gets the other (signed) form. Waiting never closes the connection.
    static func connect(host: String, key: String?, dial: @escaping Dial,
                        step: @escaping @Sendable (String) -> Void = { _ in },
                        onPrompt: @escaping @Sendable () -> Void = {},
                        onEvent: @escaping @Sendable (TVEvent) -> Void) async throws -> (client: LGClient, key: String) {
        var lastError: Error = TVError.closed
        for (port, secure) in [(3001, true), (3000, false)] {
            step("Connecting on port \(port)…")
            let socket: WebSocket
            do {
                socket = try await WebSocket.open(host: host, port: port, secure: secure, dial: dial)
            } catch {
                try Task.checkCancellation()
                lastError = error
                continue
            }
            let inbox = Inbox(socket)
            do {
                step("Connected. Saying hello to the TV…")
                try await socket.send(#"{"id":"hello","type":"hello","payload":{}}"#)
                let greeted = try await waitFor("hello", in: inbox, seconds: 3) != nil
                for signed in [false, true] {
                    step(key == nil ? (signed ? "Asking the TV for permission (signed request)…" : "Asking the TV for permission…")
                                    : "Signing in with this Mac's saved key…")
                    try await socket.send(text(registration(key: key, signed: signed)))
                    guard var reply = try await waitFor("register_0", in: inbox, seconds: 6) else { continue }
                    if reply["type"] as? String == "error" {
                        if !signed { continue }
                        throw TVError.message(reply["error"] as? String ?? "The TV didn't accept this Mac.")
                    }
                    if reply["type"] as? String == "response" {
                        onPrompt()
                        step("Waiting for you to choose Allow on the TV…")
                        guard let answer = try await waitFor("register_0", in: inbox, seconds: 90) else {
                            throw TVError.message("Nobody answered the prompt on the TV.")
                        }
                        if answer["type"] as? String == "error" { throw TVError.declined }
                        reply = answer
                    }
                    guard reply["type"] as? String == "registered" else {
                        throw TVError.message(reply["error"] as? String ?? "The TV didn't accept this Mac.")
                    }
                    guard let newKey = (reply["payload"] as? JSON)?["client-key"] as? String ?? key else {
                        throw TVError.message("The TV didn't give this Mac a key.")
                    }
                    let client = LGClient(socket: socket, inbox: inbox, host: host, dial: dial, onEvent: onEvent)
                    await client.start()
                    return (client, newKey)
                }
                socket.close()
                lastError = TVError.message("The TV didn't answer on port \(port)\(greeted ? "" : " (no answer to hello either)"). "
                                            + "Check that LG Connect Apps is on in the TV's settings.")
            } catch {
                socket.close()
                // A clear answer from the TV (declined, refused) is final; anything else tries the other port.
                if let answer = error as? TVError {
                    if answer == .declined { throw answer }
                    if case .message = answer { throw answer }
                }
                try Task.checkCancellation()
                lastError = error
            }
        }
        throw lastError
    }

    /// The next message with this id, or nil if none comes in time. Other messages are skipped.
    private static func waitFor(_ id: String, in inbox: Inbox, seconds: Double) async throws -> JSON? {
        let deadline = Date().addingTimeInterval(seconds)
        while true {
            let left = deadline.timeIntervalSinceNow
            guard left > 0, let data = try await inbox.next(timeout: left) else { return nil }
            if let json = try? JSONSerialization.jsonObject(with: data) as? JSON, json["id"] as? String == id { return json }
        }
    }

    private static func registration(key: String?, signed: Bool) -> JSON {
        var payload = signed ? LGRegistration.signed : LGRegistration.unsigned
        if let key { payload["client-key"] = key }
        return ["id": "register_0", "type": "register", "payload": payload]
    }

    private static func text(_ json: JSON) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: json), as: UTF8.self)
    }

    private func start() async {
        reader = Task { [inbox] in
            while let data = try? await inbox.next(timeout: nil) { self.handle(data) }
            self.finish()
        }
        heartbeat = Task { [socket] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                if Task.isCancelled { return }
                if socket.clock.age > 25 { socket.close(); return }
                try? await socket.ping()
            }
        }
        let onEvent = onEvent
        await subscribe("audio/getVolume") { payload in
            let status = payload["volumeStatus"] as? JSON ?? payload
            guard let volume = status["volume"] as? Int else { return }
            onEvent(.volume(volume, muted: (status["muteStatus"] ?? status["muted"] ?? status["mute"]) as? Bool ?? false))
        }
        await subscribe("com.webos.applicationManager/getForegroundAppInfo") { payload in
            if let app = payload["appId"] as? String { onEvent(.app(app)) }
        }
        await subscribe("com.webos.service.ime/registerRemoteKeyboard") { payload in
            if let widget = payload["currentWidget"] as? JSON { onEvent(.keyboard(widget["focus"] as? Bool ?? false)) }
        }
    }

    // MARK: Messages

    private func handle(_ data: Data) {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? JSON, let id = json["id"] as? String else { return }
        if let continuation = waiting.removeValue(forKey: id) {
            continuation.resume(returning: data)
        } else if let handler = subscriptions[id], let payload = json["payload"] as? JSON {
            handler(payload)
        }
    }

    private func finish() {
        isClosed = true
        socket.close()
        pointer?.close()
        heartbeat?.cancel()
        let pending = waiting.values
        waiting = [:]
        pending.forEach { $0.resume(throwing: TVError.closed) }
    }

    private func newID(_ prefix: String) -> String {
        nextID += 1
        return "\(prefix)_\(nextID)"
    }

    private func subscribe(_ uri: String, _ handler: @escaping @Sendable (JSON) -> Void) async {
        let id = newID("sub")
        subscriptions[id] = handler
        if let text = try? Self.text(["id": id, "type": "subscribe", "uri": "ssap://" + uri, "payload": JSON()]) {
            try? await socket.send(text)
        }
    }

    @discardableResult
    func request(_ uri: String, _ payload: JSON = [:]) async throws -> JSON {
        guard !isClosed else { throw TVError.closed }
        let id = newID("req")
        let text = try Self.text(["id": id, "type": "request", "uri": "ssap://" + uri, "payload": payload])
        let timer = Task {
            try await Task.sleep(nanoseconds: 8_000_000_000)
            self.expire(id)
        }
        defer { timer.cancel() }
        let data = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            waiting[id] = continuation
            Task {
                do { try await socket.send(text) } catch { self.fail(id, error) }
            }
        }
        let json = try JSONSerialization.jsonObject(with: data) as? JSON ?? [:]
        let body = json["payload"] as? JSON ?? [:]
        if json["type"] as? String == "error" || body["returnValue"] as? Bool == false {
            throw TVError.message(json["error"] as? String ?? body["errorText"] as? String ?? "The TV refused that.")
        }
        return body
    }

    private func expire(_ id: String) { fail(id, TVError.timedOut) }
    private func fail(_ id: String, _ error: Error) { waiting.removeValue(forKey: id)?.resume(throwing: error) }

    // MARK: Buttons

    private func openPointer() async throws -> WebSocket {
        if let pointer { return pointer }
        let answer = try await request("com.webos.service.networkinput/getPointerInputSocket")
        guard let path = answer["socketPath"] as? String, let url = URLComponents(string: path) else {
            throw TVError.message("The TV didn't open its button connection.")
        }
        let secure = url.scheme == "wss"
        let target = url.percentEncodedPath + (url.percentEncodedQuery.map { "?" + $0 } ?? "")
        // The TV's own address is used, not the one in the answer, so buttons only ever go to this TV.
        let socket = try await WebSocket.open(host: host, port: url.port ?? (secure ? 3001 : 3000),
                                              path: target.isEmpty ? "/" : target, secure: secure, dial: dial)
        if isClosed { socket.close(); throw TVError.closed }
        pointer = socket
        Task {
            // Keeps answering the TV's pings until it closes.
            while (try? await socket.receive()) != nil {}
            self.pointerClosed(socket)
        }
        return socket
    }

    private func pointerClosed(_ socket: WebSocket) {
        socket.close()
        if pointer === socket { pointer = nil }
    }

    private func button(_ name: String) async throws {
        let message = "type:button\nname:\(name)\n\n"
        do { try await openPointer().send(message) } catch {
            // The TV closes this connection when idle. Try once with a new one.
            if let old = pointer { pointerClosed(old) }
            try await openPointer().send(message)
        }
    }

    func press(_ key: TVKey) async throws {
        switch key {
        case .volumeUp: try await request("audio/volumeUp")
        case .volumeDown: try await request("audio/volumeDown")
        case .power: try await request("system/turnOff")
        case .playPause:
            isPlaying.toggle()
            try await button(isPlaying ? "PLAY" : "PAUSE")
        default:
            guard let name = key.lgButton else { throw TVError.message("LG TVs don't have this key.") }
            try await button(name)
        }
    }

    func type(insert: String, delete: Int) async throws {
        if delete > 0 { try await request("com.webos.service.ime/deleteCharacters", ["count": delete]) }
        if !insert.isEmpty { try await request("com.webos.service.ime/insertText", ["text": insert, "replace": false]) }
    }

    func pressEnter() async throws { try await request("com.webos.service.ime/sendEnterKey") }
    func launch(_ app: QuickApp) async throws { try await launch(id: app.lgID) }
    func launch(id: String) async throws { try await request("system.launcher/launch", ["id": id]) }

    func apps() async throws -> [LGApp] {
        let points = try await request("com.webos.applicationManager/listLaunchPoints")["launchPoints"] as? [JSON] ?? []
        return points.compactMap { point in
            guard let id = point["id"] as? String, let title = point["title"] as? String else { return nil }
            return LGApp(id: id, name: title)
        }.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    func waitUntilClosed() async { await reader?.value }
    nonisolated func close() { socket.close() }
}
