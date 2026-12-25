import Foundation

/// Just enough of the protobuf format for the Android TV Remote protocol.
struct Proto {
    enum Value { case number(UInt64), bytes([UInt8]) }

    private(set) var data: [UInt8] = []

    static func varint(_ value: UInt64) -> [UInt8] {
        var value = value, out: [UInt8] = []
        while value > 127 { out.append(UInt8(value & 127) | 128); value >>= 7 }
        return out + [UInt8(value)]
    }

    func number(_ field: Int, _ value: Int) -> Proto {
        var copy = self
        copy.data += Self.varint(UInt64(field << 3)) + Self.varint(UInt64(bitPattern: Int64(value)))
        return copy
    }

    func bytes(_ field: Int, _ value: [UInt8]) -> Proto {
        var copy = self
        copy.data += Self.varint(UInt64(field << 3 | 2)) + Self.varint(UInt64(value.count)) + value
        return copy
    }

    func string(_ field: Int, _ value: String) -> Proto { bytes(field, Array(value.utf8)) }
    func message(_ field: Int, _ value: Proto) -> Proto { bytes(field, value.data) }

    /// Fields by number. When a field repeats, the last one wins.
    static func parse(_ bytes: [UInt8]) -> [Int: Value]? {
        var fields: [Int: Value] = [:], index = 0
        func readVarint() -> UInt64? {
            var value: UInt64 = 0, shift: UInt64 = 0
            while index < bytes.count, shift < 64 {
                let byte = bytes[index]
                index += 1
                value |= UInt64(byte & 127) << shift
                if byte < 128 { return value }
                shift += 7
            }
            return nil
        }
        while index < bytes.count {
            guard let tag = readVarint(), tag >> 3 <= 1 << 29 else { return nil }
            let field = Int(tag >> 3)
            switch tag & 7 {
            case 0:
                guard let value = readVarint() else { return nil }
                fields[field] = .number(value)
            case 2:
                guard let size = readVarint(), size <= UInt64(bytes.count - index) else { return nil }
                fields[field] = .bytes(Array(bytes[index..<index + Int(size)]))
                index += Int(size)
            case 1, 5:
                index += tag & 7 == 1 ? 8 : 4
                guard index <= bytes.count else { return nil }
            default: return nil
            }
        }
        return fields
    }
}

extension Dictionary where Key == Int, Value == Proto.Value {
    func number(_ field: Int) -> Int? {
        if case .number(let value)? = self[field] { return Int(truncatingIfNeeded: value) }
        return nil
    }
    func string(_ field: Int) -> String? {
        if case .bytes(let value)? = self[field] { return String(decoding: value, as: UTF8.self) }
        return nil
    }
    func message(_ field: Int) -> [Int: Proto.Value]? {
        if case .bytes(let value)? = self[field] { return Proto.parse(value) }
        return nil
    }
}

/// Messages with their length in front, as the TV sends them.
final class ProtoChannel: @unchecked Sendable {
    let stream: ByteStream
    let clock = Clock()
    private var buffer: ByteBuffer

    init(stream: ByteStream) {
        self.stream = stream
        buffer = ByteBuffer(stream: stream)
    }

    func send(_ message: Proto) async throws {
        try await stream.send(Data(Proto.varint(UInt64(message.data.count)) + message.data))
    }

    func receive() async throws -> [Int: Proto.Value] {
        var size = 0, shift = 0
        while true {
            let byte = try await buffer.take(1)[0]
            size |= Int(byte & 127) << shift
            shift += 7
            if byte < 128 { break }
            if shift > 21 { throw TVError.closed }
        }
        let body = try await buffer.take(size)
        clock.touch()
        guard let fields = Proto.parse(body) else { throw TVError.message("The TV sent an answer the app can't read.") }
        return fields
    }
}

/// Reads the two numbers in a PKCS #1 RSA public key.
func rsaNumbers(_ der: Data) -> (modulus: [UInt8], exponent: [UInt8])? {
    let bytes = [UInt8](der)
    var index = 0
    func header(_ tag: UInt8) -> Int? {
        guard index + 1 < bytes.count, bytes[index] == tag else { return nil }
        var size = Int(bytes[index + 1])
        index += 2
        if size > 128 {
            let count = size - 128
            guard count <= 3, index + count <= bytes.count else { return nil }
            size = bytes[index..<index + count].reduce(0) { $0 << 8 | Int($1) }
            index += count
        }
        return index + size <= bytes.count ? size : nil
    }
    func integer() -> [UInt8]? {
        guard let size = header(2) else { return nil }
        defer { index += size }
        return Array(bytes[index..<index + size].drop { $0 == 0 })
    }
    guard header(0x30) != nil, let modulus = integer(), let exponent = integer() else { return nil }
    return (modulus, exponent)
}
