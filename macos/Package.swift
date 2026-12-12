// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "OmniClip",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(name: "OmniClipCore", targets: ["OmniClipCore"]),
        .executable(name: "OmniClip", targets: ["OmniClipApp"])
    ],
    dependencies: [
        .package(url: "https://github.com/stasel/WebRTC.git", exact: "159.0.0")
    ],
    targets: [
        .target(
            name: "OmniClipCore",
            path: "Sources/OmniClipCore"
        ),
        .executableTarget(
            name: "OmniClipApp",
            dependencies: [
                "OmniClipCore",
                .product(name: "WebRTC", package: "WebRTC")
            ],
            path: "Sources/OmniClipApp"
        ),
        .testTarget(
            name: "OmniClipCoreTests",
            dependencies: ["OmniClipCore"],
            path: "Tests/OmniClipCoreTests"
        )
    ]
)
