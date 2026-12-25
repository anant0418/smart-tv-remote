import Foundation

/// A small WebSocket client.
///
/// The system's WebSocket got no answer from an LG LM560BPTC (webOS 4.10), while this plain
/// form, sent as ordinary bytes, did. So the frames are written here by hand.
final class WebSocket: @unchecked Sendable {
    let stream: ByteStream
    let clock = Clock()
    private var buffer: ByteBuffer

    private init(stream: ByteStream) {
        self.stream = stream
        buffer = ByteBuffer(stream: stream)
    }

    static func open(host: String, port: Int, path: String = "/", secure: Bool, dial: Dial) async throws -> WebSocket {
        let socket = WebSocket(stream: try await dial(host, port, secure))
        do {
            try await withTimeout(6, closing: socket.stream) { try await socket.upgrade(host: host, port: port, path: path) }
        } catch {
            socket.close()
            throw error
        }
        return socket
    }

    private func upgrade(host: String, port: Int, path: String) async throws {
        let key = Data((0..<16).map { _ in UInt8.random(in: 0...255) }).base64EncodedString()
        let request = "GET \(path) HTTP/1.1\r\nHost: \(host):\(port)\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            + "Sec-WebSocket-Key: \(key)\r\nSec-WebSocket-Version: 13\r\n\r\n"
        try await stream.send(Data(request.utf8))
        let status = try await buffer.takeLine()
        guard status.contains(" 101") else { throw TVError.message("The TV refused the connection (\(status)).") }
        while !(try await buffer.takeLine()).isEmpty {}
    }

    static func frame(_ opcode: UInt8, _ body: [UInt8], mask: [UInt8] = (0..<4).map { _ in UInt8.random(in: 0...255) }) -> Data {
        var out: [UInt8] = [0x80 | opcode]
        if body.count < 126 {
            out.append(0x80 | UInt8(body.count))
        } else if body.count < 65536 {
            out += [254, UInt8(body.count >> 8), UInt8(body.count & 255)]
        } else {
            out.append(255)
            out += (0..<8).reversed().map { UInt8((body.count >> ($0 * 8)) & 255) }
        }
        out += mask
        for (index, byte) in body.enumerated() { out.append(byte ^ mask[index % 4]) }
        return Data(out)
    }

    func send(_ text: String) async throws { try await stream.send(Self.frame(1, Array(text.utf8))) }
    func ping() async throws { try await stream.send(Self.frame(9, [])) }

    /// The next message. Call from one task at a time.
    func receive() async throws -> Data {
        var message: [UInt8] = []
        while true {
            let head = try await buffer.take(2)
            var size = Int(head[1] & 127)
            if size >= 126 {
                size = try await buffer.take(size == 126 ? 2 : 8).reduce(0) { ($0 << 8) | Int($1) }
                guard size >= 0, size < 32_000_000 else { throw TVError.closed }
            }
            let mask = head[1] & 0x80 != 0 ? try await buffer.take(4) : []
            var body = try await buffer.take(size)
            if !mask.isEmpty { for index in body.indices { body[index] ^= mask[index % 4] } }
            clock.touch()
            switch head[0] & 15 {
            case 8: throw TVError.closed
            case 9: try await stream.send(Self.frame(10, body))
            case 0, 1, 2:
                message += body
                if head[0] & 0x80 != 0 { return Data(message) }
            default: break
            }
        }
    }

    func close() { stream.close() }
}
