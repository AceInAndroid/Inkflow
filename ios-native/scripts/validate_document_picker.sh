#!/bin/bash
# Run on a fresh English iPhone simulator. Keep build logs and xcresult in the printed directory.
set -euo pipefail
scripts=$(cd "$(dirname "$0")" && pwd)
device=${1:?Pass the UDID of a booted English iPhone simulator}
work=$(mktemp -d "${TMPDIR:-/tmp}/inkflow-picker.XXXXXX")
echo "Picker evidence: $work"
provider=$(xcrun simctl get_app_container "$device" com.apple.DocumentsApp groups | awk -F '\t' '$1 == "group.com.apple.FileProvider.LocalStorage" { print $2 }')
[[ -n "$provider" && -d "$provider/File Provider Storage" ]]
fixture="$provider/File Provider Storage/InkflowPickerSample.txt"
# Refuse to replace an existing provider document.
(set -C; printf %s 'A synthetic page selected in Files.' > "$fixture")
trap 'rm -f "$fixture"' EXIT
bundle="com.inkflow.native.validation.picker$(uuidgen | tr -d '-')"
cp -R "$scripts/../"{InkflowNative,InkflowNative.xcodeproj,ThirdParty} "$work/"
cp "$scripts/private_epub_ui/DocumentPickerTests.swift" "$work/UITests.swift"
cp "$scripts/private_epub_ui/SeedTests.swift" "$scripts/../InkflowNativeTests/TextPageLayoutTests.swift" "$work/"
ruby "$scripts/private_epub_ui/make_project.rb" "$work" "$bundle"
xcodebuild test -project "$work/InkflowNative.xcodeproj" -scheme PrivateEPUB \
  -destination "platform=iOS Simulator,id=$device" -parallel-testing-enabled NO \
  -derivedDataPath "$work/derived" -resultBundlePath "$work/picker.xcresult" \
  -clonedSourcePackagesDirPath "${INKFLOW_PACKAGES:-$HOME/Library/Caches/InkflowValidation/SourcePackages}" \
  -onlyUsePackageVersionsFromResolvedFile -only-testing:PrivateEPUBUITests/DocumentPickerTests \
  CODE_SIGNING_ALLOWED=NO > "$work/test.log" 2>&1
