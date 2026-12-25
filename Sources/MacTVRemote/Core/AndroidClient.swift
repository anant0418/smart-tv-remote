import Foundation

/// First-time pairing with an Android TV: the TV shows a code, and the person types it here.
final class AndroidPairing: Sendable {
    private let channel: ProtoChannel
    private let clientKey: Data
    private let sha256: @Sendable (Data) -> Data

    private init(channel: ProtoChannel, clientKey: Data, sha256: @escaping @Sendable (Data) -> Data) {
        self.channel = channel
        self.clientKey = clientKey
        self.sha256 = sha256
    }

    private static func envelope() -> Proto { Proto().number(1, 2).number(2, 200) }

    /// Returns once the TV is showing its code.
    static func start(host: String, clientKey: Data, dial: Dial, sha256: @escaping @Sendable (Data) -> Data) async throws -> AndroidPairing {
        let channel = ProtoChannel(stream: try await dial(host, 6467, true))
        let pairing = AndroidPairing(channel: channel, clientKey: clientKey, sha256: sha256)
        do {
            let encoding = Proto().number(1, 3).number(2, 6)
            try await pairing.exchange(envelope().message(10, Proto().string(1, "atvremote").string(2, "Mac TV Remote")), expecting: 11)
            try await pairing.exchange(envelope().message(20, Proto().message(1, encoding).number(3, 1)), expecting: 20)
            try await pairing.exchange(envelope().message(30, Proto().message(1, encoding).number(2, 1)), expecting: 31)
        } catch {
            pairing.cancel()
            throw error
        }
        return pairing
    }

    private func exchange(_ message: Proto, expecting field: Int) async throws {
        try await channel.send(message)
        let reply = try await withTimeout(12, closing: channel.stream) { try await channel.receive() }
        guard reply.number(2) == 200 else { throw TVError.message(reply.number(2) == 402 ? "The TV didn't accept the code. Start again." : "The TV refused to pair. Start again.") }
        guard reply[field] != nil else { throw TVError.message("The TV sent an unexpected answer. Start again.") }
    }

    /// A mistyped code is caught here, before anything is sent, so the person can try again.
    static func secret(code: String, clientKey: Data, serverKey: Data, sha256: (Data) -> Data) throws -> Data {
        let digits = Array(code)
        guard digits.count == 6, digits.allSatisfy({ $0.isASCII && $0.isHexDigit }) else {
            throw TVError.message("The code has 6 characters: 0–9 and A–F.")
        }
        let bytes = stride(from: 0, to: 6, by: 2).compactMap { UInt8(String(digits[$0...$0 + 1]), radix: 16) }
        guard let client = rsaNumbers(clientKey), let server = rsaNumbers(serverKey) else {
            throw TVError.message("The app couldn't read the TV's security key.")
        }
        var input = Data()
        for part in [client.modulus, client.exponent, server.modulus, server.exponent, Array(bytes[1...])] { input.append(contentsOf: part) }
        let hash = sha256(input)
        guard hash.first == bytes[0] else { throw TVError.wrongCode }
        return hash
    }

    func finish(code: String) async throws {
        guard let serverKey = channel.stream.peerPublicKey else { throw TVError.closed }
        let secret = try Self.secret(code: code, clientKey: clientKey, serverKey: serverKey, sha256: sha256)
        try await exchange(Self.envelope().message(40, Proto().bytes(1, [UInt8](secret))), expecting: 41)
        cancel()
    }

    func cancel() { channel.stream.close() }
}

