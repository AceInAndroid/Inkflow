#!/bin/bash
# Real system Files -> registered TXT destination, sequential synthetic-only simulators.
set -euo pipefail
scripts=$(cd "$(dirname "$0")" && pwd)
[[ $# -gt 0 ]] || { echo 'Pass booted English synthetic-only simulator UDIDs' >&2; exit 2; }
work=$(mktemp -d "${TMPDIR:-/tmp}/inkflow-external-txt.XXXXXX")
echo "External TXT evidence: $work"
fixtures=()
cleanup() { if [[ ${#fixtures[@]} -gt 0 ]]; then rm -f -- "${fixtures[@]}"; fi; }
trap cleanup EXIT
stage_fixture() {
  (set -C; : > "$2")
  fixtures+=("$2")
  cat "$1" > "$2"
}
for ((paragraph=1; paragraph<=100; paragraph++)); do
  printf 'Inkflow external synthetic paragraph %03d. Marker %03d belongs only to this paragraph. The system Files document handoff copies this deterministic local text. Quiet readers follow amber rivers and silver hills while turning real pages. No private book, model output or network response is used.\n\n' "$paragraph" "$paragraph"
done > "$work/InkflowExternalPages.txt"
printf %s 'A second synthetic external document must preserve the active reader.' > "$work/InkflowExternalSecond.txt"
bundle="com.inkflow.native.validation.external$(uuidgen | tr -d '-')"
printf '%s\n' "$bundle" > "$work/bundle-id.txt"
cp -R "$scripts/../"{InkflowNative,InkflowNative.xcodeproj,ThirdParty} "$work/"
cp "$scripts/private_epub_ui/ExternalDocumentTests.swift" "$work/UITests.swift"
cp "$scripts/private_epub_ui/SeedTests.swift" "$scripts/../InkflowNativeTests/TextPageLayoutTests.swift" "$work/"
ruby "$scripts/private_epub_ui/make_project.rb" "$work" "$bundle"
# Build settings override source plist values; name only this disposable destination.
ruby - "$work/InkflowNative.xcodeproj" "$work/UITests.swift" "$bundle" <<'RUBY'
require 'xcodeproj'
project = Xcodeproj::Project.open(ARGV[0])
display_name = 'Inkflow TXT ' + ARGV[2][-8..]
File.write(ARGV[1], File.read(ARGV[1]).gsub('Inkflow TXT Test', display_name))
project.targets.find { |t| t.name == 'InkflowNative' }.build_configurations.each do |config|
  config.build_settings['INFOPLIST_KEY_CFBundleDisplayName'] = display_name
end
project.save
RUBY
action=test
for device in "$@"; do
  provider=$(xcrun simctl get_app_container "$device" com.apple.DocumentsApp groups | awk -F '\t' '$1 == "group.com.apple.FileProvider.LocalStorage" { print $2 }')
  [[ -n "$provider" && -d "$provider/File Provider Storage" ]] || {
    echo "Files local provider is not initialized on $device; open Files on this isolated simulator, then retry." >&2; exit 2;
  }
  stage_fixture "$work/InkflowExternalPages.txt" "$provider/File Provider Storage/InkflowExternalPages.txt"
  stage_fixture "$work/InkflowExternalSecond.txt" "$provider/File Provider Storage/InkflowExternalSecond.txt"
  result="$work/external-$device.xcresult"
  echo "External TXT destination: $device ($action; $result)"
  xcodebuild "$action" -jobs 2 -project "$work/InkflowNative.xcodeproj" -scheme PrivateEPUB \
    -destination "platform=iOS Simulator,id=$device" -parallel-testing-enabled NO \
    -derivedDataPath "$work/derived" -resultBundlePath "$result" \
    -clonedSourcePackagesDirPath "${INKFLOW_PACKAGES:-$HOME/Library/Caches/InkflowValidation/SourcePackages}" \
    -onlyUsePackageVersionsFromResolvedFile -only-testing:PrivateEPUBUITests/ExternalDocumentTests \
    CODE_SIGNING_ALLOWED=NO > "$work/test-$device.log" 2>&1
  action=test-without-building
done
