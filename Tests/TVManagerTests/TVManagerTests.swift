import XCTest
@testable import TVManager

final class TVManagerTests: XCTestCase {
    func testNamesAndQuoting() {
        XCTAssertEqual(TVDevice.quote("it's; rm"), "'it'\\''s; rm'")
        XCTAssertEqual(TVDevice.freeName("a.mp4") { ["a.mp4", "a 2.mp4"].contains($0) }, "a 3.mp4")
        XCTAssertFalse(TVDevice.isValidHost("-H"))
        XCTAssertFalse(TVDevice.isValidPackage("com.x;reboot"))
        XCTAssertEqual(TVApp.displayName(for: "com.example.photo_frame"), "Photo Frame")
    }

    func testParsing() {
        let files = TVDevice.parseFiles("TVM_OK\n81b0|12|1700000000|b|odd name.txt\n41f8|3452|1700000000|Movies\n", directory: "/sdcard")
        XCTAssertEqual(files.map(\.name), ["Movies", "b|odd name.txt"])
        XCTAssertEqual(files.map(\.isDirectory), [true, false])
        XCTAssertEqual(TVDevice.parseAnnouncedPort("List of discovered mdns services\nadb-X\t_adb-tls-connect._tcp\t192.168.1.20:37999\n", host: "192.168.1.20"), 37999)
        XCTAssertEqual(TVDevice.parseState("List of devices attached\n10.0.0.2:5555\tunauthorized\n", serial: "10.0.0.2:5555"), "unauthorized")
    }
}
