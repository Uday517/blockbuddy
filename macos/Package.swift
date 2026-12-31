// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "BlockBuddy",
    platforms: [
        .macOS(.v13)
    ],
    products: [
        .library(name: "BlockBuddyCore", targets: ["BlockBuddyCore"]),
        .executable(name: "BlockBuddy", targets: ["BlockBuddy"])
    ],
    targets: [
        .systemLibrary(
            name: "CBlockBuddyCore",
            path: "Sources/CBlockBuddyCore"
        ),
        .target(
            name: "BlockBuddyCore",
            dependencies: ["CBlockBuddyCore"],
            linkerSettings: [
                .unsafeFlags(["../core/target/release/libblockbuddy_core.a"])
            ]
        ),
        .executableTarget(
            name: "BlockBuddy",
            dependencies: ["BlockBuddyCore"],
            linkerSettings: [
                .unsafeFlags(["../core/target/release/libblockbuddy_core.a", "-Xlinker", "-dead_strip"])
            ]
        ),
        .executableTarget(
            name: "BlockBuddySelfTest",
            dependencies: ["BlockBuddyCore"],
            linkerSettings: [
                .unsafeFlags(["../core/target/release/libblockbuddy_core.a"])
            ]
        )
    ]
)
