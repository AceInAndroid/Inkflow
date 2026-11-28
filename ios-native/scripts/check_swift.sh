#!/bin/bash
# Compile app and XCTest targets with the same locked SPM product as the shipping schemes; never runs tests.
set -euo pipefail
project_root="$(cd "$(dirname "$0")/.." && pwd)"
check_out="${1:-/tmp/inkflow-native-swift-check}"
check_mode="${2:-source-only}"
case "$check_mode" in
  source-only) scheme=InkflowNative; configuration=Debug ;;
  shared-core)
    scheme=InkflowNativeSharedCore; configuration=SharedCore
    framework_slice="$project_root/../android/core/build/XCFrameworks/debug/InkflowCore.xcframework/ios-arm64-simulator"
    if [[ ! -s "$framework_slice/InkflowCore.framework/InkflowCore" ]]; then
      echo "Missing real simulator framework. Build the documented Debug XCFramework first." >&2; exit 1
    fi ;;
  *) echo "Usage: $0 [DerivedData-directory] [source-only|shared-core]" >&2; exit 2 ;;
esac
plutil -lint "$project_root/InkflowNative/Info.plist"
xcodebuild -project "$project_root/InkflowNative.xcodeproj" -scheme "$scheme" -configuration "$configuration" \
  -destination "${INKFLOW_SIM_DESTINATION:-generic/platform=iOS Simulator}" -derivedDataPath "$check_out" \
  -clonedSourcePackagesDirPath "${INKFLOW_PACKAGES_DIR:-$check_out/SourcePackages}" \
  -disableAutomaticPackageResolution -onlyUsePackageVersionsFromResolvedFile ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build-for-testing
echo "$check_mode app and XCTest targets compiled/linked with locked dependencies. No runtime tests executed."
