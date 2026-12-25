// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "MacTVRemote",
    platforms: [.macOS(.v13)],
    targets: [
        .target(name: "TVManager"),
        .executableTarget(name: "MacTVRemote", dependencies: ["TVManager"]),
        .testTarget(name: "TVManagerTests", dependencies: ["TVManager"]),
        .testTarget(name: "MacTVRemoteTests", dependencies: ["MacTVRemote"])
    ]
)
