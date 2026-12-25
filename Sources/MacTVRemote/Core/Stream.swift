import Foundation

/// A connection that carries bytes. The app uses NetworkStream.
protocol ByteStream: AnyObject, Sendable {
    func send(_ data: Data) async throws
    /// The next bytes, never empty. Throws once the connection has closed.
    func receive() async throws -> Data
    func close()
    /// The other side's public key (PKCS #1), when the connection is encrypted.
    var peerPublicKey: Data? { get }
}

typealias Dial = @Sendable (_ host: String, _ port: Int, _ secure: Bool) async throws -> ByteStream

enum TVError: LocalizedError, Equatable {
    case closed
    case timedOut
    case needsPairing
    case declined
    case wrongCode
    case message(String)

    var errorDescription: String? {
        switch self {
        case .closed: return "The TV closed the connection."
        case .timedOut: return "The TV stopped answering."
        case .needsPairing: return "The TV doesn't recognise this Mac. Pair again."
        case .declined: return "The request was declined on the TV."
        case .wrongCode: return "That code doesn't match the one on the TV."
        case .message(let text): return text
        }
    }
}

/// Runs work that depends on a connection, and closes the connection if it takes too long.
func withTimeout<T>(_ seconds: Double, closing stream: ByteStream, _ work: () async throws -> T) async throws -> T {
    let expired = Flag()
    let timer = Task {
        try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
        expired.set()
        stream.close()
    }
    defer { timer.cancel() }
    do { return try await work() } catch { throw expired.isSet ? TVError.timedOut : error }
}

final class Flag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false
    var isSet: Bool { lock.lock(); defer { lock.unlock() }; return value }
    func set() { lock.lock(); value = true; lock.unlock() }
}

final class Clock: @unchecked Sendable {
    private let lock = NSLock()
    private var last = Date()
    func touch() { lock.lock(); last = Date(); lock.unlock() }
    var age: TimeInterval { lock.lock(); defer { lock.unlock() }; return Date().timeIntervalSince(last) }
}

/// Collects incoming bytes so they can be taken in exact amounts. Used by one reader at a time.
struct ByteBuffer {
    private var bytes: [UInt8] = []
    let stream: ByteStream

    init(stream: ByteStream) { self.stream = stream }

    mutating func take(_ count: Int) async throws -> [UInt8] {
        while bytes.count < count { bytes += [UInt8](try await stream.receive()) }
        let out = Array(bytes[..<count])
        bytes.removeFirst(count)
        return out
    }

    mutating func takeLine(limit: Int = 8192) async throws -> String {
        var line: [UInt8] = []
        while line.count < limit {
            let byte = try await take(1)[0]
            if byte == 10 { return String(decoding: line, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines) }
            line.append(byte)
        }
        throw TVError.message("The TV sent an answer the app can't read.")
    }
}
