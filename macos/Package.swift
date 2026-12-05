// swift-tools-version:5.10
import PackageDescription

let package = Package(
    name: "RPSync",
    platforms: [.macOS(.v14)],
    products: [.executable(name: "RPSyncApp", targets: ["RPSyncApp"])],
    targets: [
        .target(name: "RPSyncCore"),
        .executableTarget(name: "RPSyncApp", dependencies: ["RPSyncCore"]),
        .testTarget(name: "RPSyncCoreTests", dependencies: ["RPSyncCore"]),
    ]
)
