// swift-tools-version:5.9
// Runs the iPhone app's transfer code on Linux or a Mac against the Android app's. Not part of the app.
import PackageDescription

let package = Package(
    name: "NaqilInterop",
    platforms: [.macOS(.v13)],
    dependencies: [.package(url: "https://github.com/apple/swift-crypto.git", from: "3.12.3")],
    targets: [
        .executableTarget(
            name: "naqil-cli",
            dependencies: [.product(name: "Crypto", package: "swift-crypto", condition: .when(platforms: [.linux]))]
        )
    ]
)
