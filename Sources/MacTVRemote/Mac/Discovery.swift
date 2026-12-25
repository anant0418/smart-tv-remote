import Foundation

/// Finds TVs on the local network.
@MainActor
final class Discovery: NSObject {
    private var browser = NetServiceBrowser()
    private var services: [NetService] = []
    private var lgSearch: Task<Void, Never>?
    private let onFound: (FoundTV) -> Void
    private let onSearching: (Bool) -> Void

    init(onFound: @escaping (FoundTV) -> Void, onSearching: @escaping (Bool) -> Void) {
        self.onFound = onFound
        self.onSearching = onSearching
    }

    func start() {
        stop()
        browser = NetServiceBrowser()
        browser.delegate = self
        browser.searchForServices(ofType: "_androidtvremote2._tcp.", inDomain: "local.")
        onSearching(true)
        lgSearch = Task {
            var found = Set<String>()
            for _ in 0..<2 {
                for tv in await LocalNetwork.searchForLG() where found.insert(tv.host).inserted { onFound(tv) }
                if Task.isCancelled { return }
            }
            if found.isEmpty {
                // Some routers block the search, so ask each address on this network directly.
                for host in await LocalNetwork.scanForLG() { onFound(FoundTV(kind: .lg, name: "LG TV", host: host)) }
            }
            if !Task.isCancelled { onSearching(false) }
        }
    }

    func stop() {
        browser.stop()
        services.forEach { $0.stop() }
        services = []
        lgSearch?.cancel()
    }
}

extension Discovery: NetServiceBrowserDelegate, NetServiceDelegate {
    // The browser is started on the main thread, so it calls back there too.
    nonisolated func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        MainActor.assumeIsolated {
            services.append(service)
            service.delegate = self
            service.resolve(withTimeout: 5)
        }
    }

    nonisolated func netServiceDidResolveAddress(_ sender: NetService) {
        MainActor.assumeIsolated {
            guard let host = sender.addresses?.lazy.compactMap(LocalNetwork.ipv4).first else { return }
            onFound(FoundTV(kind: .android, name: sender.name, host: host))
        }
    }
}

enum LocalNetwork {
    static func ipv4(_ address: Data) -> String? {
        address.withUnsafeBytes { raw -> String? in
            guard raw.count >= MemoryLayout<sockaddr_in>.size else { return nil }
            let value = raw.loadUnaligned(as: sockaddr_in.self)
            return Int32(value.sin_family) == AF_INET ? text(value.sin_addr) : nil
        }
    }

    private static func text(_ address: in_addr) -> String {
        let value = UInt32(bigEndian: address.s_addr)
        return [24, 16, 8, 0].map { String((value >> UInt32($0)) & 255) }.joined(separator: ".")
    }

    private static func onBackground<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
        await withCheckedContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async { continuation.resume(returning: work()) }
        }
    }

    private static func destination(_ host: String, port: UInt16) -> sockaddr_in {
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = port.bigEndian
        address.sin_addr.s_addr = inet_addr(host)
        return address
    }

    private static func send(_ bytes: [UInt8], to host: String, port: UInt16, on descriptor: Int32) {
        var address = destination(host, port: port)
        _ = withUnsafePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                sendto(descriptor, bytes, bytes.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
    }

    /// Asks LG TVs on the network to announce themselves, and listens for 3 seconds.
    static func searchForLG() async -> [FoundTV] {
        await onBackground {
            let descriptor = socket(AF_INET, SOCK_DGRAM, 0)
            guard descriptor >= 0 else { return [] }
            defer { Darwin.close(descriptor) }
            var wait = timeval(tv_sec: 0, tv_usec: 500_000)
            setsockopt(descriptor, SOL_SOCKET, SO_RCVTIMEO, &wait, socklen_t(MemoryLayout<timeval>.size))
            let query = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:lge-com:service:webos-second-screen:1\r\n\r\n"
            for _ in 0..<2 { send(Array(query.utf8), to: "239.255.255.250", port: 1900, on: descriptor) }
            var found: [String: FoundTV] = [:]
            let end = Date().addingTimeInterval(3)
            while Date() < end {
                var buffer = [UInt8](repeating: 0, count: 4096)
                var source = sockaddr_in(), size = socklen_t(MemoryLayout<sockaddr_in>.size)
                let count = withUnsafeMutablePointer(to: &source) { pointer in
                    pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(descriptor, &buffer, buffer.count, 0, $0, &size) }
                }
                guard count > 0 else { continue }
                let answer = String(decoding: buffer[..<count], as: UTF8.self)
                guard answer.lowercased().contains("lge") else { continue }
                let host = text(source.sin_addr)
                found[host] = FoundTV(kind: .lg, name: LGAnnouncement.name(in: answer) ?? "LG TV", host: host)
            }
            return Array(found.values)
        }
    }

    /// This Mac's IPv4 addresses on Wi-Fi and Ethernet.
    private static func ownAddresses() -> [String] {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return [] }
        defer { freeifaddrs(list) }
        var addresses: [String] = [], next = list
        while let entry = next {
            next = entry.pointee.ifa_next
            guard let address = entry.pointee.ifa_addr, Int32(address.pointee.sa_family) == AF_INET,
                  String(cString: entry.pointee.ifa_name).hasPrefix("en") else { continue }
            addresses.append(address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { text($0.pointee.sin_addr) })
        }
        return addresses
    }

    static func scanForLG() async -> [String] {
        let dial = NetworkStream.dial(timeout: 2)
        var found: [String] = []
        for own in Set(ownAddresses()) {
            let prefix = own.split(separator: ".").dropLast().joined(separator: ".")
            let hosts = (1...254).map { "\(prefix).\($0)" }.filter { $0 != own }
            for start in stride(from: 0, to: hosts.count, by: 48) {
                if Task.isCancelled { return found }
                await withTaskGroup(of: String?.self) { group in
                    for host in hosts[start..<min(start + 48, hosts.count)] {
                        group.addTask {
                            guard let stream = try? await dial(host, 3001, true) else { return nil }
                            stream.close()
                            return await LGClient.answers(host: host, dial: dial) ? host : nil
                        }
                    }
                    for await host in group { if let host { found.append(host) } }
                }
            }
        }
        return found
    }

    // MARK: Turning an LG TV on

    /// The TV's hardware address, from the Mac's own list of devices it has talked to.
    static func hardwareAddress(of host: String) async -> String? {
        await onBackground {
            let process = Process(), pipe = Pipe()
            process.executableURL = URL(fileURLWithPath: "/usr/sbin/arp")
            process.arguments = ["-n", host]
            process.standardOutput = pipe
            process.standardError = FileHandle.nullDevice
            guard (try? process.run()) != nil else { return nil }
            let output = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
            process.waitUntilExit()
            return MagicPacket.address(in: output)
        }
    }

    static func wake(_ mac: String) async {
        guard let packet = MagicPacket.bytes(for: mac) else { return }
        await onBackground {
            let descriptor = socket(AF_INET, SOCK_DGRAM, 0)
            guard descriptor >= 0 else { return }
            defer { Darwin.close(descriptor) }
            var yes: Int32 = 1
            setsockopt(descriptor, SOL_SOCKET, SO_BROADCAST, &yes, socklen_t(MemoryLayout<Int32>.size))
            let targets = ["255.255.255.255"] + ownAddresses().map { $0.split(separator: ".").dropLast().joined(separator: ".") + ".255" }
            for _ in 0..<3 { for target in targets { send(packet, to: target, port: 9, on: descriptor) } }
        }
    }
}
