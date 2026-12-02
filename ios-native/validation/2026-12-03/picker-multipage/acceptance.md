# Real Files picker: multipage nonzero TXT restoration — 2026-12-03

**4/4 UI tests passed: 2/2 on iPad and 2/2 on iPhone; 0 failed, skipped or expected failures.** Both devices selected each synthetic TXT through the actual system Files picker, imported it into Library, and used the production reader. There was one fixture-staging interruption before iPhone tests started; its exact diagnostic and recovery are retained in `attempt-history.json`. No unsuccessful UI execution is omitted.

| Simulator | Runtime / build | Multipage test | Original single-page test | Advanced → restored | Persisted UTF-16 offset |
| --- | --- | --- | --- | --- | --- |
| iPad (A16) | 26.4 / 23E244 | Passed, 49.784 s | Passed, 33.437 s | 3/14 → 3/14 | **4656** |
| iPhone 17 | 26.4 / 23E244 | Passed, 52.732 s | Passed, 34.986 s | 3/40 → 3/40 | **1565** |

Durations are from `xcresulttool get test-results tests`; each device's exact summary and test tree are retained under `ipad/` and `iphone/`. The first command reported `TEST SUCCEEDED`, and the second `TEST EXECUTE SUCCEEDED`; both xcodebuild processes exited 0. UI test execution was sequential, with one compile/build (`test -jobs 2`) followed by the same isolated build (`test-without-building -jobs 2`). Parallel testing was disabled, no automatic test retry occurred, and no seed test was selected. This is a bounded correctness check, not a performance or repeated-run stability acceptance.

## What was proved

The new test follows Library → Import → real system Files → On My iPad / On My iPhone → `InkflowPickerMultiPage.txt` → Library `Imported` and exact filename → Start reading. It inspects the hittable reader's actual page text, requires paragraph 001 at the beginning, confirms page 1 with more than three total pages, Previous disabled and Next enabled, then presses the real **Next page twice**. Each press must change the actual text, increment the actual page to 2 and then 3, and preserve the page count. Reading the production Go to page alert inspects current page and total bounds without performing a jump or setting a position.

At page 3 the test captures the full actual page text, numeric position, and enabled Previous/Next controls. It closes the reader, terminates the app, relaunches it, reopens the persisted library book, and requires the **exact same entire text, page/count/bounds, and enabled controls**. Initial, advanced and restored JSON attachments plus screenshots are retained for each device. The restored screenshots visibly show **3 / 14** and **3 / 40** and the synthetic paragraph text. Picker screenshots show both distinct fixtures in the local Files provider.

The two methods share the isolated persistent Library. The original single-page method ran after the multipage method with the latter book still present; it does not assume an empty library. Its complete accepted method and single-page position assertions remain unchanged. It selected the original exact 35-byte fixture, verified `A synthetic page selected in Files.`, page 1/1 and disabled Previous/Next before and after close/process-relaunch/reopen, then closed the reader.

A separate **read-only** inspection of each isolated app's `Documents/NativeLibrary/library.json` and managed files confirmed:

- Exactly the two expected synthetic entries in each unique app container; non-null last-read times.
- Multipage persisted offsets 4656 and 1565, both strictly greater than zero.
- The advanced/restored full actual page text occurs uniquely in the original fixture at exactly that persisted offset. Its bytes match the source slice, and the full managed book matches the original fixture byte-for-byte and by SHA-256/content digest.
- iPad actual page text: 2358 bytes, SHA-256 `5044861c9b9e38856f3572f7f29357434c4933eedc3f05e374a837895ad2fcbb`.
- iPhone actual page text: 820 bytes, SHA-256 `51c6cc29ee7d8d4d55145228dccfd82eff646d68666fec8da50b6b08ba804951`.
- Single-page persisted offset 0, progress 1, matching original 35 bytes on both devices.
- Index hashes remained identical before/after inspection. The harness did not seed or write any index or managed book; all entries came from real picker imports. Only safe projections were retained, not the raw indexes.

The fixture is ASCII, so its byte position equals its UTF-16 offset. Device page counts legitimately differ with layout. This checks exact restoration independently on each device, not cross-device page-number equivalence.

## Scope, fixtures and environment

Only these source files were edited:

- `ios-native/scripts/private_epub_ui/DocumentPickerTests.swift`: retain the accepted 35-byte test; add real-picker multipage navigation, exact restoration assertions and safe evidence attachments.
- `ios-native/scripts/validate_document_picker.sh`: generate/stage a second distinct deterministic fixture; atomically refuse existing provider paths; track owned paths before content copy and remove them with EXIT; support sequential destinations with jobs 2 and build reuse; retain unique bundle ID; report an actionable error for an uninitialized Files provider.