/// Controls a paired Android TV or Google TV.
actor AndroidClient: TVSession {
    private nonisolated let channel: ProtoChannel
    private let onEvent: @Sendable (TVEvent) -> Void
    private var reader: Task<Void, Never>?
    private var watchdog: Task<Void, Never>?
    private var imeCounter = 0
    private var fieldCounter = 0
    // Ping, keys, typing, power, volume and app links.
    private var features = 1 | 2 | 4 | 32 | 64 | 512

    private init(channel: ProtoChannel, onEvent: @escaping @Sendable (TVEvent) -> Void) {
        self.channel = channel
        self.onEvent = onEvent
    }

    static func connect(host: String, dial: Dial, onEvent: @escaping @Sendable (TVEvent) -> Void) async throws -> AndroidClient {
        let client = AndroidClient(channel: ProtoChannel(stream: try await dial(host, 6466, true)), onEvent: onEvent)
        do {
            // The TV speaks first. It hangs up instead when it doesn't know this Mac.
            try await withTimeout(10, closing: client.channel.stream) { try await client.begin() }
        } catch {
            client.close()
            throw error == TVError.closed ? TVError.needsPairing : error
        }
        return client
    }

    private func begin() async throws {
        while try await handle(channel.receive()) == false {}
        reader = Task { [channel] in
            while let message = try? await channel.receive() { _ = try? await self.handle(message) }
            self.finish()
        }
        watchdog = Task { [channel] in
            // The TV pings every 5 seconds, so a long silence means it's gone.
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 4_000_000_000)
                if channel.clock.age > 20 { channel.stream.close(); return }
            }
        }
    }

    private func finish() {
        watchdog?.cancel()
        channel.stream.close()
    }

    /// Returns true once the TV is ready for keys.
    private func handle(_ message: [Int: Proto.Value]) async throws -> Bool {
        if let configure = message.message(1) {
            if let supported = configure.number(1) { features &= supported }
            let device = Proto().number(3, 1).string(4, "1").string(5, "atvremote").string(6, "1.0.0")
            try await channel.send(Proto().message(1, Proto().number(1, features).message(2, device)))
        } else if message[2] != nil {
            try await channel.send(Proto().message(2, Proto().number(1, features)))
        } else if let ping = message.message(8) {
            try await channel.send(Proto().message(9, Proto().number(1, ping.number(1) ?? 0)))
        } else if let start = message.message(40) {
            onEvent(.power(start.number(1) ?? 0 != 0))
            return true
        } else if let volume = message.message(50) {
            onEvent(.volume(volume.number(7) ?? 0, muted: volume.number(8) ?? 0 != 0))
        } else if let inject = message.message(20) {
            if let app = inject.message(1) {
                imeCounter = app.number(1) ?? 0
                if let package = app.string(12) { onEvent(.app(package)) }
            }
            // This also arrives while typing, sometimes without a field, so it doesn't mean the keyboard closed.
            fieldCounter = inject.message(2)?.number(1) ?? 0
        } else if let edit = message.message(21) {
            if imeCounter == 0 { imeCounter = edit.number(1) ?? 0 }
            if fieldCounter == 0 { fieldCounter = edit.number(2) ?? 0 }
        } else if let show = message.message(22) {
            if let field = show.message(2) { fieldCounter = field.number(1) ?? 0 }
            onEvent(.keyboard(true))
        }
        return false
    }

    private func key(_ code: Int) async throws {
        try await channel.send(Proto().message(10, Proto().number(1, code).number(2, 3)))
    }

    func press(_ key: TVKey) async throws {
        guard let code = key.androidCode else { return }
        try await self.key(code)
    }

    func type(insert: String, delete: Int) async throws {
        for _ in 0..<delete { try await key(67) }
        guard !insert.isEmpty else { return }
        let length = insert.unicodeScalars.count
        let text = Proto().number(1, length).number(2, length).string(3, insert)
        let edit = Proto().number(1, 1).message(2, text)
        try await channel.send(Proto().message(21, Proto().number(1, imeCounter).number(2, fieldCounter).message(3, edit)))
    }

    func pressEnter() async throws { try await key(66) }

    func launch(_ app: QuickApp) async throws {
        if let link = app.androidLink { try await channel.send(Proto().message(90, Proto().string(1, link))) }
        if let code = app.androidKey.flatMap({ Int($0) }) { try await key(code) }
    }

    func waitUntilClosed() async { await reader?.value }
    nonisolated func close() { channel.stream.close() }
}

private func == (error: Error, other: TVError) -> Bool { (error as? TVError) == other }
