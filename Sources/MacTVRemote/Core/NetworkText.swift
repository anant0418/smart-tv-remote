import Foundation

enum LGAnnouncement {
    /// The TV's name in its reply to a network search, such as "[LG] webOS TV LM560BPTC".
    static func name(in answer: String) -> String? {
        for line in answer.split(whereSeparator: \.isNewline) where line.lowercased().hasPrefix("dlnadevicename") {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            return (name.removingPercentEncoding ?? name).nilIfEmpty
        }
        return nil
    }
}

extension String { var nilIfEmpty: String? { isEmpty ? nil : self } }

enum MagicPacket {
    /// Finds an address such as a4:36:c7:1:2:3 in the output of `arp`.
    static func address(in text: String) -> String? {
        text.split(whereSeparator: \.isWhitespace).map(String.init).first { parts($0) != nil }
    }

    private static func parts(_ mac: String) -> [UInt8]? {
        let pieces = mac.split(separator: ":", omittingEmptySubsequences: false)
        let bytes = pieces.compactMap { $0.count <= 2 ? UInt8($0, radix: 16) : nil }
        return pieces.count == 6 && bytes.count == 6 && bytes != [255, 255, 255, 255, 255, 255] ? bytes : nil
    }

    static func bytes(for mac: String) -> [UInt8]? {
        parts(mac).map { [UInt8](repeating: 255, count: 6) + Array(repeating: $0, count: 16).flatMap { $0 } }
    }
}