All additional tracked evidence is confined to this `picker-multipage/` directory. The preceding `../ipad-picker/` acceptance and its failures were not modified. No production iOS, Android, Gradle, adb, physical device or user simulator was operated on. No new package, private book, model output, provider/model request or commit was introduced.

Fixtures:

| File | Bytes | SHA-256 |
| --- | --- | --- |
| InkflowPickerSample.txt | 35 | `49e07d579ec0d916582fad51092d332c0222f452766f126e6a88a7e06fd94598` |
| InkflowPickerMultiPage.txt | 30500 | `530aee2efedcca04c2db19aa8542fcb1fce5d016ade891f15ae8452c608a77ca` |

The second fixture contains 100 deterministic, uniquely numbered public synthetic paragraphs. Both filenames are no-clobber staged in the system Files local provider. Both owned paths were confirmed removed on **both** devices after EXIT. Six final-script cleanup/control-flow probes passed: success, simulated xcode failure, conflict at the second path, conflict at the first path, sequential build reuse, and missing provider directory. These use local command stubs and **are not UI test passes**. Preexisting conflict bytes were preserved; an owned first fixture was removed if the second conflicted. See `fixture-cleanup-probes.json`.

Environment: Xcode **26.4 (17E192)**, macOS build environment **26.7**, arm64, already installed iOS Simulator runtime **26.4 (23E244)**, English/en_US, portrait. Reused the existing `private_epub_ui/make_project.rb` source-only Debug harness and locked cached ZIPFoundation; no runtime/package download or Gradle build was needed. `linkage.txt` records the real built app's dynamic dependencies and no InkflowCore/SharedCore framework. SharedCore linkage is therefore outside this acceptance.

- Isolated iPad: `Inkflow M7 iPad Picker 2026-12-03`, `37385ADC-DA89-4B00-9E67-50285CFAD465` (reused previous synthetic-only picker simulator).
- Isolated iPhone: `Inkflow M7 iPhone Picker Multipage 2026-12-03`, `A67D8438-75A4-49D0-96EA-4A0D433C9489` (created from installed model/runtime).
- Unique app bundle: `com.inkflow.native.validation.picker1947C01BB0E741BC9774ADDA5D489715`.
- Work directory: `/var/folders/sx/688jp_316pdf2_crtd6lnvv80000gn/T/inkflow-picker.2irNix`.
- Raw iPad bundle: `picker.xcresult` in that work directory.
- Raw iPhone bundle: `picker-A67D8438-75A4-49D0-96EA-4A0D433C9489.xcresult` in that work directory.

Both owned simulators were shut down after verification; their isolated synthetic app data and raw result bundles are retained. The preexisting dedicated user iPad/iPhone remained shutdown and were not used, erased, deleted or modified. See `simulator-final-state.json`. Tested Swift, script revision linkage, production Swift snapshot, app binary and fixture hashes are in `source-and-fixture-hashes.json`; each retained attachment has its source identity and SHA-256 in the device's `attachments.json`.

## Interruption and recovery

The initial two-destination runner completed iPad **2/2**, then exited **1** trying to stage the first iPhone fixture because that fresh simulator had no `File Provider Storage` directory. No iPhone test started. EXIT removed the iPad fixtures. The exact observed error is recorded in `attempt-history.json` alongside the successful xcode logs; it is a staging failure, not a failed assertion or iPhone UI attempt.

Launching **Files (`com.apple.DocumentsApp`) only on the isolated iPhone** initialized the directory. Both synthetic fixtures were then staged with the same no-clobber/ownership/EXIT rules, and the identical compiled app/test build ran via `test-without-building`, **2/2 passed**, with both paths removed afterward. `iphone-resume-command.txt` preserves this exact command and setup. There was no new compile, test-source change, runner uninstall, seeded import or weakened assertion during recovery.

The runner's final revision adds an explicit diagnostic/exit-2 directory guard. The final guard and unchanged other staging paths were verified by the six command-stub probes; a second full two-device invocation of that final guard-only revision was not performed. The actual accepted UI source is byte-identical to the tested snapshot. `bash -n` and scoped `git diff --check` passed.

Successful logs include Xcode `IDELaunchParametersSnapshot` / `DebuggerVersionStore.StoreError` / `no debugger version` diagnostics; they caused no test failure and are retained. Earlier single-page iPad interaction/stale-runner failures remain documented separately in `../ipad-picker/acceptance.md`.

## Uncovered

Physical iPad/iPhone, SharedCore compilation/link/runtime, rotation, split view, locale/font-size changes and resulting repagination, additional OS versions, cloud/third-party Files providers, cancellation, multi-select, duplicate import/error handling, PDF/EPUB picker imports, private EPUBs, speech/AI behavior, full M7 parity, and repeated-run stability are not covered. Only full-width portrait local Files TXT import and same-layout page-3 process-relaunch restoration were accepted here.
