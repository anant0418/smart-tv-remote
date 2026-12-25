import Foundation

enum TVKind: String, Codable, Sendable { case android, lg
    var label: String { self == .android ? "Android TV" : "LG webOS" }
}

enum TVKey: Hashable, Sendable {
    case up, down, left, right, ok, back, home, search, playPause, settings, input
    case volumeUp, volumeDown, mute, power, channelUp, channelDown
    case digit(Int)
    /// A key chosen in Customize Keys: an Android key code or an LG button name.
    case custom(String)

    var androidCode: Int? {
        switch self {
        case .up: return 19
        case .down: return 20
        case .left: return 21
        case .right: return 22
        case .ok: return 23
        case .back: return 4
        case .home: return 3
        case .search: return 84
        case .playPause: return 85
        case .settings: return 176
        case .input: return 178
        case .volumeUp: return 24
        case .volumeDown: return 25
        case .mute: return 164
        case .power: return 26
        case .channelUp: return 166
        case .channelDown: return 167
        case .digit(let number): return 7 + number
        case .custom(let code): return Int(code)
        }
    }

    var lgButton: String? {
        switch self {
        case .up: return "UP"
        case .down: return "DOWN"
        case .left: return "LEFT"
        case .right: return "RIGHT"
        case .ok: return "ENTER"
        case .back: return "BACK"
        case .home: return "HOME"
        case .settings: return "MENU"
        case .input: return "INPUT_HUB"
        case .volumeUp: return "VOLUMEUP"
        case .volumeDown: return "VOLUMEDOWN"
        case .mute: return "MUTE"
        case .channelUp: return "CHANNELUP"
        case .channelDown: return "CHANNELDOWN"
        case .digit(let number): return String(number)
        case .custom(let name): return name
        case .search, .playPause, .power: return nil
        }
    }
}

enum ColorKey: String, CaseIterable, Codable, Sendable { case red, green, yellow, blue }

struct KeyChoice: Hashable, Identifiable {
    var name: String, code: String
    var id: String { code }

    static func choices(for kind: TVKind) -> [KeyChoice] {
        let pairs: [(String, String)] = kind == .android
            ? [("Audio", "222"), ("Subtitles", "175"), ("Red", "183"), ("Green", "184"), ("Yellow", "185"), ("Blue", "186"),
               ("Info", "165"), ("Guide", "172"), ("Menu", "82"), ("Settings", "176"), ("Input", "178"),
               ("Rewind", "89"), ("Fast forward", "90"), ("Previous", "88"), ("Next", "87"), ("Channel up", "166"), ("Channel down", "167")]
            : [("Audio", "SAP"), ("Subtitles", "CC"), ("Red", "RED"), ("Green", "GREEN"), ("Yellow", "YELLOW"), ("Blue", "BLUE"),
               ("Info", "INFO"), ("Guide", "GUIDE"), ("Quick settings", "QMENU"), ("Input", "INPUT_HUB"), ("Channel list", "LIST"),
               ("Rewind", "REWIND"), ("Fast forward", "FASTFORWARD"), ("Stop", "STOP"), ("Exit", "EXIT"), ("Channel up", "CHANNELUP"), ("Channel down", "CHANNELDOWN")]
        return pairs.map { KeyChoice(name: $0.0, code: $0.1) }
    }

    static func defaultCode(_ key: ColorKey, _ kind: TVKind) -> String {
        switch (key, kind) {
        case (.red, .android): return "222"
        case (.green, .android): return "175"
        case (.yellow, .android): return "185"
        case (.blue, .android): return "186"
        case (.red, .lg): return "SAP"
        case (.green, .lg): return "CC"
        case (.yellow, .lg): return "YELLOW"
        case (.blue, .lg): return "BLUE"
        }
    }
}

struct SavedTV: Codable, Identifiable, Equatable, Sendable {
    var id = UUID()
    var kind: TVKind
    var name: String
    var host: String
    /// The key an LG TV gives this Mac when it's allowed.
    var clientKey: String?
    /// For turning an LG TV on over the network.
    var mac: String?
    var colorKeys: [String: String] = [:]

    func code(for key: ColorKey) -> String { colorKeys[key.rawValue] ?? KeyChoice.defaultCode(key, kind) }
}

struct FoundTV: Identifiable, Hashable, Sendable {
    var kind: TVKind
    var name: String
    var host: String
    var id: String { kind.rawValue + host }
}

struct QuickApp: Identifiable, Sendable {
    var name: String, androidLink: String?, androidKey: String?, lgID: String
    var id: String { lgID }
    static let all = [
        QuickApp(name: "YouTube", androidLink: "https://www.youtube.com", androidKey: nil, lgID: "youtube.leanback.v4"),
        QuickApp(name: "Netflix", androidLink: "netflix://", androidKey: nil, lgID: "netflix"),
        QuickApp(name: "Prime Video", androidLink: "https://app.primevideo.com", androidKey: nil, lgID: "amazon"),
        QuickApp(name: "Live TV", androidLink: nil, androidKey: "170", lgID: "com.webos.app.livetv")
    ]
}

struct LGApp: Identifiable, Hashable, Sendable { var id: String, name: String }

enum TVEvent: Sendable {
    case volume(Int, muted: Bool)
    case app(String)
    case keyboard(Bool)
    case power(Bool)
}

/// A live connection to a paired TV.
protocol TVSession: AnyObject, Sendable {
    func press(_ key: TVKey) async throws
    func type(insert: String, delete: Int) async throws
    func pressEnter() async throws
    func launch(_ app: QuickApp) async throws
    func waitUntilClosed() async
    func close()
}

/// What to delete and add to turn one text into another, so typing can be sent live.
func textChange(from old: String, to new: String) -> (delete: Int, insert: String) {
    let shared = zip(old, new).prefix { $0 == $1 }.count
    return (old.count - shared, String(new.dropFirst(shared)))
}
