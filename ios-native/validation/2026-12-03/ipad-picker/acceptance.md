# M7 iPad local Files picker acceptance — 2026-12-03

Final result: **1 passed, 0 failed, 0 skipped, 0 expected failures**. The selected
XCUITest ran for **49.510 seconds**; `xcodebuild test-without-building` exited 0
with `TEST EXECUTE SUCCEEDED`. Counts and duration come from `xcresulttool`,
retained in `xctest-summary.json` and `xctest-tests.json`.

The actual sequence was Library sidebar → Import → system Files picker →
On My iPad → select `InkflowPickerSample.txt` → Open → Library import result →
Start reading → real TextKit reader. The test required the filename, `Imported`
status, and the exact entire synthetic sentence in a hittable text view.
It then checked the page indicator, disabled previous/next controls, and the
production Go to page UI's current value `1` and actual range `1 – 1`.
After closing the reader, terminating and relaunching the app, it reopened the
persisted library book and repeated the exact-text and position checks.

## Environment and isolation

- Model: **iPad (A16)**, arm64 simulator, portrait / regular-width sidebar.
- OS: **iPadOS/iOS runtime 26.4 (23E244)**; Xcode **26.4 (17E192)**.
- Simulator: `Inkflow M7 iPad Picker 2026-12-03`,
  `37385ADC-DA89-4B00-9E67-50285CFAD465`.
- Created a fresh simulator of the already-installed model/runtime; existing
  dedicated iPad and iPhone simulators remained shutdown and were not used.
- Reused `scripts/validate_document_picker.sh` and its existing
  `private_epub_ui/make_project.rb` temporary project, unique bundle identifier,
  locked ZIPFoundation 0.9.21 dependency and source-only app target. The package
  checkout was restored from the existing SwiftPM cache; no new dependency or
  runtime was added. The seed test target was not executed.
- The fresh simulator inherited Chinese system preferences. Before the retry,
  changed only this temporary simulator to English / `en_US` and rebooted it.
- Unique app bundle:
  `com.inkflow.native.validation.picker7D9B3473B70947119EB493C372A2A2F1`.
- No production Swift, Android, Gradle, adb, physical-device, or provider/model
  operation was performed. No commit was created.

The input was only the existing **35-byte synthetic TXT fixture**. It was staged
in the system Files local provider with a no-clobber write, selected through the
real picker, and removed from the provider after each invocation by an EXIT trap.
No library index or managed book was seeded or modified by the harness. A
read-only inspection after the final reader close confirmed exactly one persisted
TXT entry, `textOffset = 0`, `progress = 1`, a non-null `lastReadAt`, and managed
file bytes and content digest matching the fixture. See
`persisted-position.json`; the real index was not copied into the repository.

The run's app PID 1391 belonged to this new isolated simulator and had exited
following the baseline failure. At completion the temporary simulator was shut
down, with its synthetic app data retained. All three available simulators were
observed shutdown. User simulator data was not erased or deleted.

## Test interaction changes and recovery evidence

Only `ios-native/scripts/private_epub_ui/DocumentPickerTests.swift` changed:

- Use the iPad sidebar's Library static text, retaining the phone tab fallback.
- Select `On My iPad` on tablet and retain `On My iPhone` on phone. Wait for the
  location before falling back to Browse, because the tablet sidebar may already
  be present while the picker is still appearing.
- Retain original filename, imported status, exact reader content and hittability
  assertions; add first/last-page boundary and actual close/process-relaunch
  checks plus four retained screenshot attachments.

The final pass followed three unsuccessful executions, each preserved in
`result-summary.json` with its `.xcresult` path:

| Invocation | Measured result | Cause / interpretation |
| --- | --- | --- |
| Original checked-in test | 0 passed / 1 failed | Library is a sidebar label on iPad, not a button. First launch also reported a 60-second event-loop idle wait. |
| Sidebar/local-name adaptation | 0 passed / 1 failed | Immediate location existence check raced picker presentation; failure hierarchy showed On My iPad but no Browse button. |
| Bounded-wait adaptation | 0 passed / 1 failed | Runtime unexpectedly executed the old iPhone method although current symbols were in both rebuilt and installed binaries. Not accepted as current-source evidence. |
| Current method, runner reinstalled | **1 passed / 0 failed** | Uninstalled only the isolated UI-test runner, then executed the already-built current method explicitly with `test-without-building`. |

Builds were sequential. Retries reused the original temporary project and
DerivedData with `-jobs 2`; the final passing invocation did not compile again.
No assertion was removed from the original import/reader acceptance.

## Retained evidence and exact final invocation

Local harness directory (outside the repository):

```text
/var/folders/sx/688jp_316pdf2_crtd6lnvv80000gn/T/inkflow-picker.hV4eJp
```

`result-summary.json` records all result paths, the verified test-source SHA-256,
and local paths/hashes of four visually inspected screenshots: the Files local
provider fixture, Library import result, initial reader, and reader after actual
process relaunch. Screenshots show only the synthetic fixture and system/app UI.
Raw `.xcresult` bundles and PNGs remain local; this folder contains safe text
results only. `test-execution.log` is the final invocation's original output.

The original runner created the temporary project with:

```sh
ios-native/scripts/validate_document_picker.sh 37385ADC-DA89-4B00-9E67-50285CFAD465
```

For the final invocation the same no-clobber provider fixture and EXIT removal
were reestablished, and the current test file had already been copied into
`$work/UITests.swift` and compiled. After uninstalling only the isolated runner
bundle ending in `.ui.xctrunner`, the exact test command was:

```sh
work=/var/folders/sx/688jp_316pdf2_crtd6lnvv80000gn/T/inkflow-picker.hV4eJp
xcodebuild test-without-building -jobs 2 \
  -project "$work/InkflowNative.xcodeproj" -scheme PrivateEPUB \
  -destination 'platform=iOS Simulator,id=37385ADC-DA89-4B00-9E67-50285CFAD465' \
  -parallel-testing-enabled NO -derivedDataPath "$work/derived" \
  -resultBundlePath "$work/ipad-current-method.xcresult" \
  -clonedSourcePackagesDirPath "$HOME/Library/Caches/InkflowValidation/SourcePackages" \
  -onlyUsePackageVersionsFromResolvedFile \
  -only-testing:PrivateEPUBUITests/DocumentPickerTests/testImportTextFromLocalFilesAndRestorePosition \
  CODE_SIGNING_ALLOWED=NO > "$work/ipad-current-method.log" 2>&1
```

Use a fresh result-bundle name for any later invocation. The simulator is now
shutdown and the provider fixture is removed; the final command alone is not a
complete fixture-setup script. For a new isolated English simulator and clean app
bundle, use the checked-in runner with its simulator UDID.

## Limits

This proves one successful local Files TXT selection on an iPad simulator and
restoration to its sole page, **offset zero**. It does not prove a nonzero reading
anchor or multipage restoration, real hardware, split view/rotation, cloud or
third-party providers, cancellation, multi-file selection, duplicate/error paths,
PDF/EPUB picker selection, SharedCore linkage/runtime or full M7 parity. The
retained iPhone fallback was not rerun during this bounded iPad acceptance.
Initial launch latency and stale-runner behavior were recovered for acceptance;
this is not performance or harness-stability acceptance.
