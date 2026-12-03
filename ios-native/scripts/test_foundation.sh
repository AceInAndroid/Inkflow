#!/bin/bash
# Runs the same preferences/library XCTest sources on macOS, without an iOS runtime.
set -euo pipefail
project_root="$(cd "$(dirname "$0")/.." && pwd)"
check_out="$(mktemp -d /tmp/inkflow-foundation-tests.XXXXXX)"
trap 'rm -rf "$check_out"' EXIT
mkdir -p "$check_out/Sources/InkflowNative" "$check_out/Tests/InkflowNativeTests"
cat > "$check_out/Package.swift" <<'SWIFT'
// swift-tools-version: 5.9
import PackageDescription
let package = Package(name: "InkflowFoundationChecks", platforms: [.macOS(.v13)], dependencies: [
    .package(url: "https://github.com/weichsel/ZIPFoundation.git", exact: "0.9.21")
], targets: [
    .target(name: "InkflowNative", dependencies: [.product(name: "ZIPFoundation", package: "ZIPFoundation")]),
    .testTarget(name: "InkflowNativeTests", dependencies: ["InkflowNative", .product(name: "ZIPFoundation", package: "ZIPFoundation")])
])
SWIFT
cp "$project_root/InkflowNative/AppPreferences.swift" "$project_root/InkflowNative/InterfaceStrings.swift" "$project_root/InkflowNative/LibraryStore.swift" "$project_root/InkflowNative/ReadingLocation.swift" "$project_root/InkflowNative/NativeSkillFile.swift" "$project_root"/InkflowNative/Epub{Models,XML,Archive,Raster,Search}.swift "$check_out/Sources/InkflowNative/"
cp "$project_root/InkflowNativeTests/AppPreferencesTests.swift" "$project_root/InkflowNativeTests/NativeSkillFileTests.swift" "$project_root/InkflowNativeTests/HomeLibraryTests.swift" "$project_root/InkflowNativeTests/LibraryRecoveryTests.swift" "$project_root/InkflowNativeTests/EpubTests.swift" "$project_root/InkflowNativeTests/EpubSearchTests.swift" "$check_out/Tests/InkflowNativeTests/"
cp "$project_root/InkflowNative.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved" "$check_out/Package.resolved"
xcrun swift test --package-path "$check_out" --force-resolved-versions
