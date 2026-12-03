#!/bin/bash
# Synthetic M7 panel acceptance only. Never opens a library or configures a provider.
# Run only after the main worker has finished compiling the shared framework.
set -euo pipefail
usage() {
  cat <<'USAGE'
Usage: validate_skill_ui.sh --synthetic-only --phone <booted-small-phone-UDID> --ipad <booted-regular-iPad-UDID> [--case <English|Chinese|Japanese|Korean|FileImport>]

Use disposable synthetic-only simulators, a phone <= 400pt wide and an iPad >= 744pt
wide in portrait. Both UDIDs must be explicit and distinct. No devices are discovered,
booted, erased, or uninstalled. The unique app remains installed for evidence. Tests run concurrently on the two
explicit simulators after one build-for-testing; never run another test against them.
Sequential reruns may reuse owned build intermediates with INKFLOW_SKILL_DERIVED.
Requires the already-built real debug InkflowCore XCFramework, Ruby xcodeproj,
and the pinned SourcePackages cache (override with INKFLOW_PACKAGES).
This command builds/tests; coordinate with the main worker before running it.
USAGE
}
phone= ipad= synthetic=no
cases=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --synthetic-only) synthetic=yes; shift ;;
    --case)
      [[ $# -ge 2 ]] || { usage >&2; exit 2; }
      case "$2" in English|Chinese|Japanese|Korean|FileImport) cases+=("$2");; *) usage >&2; exit 2;; esac
      shift 2 ;;
    --phone|--ipad)
      [[ $# -ge 2 ]] || { usage >&2; exit 2; }
      if [[ "$1" == --phone ]]; then phone=$2; else ipad=$2; fi
      shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
done
[[ "$synthetic" == yes && -n "$phone" && -n "$ipad" && "$phone" != "$ipad" ]] || { usage >&2; exit 2; }
for device in "$phone" "$ipad"; do
  [[ "$device" =~ ^[[:xdigit:]]{8}-[[:xdigit:]]{4}-[[:xdigit:]]{4}-[[:xdigit:]]{4}-[[:xdigit:]]{12}$ ]] || {
    echo "Expected an explicit simulator UUID: $device" >&2; exit 2;
  }
done
if [[ ${#cases[@]} -eq 0 ]]; then cases=(English Chinese Japanese Korean FileImport); fi
scripts=$(cd "$(dirname "$0")" && pwd)
ios=$(cd "$scripts/.." && pwd)
repo=$(cd "$ios/.." && pwd)
packages=${INKFLOW_PACKAGES:-$HOME/Library/Caches/InkflowValidation/SourcePackages}
# Fail before starting an expensive run when the host cannot safely retain results.
# Atomic app saves and XCTest result finalization both require free disk space.
check_space() {
  python3 - "$repo" <<'SPACE'
import shutil, sys
available = shutil.disk_usage(sys.argv[1]).free
minimum = 1024 * 1024 * 1024
print(f"Skill UI available disk bytes: {available}")
if available < minimum:
    sys.exit("At least 1 GiB free is required; preserve results and free owned rebuildable caches first.")
SPACE
}
check_space
work=$(mktemp -d "${TMPDIR:-/tmp}/inkflow-skill-ui.XXXXXX")
result=
fixtures=()
finish() {
  status=$?
  trap - EXIT
  trap '' INT TERM
  # Finish only this script's still-running background children before removing
  # the Files inputs they may be selecting. jobs avoids signaling reused PIDs.
  for child in $(jobs -pr); do kill -INT "$child" 2>/dev/null || true; done
  wait || true
  if [[ ${#fixtures[@]} -gt 0 ]]; then rm -f -- "${fixtures[@]}"; fi
  echo "Skill UI exit status: $status"
  echo "Skill UI evidence (preserved): $work"
  echo "Requested result bundle: ${result:-not started; see planned-results.txt}"
  # No shared fixtures, simulator settings or unrelated installations are touched.
  # Keep even partial results and this owned disposable app for failure inspection.
  exit "$status"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
echo "Skill UI evidence: $work"
bundle="com.inkflow.native.validation.skillui$(uuidgen | tr -d '-' | tr '[:upper:]' '[:lower:]')"
printf '%s\n' "$bundle" > "$work/bundle-id.txt"
printf 'phone=%s\nipad=%s\npackages=%s\n' "$phone" "$ipad" "$packages" > "$work/destinations.txt"
printf '%s\n' "$work/skill-ui-phone-$phone.xcresult" "$work/skill-ui-ipad-$ipad.xcresult" > "$work/planned-results.txt"
framework="$repo/android/core/build/XCFrameworks/debug/InkflowCore.xcframework"
[[ -f "$framework/ios-arm64-simulator/InkflowCore.framework/InkflowCore" ]] || {
  echo "Missing real simulator framework: $framework (main worker must build it first)." >&2; exit 2;
}
[[ -d "$packages" && -f "$ios/InkflowNative.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved" ]] || {
  echo "Pinned package cache or Package.resolved is missing; initialize it before this run." >&2; exit 2;
}
# Explicit simctl reads address CoreSimulator only, never enumerate physical devices.
for device in "$phone" "$ipad"; do
  xcrun simctl getenv "$device" HOME > "$work/simulator-$device.txt" 2>&1 || {
    echo "Simulator $device must already be booted; see $work/simulator-$device.txt" >&2; exit 2;
  }
done
if [[ " ${cases[*]} " == *" FileImport "* ]]; then
# Only original synthetic files in the explicitly named simulators' local Files
# providers. Claim without overwrite and remove only these owned paths on exit.
python3 - "$work" <<'FIXTURES'
import pathlib, json, sys
root = pathlib.Path(sys.argv[1])
method = {"id":"custom.file.fixture", "title":"File reading method", "summary":"Local only", "instructions":"FILE_METHOD_BOUNDARY"}
(root / "InkflowSkillJSON.json").write_text(json.dumps(method))
(root / "InkflowSkillMarkdown.md").write_bytes(b"\xef\xbb\xbf" + b'---\nid: custom.file.fixture\ntitle: File reading method\nsummary: Local only\n---\nFILE_METHOD_BOUNDARY')
(root / "InkflowSkillInvalid.json").write_bytes(b"\xff\xfe")
FIXTURES
for device in "$phone" "$ipad"; do
  provider=$(xcrun simctl get_app_container "$device" com.apple.DocumentsApp groups | awk -F '\t' '$1 == "group.com.apple.FileProvider.LocalStorage" { print $2 }')
  [[ -n "$provider" && -d "$provider/File Provider Storage" ]] || {
    echo "Local Files provider missing on explicitly selected simulator $device" >&2; exit 2;
  }
  for name in InkflowSkillJSON.json InkflowSkillMarkdown.md InkflowSkillInvalid.json; do
    target="$provider/File Provider Storage/$name"
    (set -C; : > "$target")
    fixtures+=("$target")
    cat "$work/$name" > "$target"
    printf '%s\n' "$target" >> "$work/owned-provider-fixtures.txt"
  done
done
fi
cp -R "$ios/InkflowNative" "$ios/InkflowNative.xcodeproj" "$ios/ThirdParty" "$work/"
cp "$scripts/private_epub_ui/SkillImportTests.swift" "$work/SkillImportTests.swift"
# The sole replaced production source is inside the TEMPORARY copy. No fake store,
# parser, framework, model, library startup, document importer or provider transport.
cat > "$work/InkflowNative/InkflowNativeApp.swift" <<'SWIFT'
import SwiftUI
#if !INKFLOW_SHARED_CORE
#error("Skill UI acceptance requires the real SharedCore configuration")
#endif

@main
struct InkflowNativeApp: App {
    private func argument(_ key: String) -> String? {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: key), args.indices.contains(index + 1) else { return nil }
        return args[index + 1]
    }
    private var language: InterfaceLanguage {
        switch argument("--skill-ui-language") {
        case "en": return .en
        case "zhHans": return .zhHans
        case "ja": return .ja
        case "ko": return .ko
        default: preconditionFailure("Explicit synthetic UI language required")
        }
    }
    private var textSize: DynamicTypeSize {
        switch argument("--skill-ui-type") {
        case "standard": return .large
        case "accessibility": return .accessibility3
        default: preconditionFailure("Explicit synthetic UI text size required")
        }
    }
    var body: some Scene {
        WindowGroup {
            ContextPreparationView(context: CapturedReadingContext(
                title: "Synthetic Skill UI", chapter: "Synthetic captured chapter", source: "Read. SECRET",
                chapterIndex: 0, chapterCount: 1, readOffset: 6,
                selection: NSRange(location: 0, length: 5)), initialPrompt: "Explain")
                .environment(\.interfaceLanguage, language)
                .environment(\.locale, Locale(identifier: language.rawValue))
                .dynamicTypeSize(textSize)
        }
    }
}
SWIFT
# The production App file also owns the shared environment key used by every view.
# Keep those real declarations when replacing only the temporary @main entry point.
sed -n '/^private struct InterfaceLanguageKey:/,$p' "$ios/InkflowNative/InkflowNativeApp.swift" >> "$work/InkflowNative/InkflowNativeApp.swift"
rg -q '^private struct InterfaceLanguageKey:' "$work/InkflowNative/InkflowNativeApp.swift" || {
  echo "Production interface environment declarations missing" >&2; exit 2;
}
ruby - "$work" "$bundle" "$framework" <<'RUBY' > "$work/stage-project.log" 2>&1
require 'xcodeproj'
root, bundle, framework = ARGV
path = File.join(root, 'InkflowNative.xcodeproj')
project = Xcodeproj::Project.open(path)
app = project.targets.find { |t| t.name == 'InkflowNative' } or abort 'Missing production app target'
abort 'Missing real SharedCore configuration' unless app.build_configurations.any? { |c| c.name == 'SharedCore' }
# Other workers may have added source files since the checked-in project was generated.
# Refresh membership ONLY in the copy, retaining its real package dependencies/resources.
group = project.main_group.groups.find { |g| g.path == 'InkflowNative' } or abort 'Missing app source group'
Dir.glob(File.join(root, 'InkflowNative', '*.swift')).sort.each do |source|
  file = group.files.find { |f| f.path == File.basename(source) } || group.new_file(File.basename(source))
  app.source_build_phase.add_file_reference(file) unless app.source_build_phase.files_references.include?(file)
end
ui = project.new_target(:ui_test_bundle, 'SkillUIUITests', :ios, '17.0')
ui.add_build_configuration('SharedCore', :debug)
ui.add_dependency(app)
ui.source_build_phase.add_file_reference(project.main_group.new_file('SkillImportTests.swift'))
[app, ui].each do |target|
  target.build_configurations.each do |config|
    config.build_settings.merge!({
      'PRODUCT_BUNDLE_IDENTIFIER' => bundle + (target == app ? '' : '.ui'),
      'SWIFT_VERSION' => '5.0', 'TARGETED_DEVICE_FAMILY' => '1,2',
      'GENERATE_INFOPLIST_FILE' => 'YES', 'CODE_SIGNING_ALLOWED' => 'NO',
      'IPHONEOS_DEPLOYMENT_TARGET' => '17.0',
      # SRCROOT has moved. Never resolve ../android against the temporary directory.
      'FRAMEWORK_SEARCH_PATHS[sdk=iphonesimulator*]' => ['$(inherited)', File.join(framework, 'ios-arm64-simulator')],
      'FRAMEWORK_SEARCH_PATHS[sdk=iphoneos*]' => ['$(inherited)', File.join(framework, 'ios-arm64')]
    })
    config.build_settings['TEST_TARGET_NAME'] = app.name if target == ui
    config.build_settings['INFOPLIST_KEY_CFBundleDisplayName'] = 'Skill UI ' + bundle[-8..] if target == app
  end
end
shared = app.build_configurations.find { |c| c.name == 'SharedCore' }
abort 'SharedCore flag missing' unless shared.build_settings['SWIFT_ACTIVE_COMPILATION_CONDITIONS'].to_s.include?('INKFLOW_SHARED_CORE')
abort 'Real InkflowCore linker flag missing' unless shared.build_settings['OTHER_LDFLAGS'].to_s.include?('InkflowCore')
project.save
scheme = Xcodeproj::XCScheme.new
scheme.add_build_target(app)
scheme.add_test_target(ui)
scheme.set_launch_target(app)
[scheme.launch_action, scheme.test_action, scheme.profile_action].each { |a| a.build_configuration = 'SharedCore' }
scheme.save_as(path, 'SkillUISharedCore', true)
RUBY
derived=${INKFLOW_SKILL_DERIVED:-"$work/derived"}
printf 'derived=%s\n' "$derived" >> "$work/destinations.txt"
echo "Skill UI build-for-testing: $derived"
if ! xcodebuild build-for-testing -jobs 2 -project "$work/InkflowNative.xcodeproj" -scheme SkillUISharedCore \
  -configuration SharedCore -destination "platform=iOS Simulator,id=$phone" \
  -derivedDataPath "$derived" -clonedSourcePackagesDirPath "$packages" \
  -onlyUsePackageVersionsFromResolvedFile -disableAutomaticPackageResolution -skipPackageUpdates \
  CODE_SIGNING_ALLOWED=NO > "$work/build-for-testing.log" 2>&1; then
  tail -n 60 "$work/build-for-testing.log" >&2
  exit 1
fi
check_space
# Immutable built products are shared; each test run has its own explicit simulator,
# unique result bundle and log. Neither test process performs a build or storage reset.
pids=()
roles=(phone ipad)
for role in "${roles[@]}"; do
  if [[ "$role" == phone ]]; then device=$phone; prefix=testSmallPhone; else device=$ipad; prefix=testRegularIPad; fi
  result="$work/skill-ui-$role-$device.xcresult"
  filters=()
  for language in "${cases[@]}"; do
    filters+=("-only-testing:SkillUIUITests/SkillImportTests/${prefix}${language}")
  done
  echo "Skill UI $role: $device (test-without-building; $result)"
  xcodebuild test-without-building -project "$work/InkflowNative.xcodeproj" -scheme SkillUISharedCore \
    -configuration SharedCore -destination "platform=iOS Simulator,id=$device" \
    -parallel-testing-enabled NO -maximum-concurrent-test-simulator-destinations 1 \
    -derivedDataPath "$derived" -resultBundlePath "$result" \
    -clonedSourcePackagesDirPath "$packages" -onlyUsePackageVersionsFromResolvedFile \
    -disableAutomaticPackageResolution -skipPackageUpdates "${filters[@]}" \
    CODE_SIGNING_ALLOWED=NO > "$work/test-$role-$device.log" 2>&1 &
  pids+=($!)
done
status=0
for index in 0 1; do
  role=${roles[$index]}
  if wait "${pids[$index]}"; then
    echo "Skill UI $role xcodebuild completed; inspect its result for assertions and attachments."
  else
    code=$?
    status=$code
    echo "Skill UI $role failed ($code); see its preserved test log." >&2
  fi
done
exit "$status"
