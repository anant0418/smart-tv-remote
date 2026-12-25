import XCTest
@testable import MacTVRemote

final class CoreTests: XCTestCase {
    private func answer(tag: String = "v4.2", link: String = "https://github.com/anant0418/smart-tv-remote/releases/download/v4.2/Mac-TV-Remote.zip") -> Data {
        Data(#"{"tag_name":"\#(tag)","assets":[{"name":"Mac-TV-Remote.zip","digest":"sha256:AB12","browser_download_url":"\#(link)"}]}"#.utf8)
    }

    func testRelease() {
        XCTAssertEqual(Release.parse(answer())?.version, "4.2")
        XCTAssertEqual(Release.parse(answer())?.sha256, "ab12")
        XCTAssertNil(Release.parse(answer(link: "https://example.com/Mac-TV-Remote.zip")))
        XCTAssertNil(Release.parse(answer(tag: "nightly")))
        XCTAssertTrue(Release.isNewer("4.10", than: "4.9"))
        XCTAssertFalse(Release.isNewer("4.1", than: "4.1.0"))
        XCTAssertFalse(Release.isNewer("4.0", than: "4.1"))
    }

    func testTextChange() {
        let change = textChange(from: "hello", to: "help")
        XCTAssertEqual(change.delete, 2)
        XCTAssertEqual(change.insert, "p")
    }

    func testNetworkText() {
        XCTAssertEqual(LGAnnouncement.name(in: "HTTP/1.1 200 OK\r\nDLNADeviceName.lge.com: %5bLG%5d%20webOS%20TV\r\n"), "[LG] webOS TV")
        XCTAssertEqual(MagicPacket.bytes(for: "a4:36:c7:1:2:3")?.count, 102)
    }
}
