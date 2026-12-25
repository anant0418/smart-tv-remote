import Foundation
import Network
import Security

/// A TCP connection, encrypted when asked.
final class NetworkStream: ByteStream, @unchecked Sendable {
    private let connection: NWConnection
    private let received = KeyBox()

    private final class KeyBox: @unchecked Sendable {
        private let lock = NSLock()
        private var stored: Data?
        var key: Data? {
            get { lock.lock(); defer { lock.unlock() }; return stored }
            set { lock.lock(); stored = newValue; lock.unlock() }
        }
    }

    var peerPublicKey: Data? { received.key }

    /// TVs use certificates they made themselves, so there's no authority to check them against.
    /// Android TVs prove who they are with the pairing code instead.
    private init(host: String, port: Int, secure: Bool, identity: sec_identity_t?) throws {
        guard let port = NWEndpoint.Port(rawValue: UInt16(clamping: port)), !host.isEmpty else { throw TVError.message("That address isn't valid.") }
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 10
        tcp.connectionTimeout = 6
        var tls: NWProtocolTLS.Options?
        if secure {
            let options = NWProtocolTLS.Options(), received = received
            if let identity { sec_protocol_options_set_local_identity(options.securityProtocolOptions, identity) }
            sec_protocol_options_set_verify_block(options.securityProtocolOptions, { _, trust, complete in
                let trust = sec_trust_copy_ref(trust).takeRetainedValue()
                if let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let certificate = chain.first,
                   let publicKey = SecCertificateCopyKey(certificate),
                   let data = SecKeyCopyExternalRepresentation(publicKey, nil) as Data? {
                    received.key = data
                }
                complete(true)
            }, DispatchQueue.global(qos: .userInitiated))
            tls = options
        }
        connection = NWConnection(host: NWEndpoint.Host(host), port: port, using: NWParameters(tls: tls, tcp: tcp))
    }

    static func dial(identity: sec_identity_t? = nil, timeout: Double = 7) -> Dial {
        { host, port, secure in
            let stream = try NetworkStream(host: host, port: port, secure: secure, identity: identity)
            try await withTimeout(timeout, closing: stream) { try await stream.start() }
            return stream
        }
    }

    private func start() async throws {
        let done = Flag()
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            // Every state change arrives on this one queue, so the flag is checked and set in order.
            connection.stateUpdateHandler = { state in
                guard !done.isSet else { return }
                switch state {
                case .ready:
                    done.set()
                    continuation.resume()
                case .failed(let error), .waiting(let error):
                    done.set()
                    self.connection.cancel()
                    continuation.resume(throwing: Self.describe(error))
                case .cancelled:
                    done.set()
                    continuation.resume(throwing: TVError.closed)
                default: break
                }
            }
            connection.start(queue: DispatchQueue(label: "tv-connection"))
        }
    }

    private static func describe(_ error: NWError) -> TVError {
        switch error {
        case .tls: return .needsPairing
        case .posix(.ECONNREFUSED): return .message("The TV refused the connection.")
        case .posix(.EHOSTDOWN), .posix(.EHOSTUNREACH), .posix(.ENETUNREACH), .posix(.ETIMEDOUT):
            return .message("Can't reach the TV. Check that it's on and on the same Wi-Fi, and that Mac TV Remote is allowed in System Settings › Privacy & Security › Local Network.")
        default: return .message("Can't reach the TV (\(error.localizedDescription)).")
        }
    }

    func send(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            connection.send(content: data, completion: .contentProcessed { error in
                if error != nil { continuation.resume(throwing: TVError.closed) } else { continuation.resume() }
            })
        }
    }

    func receive() async throws -> Data {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, _, _ in
                if let data, !data.isEmpty { continuation.resume(returning: data) } else { continuation.resume(throwing: TVError.closed) }
            }
        }
    }

    func close() { connection.cancel() }
}
