#!/bin/bash
# Run sequentially on booted English iPhone/iPad simulators. Evidence stays in the printed directory.
set -euo pipefail
scripts=$(cd "$(dirname "$0")" && pwd)
[[ $# -gt 0 ]] || { echo 'Pass one or more booted English iPhone/iPad simulator UDIDs' >&2; exit 2; }
work=$(mktemp -d "${TMPDIR:-/tmp}/inkflow-picker.XXXXXX")
echo "Picker evidence: $work"
fixtures=()
cleanup() {
  if [[ ${#fixtures[@]} -gt 0 ]]; then rm -f -- "${fixtures[@]}"; fi
}
trap cleanup EXIT
# Claim each provider path without replacing any existing document. Track ownership
# before writing contents so EXIT also removes a partially written fixture.
stage_fixture() {
  (set -C; : > "$2")
  fixtures+=("$2")
  cat "$1" > "$2"
}
printf %s 'A synthetic page selected in Files.' > "$work/InkflowPickerSample.txt"
for ((paragraph=1; paragraph<=100; paragraph++)); do
  printf 'Inkflow synthetic paragraph %03d. Marker %03d belongs only to this paragraph. This deterministic public fixture exercises real Files selection and paged reading. Amber rivers meet silver hills while quiet readers turn another measured page. No private book, model output, or network response is used here.\n\n' "$paragraph" "$paragraph"
done > "$work/InkflowPickerMultiPage.txt"
bundle="com.inkflow.native.validation.picker$(uuidgen | tr -d '-')"
printf '%s\n' "$bundle" > "$work/bundle-id.txt"
cp -R "$scripts/../"{InkflowNative,InkflowNative.xcodeproj,ThirdParty} "$work/"
cp "$scripts/private_epub_ui/DocumentPickerTests.swift" "$work/UITests.swift"
cp "$scripts/private_epub_ui/SeedTests.swift" "$scripts/../InkflowNativeTests/TextPageLayoutTests.swift" "$work/"
ruby "$scripts/private_epub_ui/make_project.rb" "$work" "$bundle"
action=test
for device in "$@"; do
  provider=$(xcrun simctl get_app_container "$device" com.apple.DocumentsApp groups | awk -F '\t' '$1 == "group.com.apple.FileProvider.LocalStorage" { print $2 }')
  [[ -n "$provider" && -d "$provider/File Provider Storage" ]] || {
    echo "Files local provider is not initialized on $device; open Files on this isolated simulator, then retry." >&2
    exit 2
  }
  stage_fixture "$work/InkflowPickerSample.txt" "$provider/File Provider Storage/InkflowPickerSample.txt"
  stage_fixture "$work/InkflowPickerMultiPage.txt" "$provider/File Provider Storage/InkflowPickerMultiPage.txt"
  if [[ "$action" == test ]]; then
    result="$work/picker.xcresult"
    log="$work/test.log"
  else
    result="$work/picker-$device.xcresult"
    log="$work/test-$device.log"
  fi
  echo "Picker destination: $device ($action; $result)"
  xcodebuild "$action" -jobs 2 -project "$work/InkflowNative.xcodeproj" -scheme PrivateEPUB \
    -destination "platform=iOS Simulator,id=$device" -parallel-testing-enabled NO \
    -derivedDataPath "$work/derived" -resultBundlePath "$result" \
    -clonedSourcePackagesDirPath "${INKFLOW_PACKAGES:-$HOME/Library/Caches/InkflowValidation/SourcePackages}" \
    -onlyUsePackageVersionsFromResolvedFile -only-testing:PrivateEPUBUITests/DocumentPickerTests \
    CODE_SIGNING_ALLOWED=NO > "$log" 2>&1
  # Reuse this exact isolated build on subsequent destinations; never build concurrently.
  action=test-without-building
done
