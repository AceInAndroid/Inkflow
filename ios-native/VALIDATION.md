# Current M7 Skill Files increment — 2026-12-03

System Files input now feeds the existing editor → shared-codec preview → explicit confirmation flow. The [scoped acceptance](validation/2026-12-03/skill-files/acceptance.md) records Foundation91/91, actual production SharedCore iPhone/iPad31/31 each, and a single frozen full UI matrix5/5 each (four languages plus real Files). Sheet text height is measured with actual system accessibility size; previous failed attempts and the earlier root-only font gap remain recorded. A screenshot found the small-phone English system large title truncates; operation passes do not establish zero layout defects. WiFi Skill import, defaults/bindings, backup/sync, provider sends/tasks and full M7 parity remain open.

# Current M7 custom Skill increment — 2026-12-03

See [the scoped acceptance record](validation/2026-12-03/custom-skills/acceptance.md) for the configured shared registry, Swift store/import-preview/export UI and fresh results: core417, Foundation78, iPhone/iPad targeted SharedCore18 each, source-only1, and four-language UI workflows4 each. The UI screenshot audit found that requesting accessibility3 on the temporary root does not establish actual sheet font scaling; real system large text remains unverified. Provider sending, tasks, Files/WiFi, bindings and backup/sync remain separate M7 gaps. Earlier records below retain their original scope and dates.

# EPUB whole-book local search — 2026-11-29

This is the current search-slice source/test snapshot on top of EPUB batch
`aeed9a6d`. All previous 41/57/73/77-test records below describe earlier snapshots.
The bounded local-search increment does not establish full M7 parity or broaden
EPUB/CSS acceptance. Naval negative margins remain unsupported; no private book
text, archive, image or model output was added or used as a search fixture.

## Implemented behavior and regression evidence

- `EpubSearch.swift` searches the validated immutable `EpubPublication` canonical
  text on a detached cancellable worker. Explicit Search/Return submits; typing,
  opening, stopping and dismissing do not navigate. Search has no I/O/network/model
  dependency and never reparses archives. Main-actor state only publishes results.
- Literal case-sensitive UTF-16 KMP supports overlaps, with no regex, Unicode
  normalization or cross-chapter matching. A per-chapter grapheme boundary table
  prevents partial ZWJ emoji, combining sequences and CRLF anchors without repeated
  whole-cluster scans for every candidate. Cancellation checks occur per chapter,
  during boundary construction and about every 1024 scanned units.
- Queries are 1–256 UTF-16 units, not whitespace-only and without U+FFFC. Results
  stop at 200 hits or 64 Mi UTF-16 scanned units and disclose which cap was reached.
  Snippets contain only local canonical text, at most 352 units (query plus up to
  48 units each side), rounded inward to whole graphemes. Image markers display
  as spaces; no OCR. Displayed chapter titles are at most 128 units.
- Hits retain projection v2, archive/chapter hashes, spine occurrence identity and
  exact UTF-16 offset/length. Duplicate paths in repeated spine occurrences yield
  distinct stable results. Selection rechecks the current published result and
  exact source identity/text before using the existing `go` / canonical reader
  anchor route. Changed/stale/forged results reject; version/hash schemas and all
  TXT/PDF anchors remain unchanged.
- Generation and cancellation gates suppress late worker completions even if an
  injected worker ignores cancellation. Row callbacks reject superseded results.
  The sheet suppresses passive page callbacks from persisting position while it
  is open. Queries/results remain transient; only explicit selection saves via
  the existing LibraryStore position boundary. Four-language UI uses semantic
  system fonts/colors. Shared bridge and provider-call boundaries are unchanged.
- Eight new host test methods cover literal/case/overlap/CJK, chapter boundaries,
  repeated occurrences/stable identity, full Unicode graphemes/chapter end,
  budgets, adversarial combining clusters, stale/forged targets, real detached
  cancellation, out-of-order completion and actual ZIP import/index persistence.
  One new UIKit method runs the actual TextKit coordinator at two font sizes and
  verifies the selected canonical chapter-end anchor through repagination.

The real-import test uses only an original tiny ZIPFoundation EPUB fixture,
including a hidden-text canary and repeated spine. It verifies no index write
while searching/cancelling, selects the second occurrence, flushes, and reconstructs
LibraryStore and reader state from disk. This is **process-state reconstruction,
not an actual app process-kill/relaunch**. The first iPhone run exposed a test-only
JSON key-order assertion (85/86); comparing decoded persisted fields after flush
fixed that assertion. The fresh final run below includes this fix and the current
result-membership gate. Its initial failed bundle remains in `/tmp` for diagnosis.

## Exact fresh verification

Xcode 26.4 (17E192), Swift 6.3, arm64; installed iOS 26.4 (23E244).
Reused `android/core/build/XCFrameworks/debug/InkflowCore.xcframework`, existing
`/tmp/inkflow-epub-images-29-derived` DerivedData and locked
`/tmp/inkflow-epub-28-packages` checkout. No framework refresh, Gradle/Android
operation, runtime download or deletion of user data/caches occurred. Only the
original dedicated iPhone/iPad simulators ran, sequentially; both are Shutdown.
Final observed free disk space: approximately 17 GiB.

| Check | Actual result / retained evidence |
| --- | --- |
| Foundation | **65/65 passed, 0 failed**; `/tmp/inkflow-search-29-foundation-verified.log`. |
| Source-only app + XCTest compile/link | **TEST BUILD SUCCEEDED**, no runtime execution; `/tmp/inkflow-search-29-source-verified.log`. |
| SharedCore iPhone 17 build + test | **86/86 passed, 0 failed/skipped/expected failures; TEST SUCCEEDED**; `/tmp/inkflow-search-29-iphone-verified.log`, `/tmp/inkflow-search-29-iphone-verified.xcresult`. |
| SharedCore iPad (A16) build + test | **86/86 passed, 0 failed/skipped/expected failures; TEST SUCCEEDED**; `/tmp/inkflow-search-29-ipad-verified.log`, `/tmp/inkflow-search-29-ipad-verified.xcresult`. |

Both actual suites include all nine new search methods and four real Kotlin
SharedCore bridge tests. Scalar exports are `/tmp/inkflow-search-29-iphone-summary.json`
and `/tmp/inkflow-search-29-ipad-summary.json`, each reporting 86 total/passed and
zero failures/skips/expected failures. These results are fresh runtime XCTest
execution, not source-check-only evidence. Build warnings concern skipped
AppIntents metadata extraction; malformed-raster diagnostics come from existing
intentional rejection fixtures.

Commands (from the repository root):

```sh
bash ios-native/scripts/test_foundation.sh
INKFLOW_PACKAGES_DIR=/tmp/inkflow-epub-28-packages \
  bash ios-native/scripts/check_swift.sh /tmp/inkflow-epub-images-29-derived source-only
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=75AD4C60-8B3A-466B-8F5E-6C6DA798E70E' \
  -derivedDataPath /tmp/inkflow-epub-images-29-derived \
  -clonedSourcePackagesDirPath /tmp/inkflow-epub-28-packages \
  -disableAutomaticPackageResolution -onlyUsePackageVersionsFromResolvedFile \
  -resultBundlePath /tmp/inkflow-search-29-iphone-verified.xcresult \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO build test
xcrun xcresulttool get test-results summary \
  --path /tmp/inkflow-search-29-iphone-verified.xcresult
```

The iPad invocation substituted destination
`22439CA5-0334-4DA2-962E-EB544555CA17` and result bundle
`/tmp/inkflow-search-29-ipad-verified.xcresult`. Logs and result bundles remain
outside the repository. `ruby ios-native/scripts/generate_project.rb` registered
the new source/test; the generator and source-check script needed no logic edits.
The Foundation script registers both new files in its isolated package.

## Search-slice write set and remaining scope

Exactly eight paths; parent owns review, staging, commit and push:

```text
ios-native/InkflowNative/EpubSearch.swift
ios-native/InkflowNativeTests/EpubSearchTests.swift
ios-native/InkflowNative/EpubReaderView.swift
ios-native/InkflowNative/InterfaceStrings.swift
ios-native/InkflowNative.xcodeproj/project.pbxproj
ios-native/scripts/test_foundation.sh
ios-native/README.md
ios-native/VALIDATION.md
```

Final hygiene: `git diff --check -- ios-native` passed; the generator was
idempotent. Exactly these eight UTF-8 text paths are modified/new, with no trailing
whitespace, NUL or private-key/token markers, no temporary build/book artifacts
and zero iOS paths staged. Final source hashes are retained outside the repository
in `/tmp/inkflow-search-29-final-source-manifest.json`.

No dependency, package-lock, third-party-license or shared framework change.
Search does not implement case-insensitive/fuzzy search, cross-chapter phrases,
OCR, durable search history, an asynchronous on-disk index, or matches beyond its
explicit caps. Full SwiftUI search taps/keyboard/dismissal/VoiceOver/rotation matrix,
actual process-kill/relaunch, large-book performance profiling and physical
hardware remain unverified. EPUB CSS inheritance/cascade/contrast and unsupported
content boundaries below remain in force; this is no broader EPUB acceptance or
full M7 claim.

---

# Final EPUB review P2 hardening — 2026-11-29

This is the historical adapter-hardening snapshot committed in aeed9a6d. The
current search-slice evidence is above; the 73-test illustration record below
and all preceding bundles remain historical evidence for their earlier snapshots.
No EPUB/CSS format support was broadened to bypass these review findings.

## Fixes and focused regressions

- Replaced lazy comment regex and repeated remaining-suffix trimming with bounded
  forward byte cursors. Comment removal and rule/declaration traversal are linear
  passes, with task cancellation checked about every 1024 scanned bytes and
  per rule/declaration. Unterminated comments reject. Numeric length tokens are
  bounded to 64 bytes before regex matching to prevent oversized numeric inputs
  from introducing another unbounded pattern match.
  The regression uses `"/*a"` repeated 333,333 times, 80,000 `p{margin:0}` rules,
  a closed long comment, comments inside property names and an oversized length.
  A separate real LibraryStore test cancels a large-CSS import, verifies staging
  removal and confirms the next queued serial import persists and reloads.
  Its 20 ms delay gives the tiny XML/stored CSS path time to start; this is not
  an instruction-level probe proving the exact byte at cancellation.
- Without a viewBox, SVG requires both explicit positive numeric root dimensions
  equal to its single child image dimensions. Missing/percentage/mismatched
  dimensions reject for inline and external wrappers. Matching dimensions remain
  accepted; viewBox-backed wrappers retain their previous full-image validation.
- Same-block explicit foreground and background normalize the already supported
  named/six-digit RGB colors. Equal effective `color` and `background` or
  `background-color` reject for inline, embedded and linked stylesheets. Tests
  cover mixed-case hex/names, alias colors, declaration order/overrides and
  three-digit hex refusal, plus unequal-color controls. Three-digit hex remains
  unsupported. **No claim of full inheritance, cross-rule cascade or low-contrast
  detection is made.**
- Projection remains v2: accepted canonical text, raster identities and anchors
  are unchanged. Books now failing these stricter checks produce explicit errors;
  TXT/PDF and shared AI/model-call boundaries are unchanged.

## Exact fresh verification

Xcode 26.4 (17E192), Swift 6.3, ARM64, installed iOS 26.4 (23E244).
No runtime download, Android/Gradle action, or user-data/cache deletion occurred.
Only the existing dedicated iPhone/iPad simulators ran, sequentially; both are
Shutdown. Final observed free disk space is approximately 17 GiB.

| Check | Actual result / retained evidence |
| --- | --- |
| Foundation | **57/57 passed, 0 failed**; `bash ios-native/scripts/test_foundation.sh`; `/tmp/inkflow-epub-p2-29-foundation-final.log`. |
| Source-only app/tests compile-link | **TEST BUILD SUCCEEDED**; `/tmp/inkflow-epub-p2-29-source.log`; no runtime tests in this check. |
| Actual SharedCore iPhone build + test | **77/77 passed, 0 failed/skipped/expected failures; TEST SUCCEEDED**; `/tmp/inkflow-epub-p2-29-iphone.log`, `/tmp/inkflow-epub-p2-29-iphone.xcresult`. |
| Actual SharedCore iPad build + test | **77/77 passed, 0 failed/skipped/expected failures; TEST SUCCEEDED**; `/tmp/inkflow-epub-p2-29-ipad.log`, `/tmp/inkflow-epub-p2-29-ipad.xcresult`. |
| Final hygiene | `git diff --check -- ios-native` passed; all 28 proposed paths are UTF-8 text without trailing whitespace, NUL or private-key markers. Both fresh summaries report 77 passes with zero failures/skips/expected failures; private harness sources match 8/8 hashes. Zero iOS paths staged. |
| Private Naval | **2/2 passed** with current byte-identical production sources; `/tmp/inkflow-naval-p2-29-private.log`. Whole-book import still **unsupportedEPUB due to negative margins**, with empty/populated libraries and staging unchanged. This is refusal/transaction evidence, not book acceptance. |

Commands used the existing `/tmp/inkflow-epub-images-29-derived` DerivedData and
`/tmp/inkflow-epub-28-packages` locked package checkout. Source-only command:

```sh
INKFLOW_PACKAGES_DIR=/tmp/inkflow-epub-28-packages \
  bash ios-native/scripts/check_swift.sh /tmp/inkflow-epub-images-29-derived source-only
```

Actual SharedCore command (run for each destination and corresponding result path):

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=75AD4C60-8B3A-466B-8F5E-6C6DA798E70E' \
  -derivedDataPath /tmp/inkflow-epub-images-29-derived \
  -clonedSourcePackagesDirPath /tmp/inkflow-epub-28-packages \
  -disableAutomaticPackageResolution -onlyUsePackageVersionsFromResolvedFile \
  -resultBundlePath /tmp/inkflow-epub-p2-29-iphone.xcresult \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO build test
```

The iPad destination was `22439CA5-0334-4DA2-962E-EB544555CA17` and its result
bundle was `/tmp/inkflow-epub-p2-29-ipad.xcresult`. The real unchanged framework
was `android/core/build/XCFrameworks/debug/InkflowCore.xcframework`, not a stub.
The only build warnings were skipped AppIntents metadata extraction. Runtime
ImageIO diagnostics for intentionally corrupt raster fixtures were expected;
all integrity-rejection tests passed.

Scalar summaries: `validation/2026-11-29/epub-p2-iphone-summary.json` and
`validation/2026-11-29/epub-p2-ipad-summary.json`, exported with
`xcrun xcresulttool get test-results summary`. Private fixture-free harness path:
`/tmp/inkflow-naval-p2-29-harness-path.txt`; eight-source SHA-256 manifest:
`/tmp/inkflow-naval-p2-29-source-manifest.json`. No publication content/archive,
raster or model output was added to the repository/logs.

## This final hardening write set

- `ios-native/InkflowNative/EpubXML.swift`
- `ios-native/InkflowNativeTests/EpubTests.swift`
- `ios-native/README.md`
- `ios-native/VALIDATION.md`
- `ios-native/validation/2026-11-29/epub-p2-iphone-summary.json`
- `ios-native/validation/2026-11-29/epub-p2-ipad-summary.json`

All earlier uncommitted adapter files, exact ZIPFoundation 0.9.21 lock and MIT
notice remain part of the complete EPUB batch. Parent owns review, staging,
commit and push. No iOS paths were staged by this task.

## Complete suggested EPUB batch commit scope

The following 28 paths cover the earlier adapter, illustration extension and this
final hardening. Include the exact package lock, complete third-party notice and
all six scalar summaries (older summaries are explicitly historical). Do not add
DerivedData, xcresult bundles, private harnesses or publication data from `/tmp`.

```text
ios-native/InkflowNative.xcodeproj/project.pbxproj
ios-native/InkflowNative.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved
ios-native/InkflowNative/EpubArchive.swift
ios-native/InkflowNative/EpubModels.swift
ios-native/InkflowNative/EpubRaster.swift
ios-native/InkflowNative/EpubReaderView.swift
ios-native/InkflowNative/EpubXML.swift
ios-native/InkflowNative/InterfaceStrings.swift
ios-native/InkflowNative/LibraryStore.swift
ios-native/InkflowNative/NativeReaderViews.swift
ios-native/InkflowNative/NativeRootView.swift
ios-native/InkflowNative/ReaderView.swift
ios-native/InkflowNative/TextPageLayout.swift
ios-native/InkflowNativeTests/EpubTests.swift
ios-native/InkflowNativeTests/TextPageLayoutTests.swift
ios-native/README.md
ios-native/ThirdParty/README.md
ios-native/ThirdParty/ZIPFoundation-LICENSE.txt
ios-native/VALIDATION.md
ios-native/scripts/check_swift.sh
ios-native/scripts/generate_project.rb
ios-native/scripts/test_foundation.sh
ios-native/validation/2026-11-28/epub-ipad-summary.json
ios-native/validation/2026-11-28/epub-iphone-summary.json
ios-native/validation/2026-11-29/epub-images-ipad-summary.json
ios-native/validation/2026-11-29/epub-images-iphone-summary.json
ios-native/validation/2026-11-29/epub-p2-ipad-summary.json
ios-native/validation/2026-11-29/epub-p2-iphone-summary.json
```

## Remaining boundaries

Naval negative margins remain unsupported. CSS inheritance/cascade/contrast,
large-book profiling, arbitrary EPUB acceptance, the full SwiftUI file-picker/
touch/VoiceOver/restoration matrix, physical devices, release/signing and full
M7 parity remain unverified/unsupported as detailed below. Required-resource
CRC/length/limits do not constitute strict whole-archive directory validation.

---

# Historical M7 native EPUB illustrations and review fixes — 2026-11-29

This is a bounded extension of the previous frozen adapter. It does not claim
full M7 parity or acceptance of the private Naval book. Historical records below
validate their own earlier snapshots, not this extension.

## Delivered changes and migration

- JPEG/PNG/single-frame GIF resources pass required-resource ZIP CRC/actual-length
  checks and bounded ImageIO type/completeness/size validation and decoding on
  the existing worker. Immutable decoded CGImages reach UIKit; no encoded image
  decoding, ZIP/XML parsing or copy work was added to the UI commit path.
- Inline SVG and local manifest-declared SVG resources support a single image-only
  wrapper referencing a validated local raster with full-image geometry. No SVG
  renderer, script, WebView, network or custom ZIP implementation was introduced.
  Vectors, text, crop/transform/filter/event constructs and reference cycles reject.
- TextKit measurement and display share attributed strings and native attachments.
  Images fit without cropping; captions/alt text remain in the canonical string.
  Four-language disclosure explains simplified layout/colors and absent image
  transcription for speech/context. Image zoom/OCR/author fidelity are not claimed.
- Projection v2 binds image offsets, paths and raster hashes into chapter identity;
  one image occupies one UTF-16 object character. Identical text-only v1 hashes
  and spine occurrence identities can migrate; v1 image/future/stale positions
  reject. Existing TXT/PDF storage and anchor logic remain unchanged.
- Independent review P2 fixes: html-root visibility/style validation; finite,
  nonnegative verified spacing inline/in stylesheets (negative/expressions reject);
  validated projection and CSS caches keyed by normalized path, with per-occurrence
  spine identity and cumulative projection/illustration budgets retained.
  The regression fixture uses 2048 occurrences of mostly hidden source and proves
  seven required extractions, including one shared CSS and two distinct XHTMLs.
- Harmless @page spacing and bounded publisher presentation declarations are
  simplified. Stylesheet visibility/generated/unknown rules still reject.
  Visibility-hidden containers with children reject to avoid losing overrides.

## Private real-book check

Authorized source: unique Downloads `.epub` with exact prefix `纳瓦尔宝典`,
651,242 bytes, EPUB 2.0. **Full publication/import remains explicitly unsupported**
due to negative margin declarations in linked publisher CSS. Neither stylesheets
nor content were changed or bypassed for import. A separate in-memory structural
diagnostic (not acceptance) verified 16 raster resources, 66 spine body projections,
16 illustration occurrences and one embedded @page stylesheet; 65 linked-style
occurrences are refused by the conservative CSS profile.

The actual LibraryStore/worker import test covers both empty and populated
libraries: unsupportedEPUB, no new book, no index/file change, reload unchanged,
no staging residue, source hash unchanged. **2/2 private host XCTest passed** in
`/tmp/inkflow-naval-images-29-private-verified.log`. Harness path:
`/tmp/inkflow-naval-images-29-harness-path.txt`; byte-identical production-source
manifest: `/tmp/inkflow-naval-images-29-source-manifest-verified.json`. No archive, raster,
book excerpt, projected text or model output was written to the repository/logs.

## Verification

Final production and test snapshot: Xcode **26.4 (17E192)**, Swift **6.3**,
Apple Silicon, iOS **26.4 (23E244)**. All results below are fresh, with no skipped
or expected failures. Earlier `*-iphone.xcresult`, `*-ipad.xcresult` and
`*-ipad-final.xcresult` bundles are retained first-pass evidence; the authoritative
bundles for this final source/test snapshot end in **`-verified.xcresult`**.

| Check | Exact result / evidence |
| --- | --- |
| Foundation host XCTest | **53/53 passed, 0 failed.** `bash ios-native/scripts/test_foundation.sh`; `/tmp/inkflow-epub-images-29-foundation-verified.log`. Does not execute UIKit/Kotlin. |
| Source-only app + tests compile/link | **TEST BUILD SUCCEEDED.** `/tmp/inkflow-epub-images-29-source-verified.log`. This command does not run tests. |
| Real SharedCore app + tests compile/link | **TEST BUILD SUCCEEDED.** `/tmp/inkflow-epub-images-29-shared-verified.log`. Uses the existing actual InkflowCore arm64 simulator framework, without Gradle/stubs. |
| iPhone 17 SharedCore build + test | **TEST SUCCEEDED; 73/73 passed, 0 failed/skipped/expected failures.** `/tmp/inkflow-epub-images-29-iphone-verified.log`, `/tmp/inkflow-epub-images-29-iphone-verified.xcresult`. |
| iPad (A16) SharedCore build + test | **TEST SUCCEEDED; 73/73 passed, 0 failed/skipped/expected failures.** `/tmp/inkflow-epub-images-29-ipad-verified.log`, `/tmp/inkflow-epub-images-29-ipad-verified.xcresult`. |
| Private real-book checks | **2/2 passed**, proving explicit unsupported result and atomic refusal, plus separate structural diagnostics. Not counted as real-book acceptance. Final harness production sources match all **8/8** repository source hashes. |
| Hygiene | `git diff --check -- ios-native`, all iOS text-file trailing whitespace, Ruby/Bash syntax, plist parsing, credential-pattern/binary-artifact scan and unchanged upstream MIT notice comparison passed. |
| Project membership | **17 app / 7 test Swift files**. Generator is idempotent, project SHA-256 `b36590e4d265acaebd7379c1c7cd5f37fbf88416b9fc255afe264107bff2eaa9`. |

The only compile warnings were AppIntents metadata extraction skipped because no
AppIntents dependency exists. No runtime download or Android device/Gradle action
was performed. Dedicated iPhone `75AD4C60-8B3A-466B-8F5E-6C6DA798E70E` and iPad
`22439CA5-0334-4DA2-962E-EB544555CA17` ran sequentially and are now **Shutdown**.
No user data, other simulator or existing cache was removed. Final observed free
disk space was approximately **22 GiB**; prior/final XCTest bundles remain intact.

Scalar summaries exported with `xcrun xcresulttool get test-results summary`:
`ios-native/validation/2026-11-29/epub-images-iphone-summary.json` and
`ios-native/validation/2026-11-29/epub-images-ipad-summary.json`.

Exact compile command (ran both `source-only` and `shared-core`):

```sh
INKFLOW_PACKAGES_DIR=/tmp/inkflow-epub-28-packages \
  bash ios-native/scripts/check_swift.sh /tmp/inkflow-epub-images-29-derived shared-core
```

Exact runtime command, with each destination/result path above:

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=75AD4C60-8B3A-466B-8F5E-6C6DA798E70E' \
  -derivedDataPath /tmp/inkflow-epub-images-29-derived \
  -clonedSourcePackagesDirPath /tmp/inkflow-epub-28-packages \
  -disableAutomaticPackageResolution -onlyUsePackageVersionsFromResolvedFile \
  -resultBundlePath /tmp/inkflow-epub-images-29-iphone-verified.xcresult \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO build test
```

The twelve additional XCTest methods over the frozen 61-method batch cover the
three review regressions, raster integrity/type/expansion, unsafe/hidden references,
local inline/external SVG grammar and cycles, safe @page CSS, v1 migration/image
hash identity, failed image import rollback, actual native attachment layout under
size/font changes, and stale image-resource callbacks. Existing import/dedup/repair/
reopen and cross-chapter reflow/race tests now carry actual decoded illustrations.
No copyrighted fixture is included.

## This extension's exact file write set

- `ios-native/InkflowNative/EpubModels.swift`
- `ios-native/InkflowNative/EpubXML.swift`
- `ios-native/InkflowNative/EpubArchive.swift`
- `ios-native/InkflowNative/EpubRaster.swift` (new)
- `ios-native/InkflowNative/EpubReaderView.swift`
- `ios-native/InkflowNative/NativeReaderViews.swift`
- `ios-native/InkflowNative/TextPageLayout.swift`
- `ios-native/InkflowNative/InterfaceStrings.swift`
- `ios-native/InkflowNativeTests/EpubTests.swift`
- `ios-native/InkflowNativeTests/TextPageLayoutTests.swift`
- `ios-native/InkflowNative.xcodeproj/project.pbxproj`
- `ios-native/scripts/test_foundation.sh`
- `ios-native/README.md`
- `ios-native/VALIDATION.md`
- `ios-native/validation/2026-11-29/epub-images-iphone-summary.json`
- `ios-native/validation/2026-11-29/epub-images-ipad-summary.json`

The existing project generator already discovers the new Swift file; no additional
generator or source-check-script change was required for this extension. Earlier
uncommitted EPUB-batch files, lock/license and unrelated Android/parent edits were
preserved. SharedCoreBridge and AI request boundaries were unchanged.

## Remaining / unverified

No general CSS cascade, negative spacing, general SVG, animation, table/math,
DRM/fixed-layout, DTD support, EPUB CFI or arbitrary real-book acceptance. Required
resources alone are validated; this is not strict whole-directory ZIP validation.
Raster/decoded/projection limits are defined in README; large-book/peak-memory
profiling and background/foreground stress are not performed. TextKit pagination
continues on the UI thread using the existing reader boundary. Runtime tests
exercise actual UIKit coordinators/models, not an end-to-end SwiftUI file-picker,
VoiceOver, touch/zoom, appearance/language matrix or physical device acceptance.
Device/release/signing/distribution builds are not covered. No AI call or Android/
Gradle/device action was made. Parent owns independent review and commit/push.

---

# Historical private Naval check before raster/CSS extension — 2026-11-29

**Result: explicitly unsupported; not accepted for reading.** The authorized
local source was the unique `.epub` in Downloads with exact filename prefix
`纳瓦尔宝典` (651,242 bytes, EPUB 2.0). No archive, book excerpts, projected book
text or model output was added to the repository or printed in validation logs.

- Used byte-identical copies of the existing production `LibraryStore`, EPUB
  worker/archive/XML/projection and supporting Foundation sources in a private
  temporary macOS XCTest package, with the existing exact 0.9.21 SPM lock. All
  seven copied production source SHA-256 values were checked against the live
  worktree before and after execution. No implementation or repository test was
  modified. Repository dependency configuration was unchanged; no runtime was
  installed by this check.
- Invoked the real `LibraryStore.importFilesAsync` path twice: an empty temporary
  library and a temporary library containing an original sentinel TXT book. Both
  returned `importFailed` with `EpubError.unsupported` / `unsupportedEPUB` and no
  imported book. Reloading each library preserved its expected state.
- Pinpointed the first rejection through the existing archive/XML/CSS methods:
  **the first spine's embedded stylesheet contains `@page`, which the current
  conservative CSS profile rejects** (`EpubCSS.stylesheet`). The first spine
  also contains SVG cover content unsupported by the current text projection;
  its projection independently rejects rather than silently dropping content.
  This is an adapter support boundary, not evidence that the publication itself
  is corrupt or fixed layout. No validation policy was relaxed for this book.
- Verified no partial transaction: the empty library directory remained empty;
  the populated library's index bytes, book objects, stored sentinel text and
  filename set remained unchanged; reload matched; no new EPUB staging file
  remained. The source archive SHA-256 was unchanged.
- Final private host run: **2 XCTest methods, 0 failures**. Log:
  `/tmp/inkflow-naval-29-private-check.log`. Reproduction harness:
  `/tmp/inkflow-naval-private-29-f5v4n7vd` (private code only, no book copy).
  Command: `xcrun swift test --package-path <harness> --force-resolved-versions`.
  An initial diagnostic assumed a linked stylesheet; it hit the earlier embedded
  rule instead. The diagnostic was corrected and rerun without production changes.
  This host check does not claim file-picker/device UI or successful book reading.

The prior final iPhone/iPad 61/61 `.xcresult` bundles, logs and committed-intended
summary JSON files were preserved. No simulator, Android or Gradle command and
no AI/model call was used for this follow-up. This follow-up writes only
`ios-native/VALIDATION.md`; frozen production sources, tests and project remain
unchanged. No optional real-book test or fixture was added to the repository.

---

# Historical M7 text-only EPUB adapter — 2026-11-28

This increment implements a native **simplified reflowable text** adapter. It is
not full EPUB conformance or M7 parity. Earlier 41-device/25-host-test results
below apply to the previous batch (50168de0), not this increment. Only
`ios-native/` was written; Android/core production code, Gradle, AI boundaries
and devices were not changed or invoked. Existing iOS 26.4 runtime/devices and
the actual prebuilt Debug InkflowCore XCFramework were reused.

## Delivered implementation and rejection boundary

- ZIPFoundation **exact 0.9.21**, locked to
  `e7048f0569f0ba37df26f8357f560b9d25e9a284`. Its full MIT notice is retained and
  bundled in the App; SPM supplies the upstream privacy resource. No ZIP parser,
  ZIP patch, fake header/framework, HTML renderer or new model transport exists.
- EPUB 2/3 package/spine, XHTML text projection, EPUB 3 nav / EPUB 2 NCX,
  visible fragment TOC targets and default list markers. The real TextKit reader
  supports page jumps within the chapter, previous/next across chapters, font
  reflow, selection, local speech and explicit frozen context preparation.
  A persistent localized banner explains simplified author typography.
- Archive SHA-256 duplicate/repair behavior; off-main bounded copy/hash/ZIP/XML;
  main-actor serialized index commit. Cancellation/error rolls back only the
  operation's new staging/installed copy. Successful peers survive batch failure.
- Projection **v1** positions freeze archive hash, chapter-text hash, original
  spine occurrence ordinal, manifest ID/path and grapheme-safe UTF-16 offset.
  Repeated identical resources keep distinct occurrences. Stale load/display
  generations are refused. A mismatched projection/hash/identity fails explicitly.
- Required resources are checked for **CRC32, actual output length and byte
  limits**. ZIPFoundation enumeration is **not strict whole-directory validation**:
  an unreadable record can end enumeration. Unreferenced resources are not read
  or validated; an unavailable required reference fails. Listed encryption/rights
  resources, symlinks and normalized duplicate file paths reject the book.
- XML accepts UTF-8/BOM UTF-16 and refuses DTD/entity declarations, processing
  instructions and xml:base. Required references cannot escape the archive or
  load a network URL. No scripts run. Fixed layout, linear=no, DRM/encryption,
  media overlays, required scripting/remote resources, unknown body elements,
  images/SVG/math/tables, ruby/sub/sup and custom list numbering fail closed.
- Hidden/aria-hidden/inline display:none/visibility:hidden subtrees do not enter
  chapter text, fragments, speech or shared context. CSS accepts a small
  presentation-only whitelist; stylesheet hiding/generated/unknown properties
  reject the publication rather than silently leaking or dropping visible text.
  Many ordinary EPUBs will be explicitly rejected by this first narrow profile.
- Limits: 64 MiB archive, 4096 enumerated entries, 1 MiB metadata/CSS/TOC resource,
  4 MiB chapter, 64 MiB distinct required bytes, independent 64 MiB projected text
  including repetitions, XML depth 128 / 100,000 nodes / 4 MiB decoded text per
  resource, and 2048 spine occurrences. No archive-named extraction paths exist.

## Fresh verification of this increment

| Check | Exact result / evidence |
| --- | --- |
| Final Foundation host XCTest | **43/43 passed, 0 failed.** `ios-native/scripts/test_foundation.sh`; `/tmp/inkflow-epub-28-foundation-final.log`. Excludes UIKit/Kotlin execution. |
| Final SharedCore Swift check | **TEST BUILD SUCCEEDED.** `INKFLOW_PACKAGES_DIR=/tmp/inkflow-epub-28-packages ios-native/scripts/check_swift.sh /tmp/inkflow-epub-28-derived shared-core`; `/tmp/inkflow-epub-28-shared-check.log`. Real SPM app/test compile and real Native simulator link. |
| Final source-only Swift check | **TEST BUILD SUCCEEDED.** Same command with `source-only`; `/tmp/inkflow-epub-28-source-check.log`. No substituted core or stub. |
| Final iPhone 17 SharedCore build + test | **BUILD SUCCEEDED; TEST SUCCEEDED; 61/61 passed, 0 failed/skipped/expected failures.** `/tmp/inkflow-epub-28-iphone-final.log`, `/tmp/inkflow-epub-28-iphone-final.xcresult`. |
| Final iPad (A16) SharedCore build + test | **BUILD SUCCEEDED; TEST SUCCEEDED; 61/61 passed, 0 failed/skipped/expected failures.** `/tmp/inkflow-epub-28-ipad-final.log`, `/tmp/inkflow-epub-28-ipad-final.xcresult`. |
| Independent result extraction | Both final bundles checked using `xcrun xcresulttool get test-results summary --path <bundle> --format json`; exact JSON retained under `validation/2026-11-28/epub-{iphone,ipad}-summary.json`. No test filter, skip or retry-until-pass flags. |
| Project / source hygiene | Generator is idempotent, SHA-256 `5a36056263b07b51fea1d9aa387401a001a046cf40e0943c40558fdc910284db`; 16 app / 7 test Swift source memberships. Ruby/Bash/plist syntax, `git diff --check` and added-file whitespace passed. MIT notice matches upstream and is present in the built App. |

AppIntents metadata extraction warnings mean there is no AppIntents framework;
they are not skipped XCTest methods. Earlier first-pass 61/61 result bundles
(without `-final`) remain under `/tmp`; the **final** evidence above includes the
last unknown-navigation-root rejection fix. No production/test source was changed
after these final builds. The latest free-space check is recorded only as a
point-in-time observation; no user data, caches or simulators were deleted.

The 20 new EPUB XCTest methods comprise 18 portable Foundation tests, one real
UIKit/TextKit chapter/reflow/late-callback test and one real SharedCore hidden-text
preparation test. Fixtures contain tiny original multilingual text plus one
attributed upstream MIT encrypted ZIP fixture; no Naval or other real book text
was copied into the repository. Tests cover EPUB2/3 and nav/NCX, content/security
rejection, actual chapter/CSS CRC corruption, resource/projection budgets, repeated
spine/Unicode identities, stale generations, concurrent deduplication, persistence,
missing-copy repair, index-failure rollback, mixed batches and in-flight staging
cancellation/cleanup followed by another successful import.

Exact final runtime command (iPhone; iPad changes only destination/result path):

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=75AD4C60-8B3A-466B-8F5E-6C6DA798E70E' \
  -derivedDataPath /tmp/inkflow-epub-28-derived \
  -clonedSourcePackagesDirPath /tmp/inkflow-epub-28-packages \
  -disableAutomaticPackageResolution -onlyUsePackageVersionsFromResolvedFile \
  -resultBundlePath /tmp/inkflow-epub-28-iphone-final.xcresult \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO build test
```

The iPad destination is `22439CA5-0334-4DA2-962E-EB544555CA17`; result is
`/tmp/inkflow-epub-28-ipad-final.xcresult`. Both dedicated simulators execute
sequentially and are shut down after testing. Xcode 26.4 (17E192), Swift 6.3,
iOS 26.4 (23E244), arm64. No runtime download, Gradle run or Android device use.
`check_swift.sh` now uses real locked SPM `build-for-testing` instead of invoking
swiftc without its package product. It uses arm64 explicitly: the generic
simulator's default universal build first failed linking the nonexistent Intel
core slice; the ARM64 rerun passed. Initial tests also exposed and fixed trailing
CSS whitespace rejection and XMLParser silently skipping external entities.
The final evidence supersedes those intermediate failures.

## Exact file write set

- `ios-native/InkflowNative/EpubModels.swift`
- `ios-native/InkflowNative/EpubXML.swift`
- `ios-native/InkflowNative/EpubArchive.swift`
- `ios-native/InkflowNative/EpubReaderView.swift`
- `ios-native/InkflowNative/LibraryStore.swift`
- `ios-native/InkflowNative/NativeRootView.swift`
- `ios-native/InkflowNative/ReaderView.swift`
- `ios-native/InkflowNative/InterfaceStrings.swift`
- `ios-native/InkflowNativeTests/EpubTests.swift`
- `ios-native/InkflowNative.xcodeproj/project.pbxproj`
- `ios-native/InkflowNative.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved`
- `ios-native/scripts/generate_project.rb`
- `ios-native/scripts/check_swift.sh`
- `ios-native/scripts/test_foundation.sh`
- `ios-native/ThirdParty/ZIPFoundation-LICENSE.txt`
- `ios-native/ThirdParty/README.md`
- `ios-native/validation/2026-11-28/epub-iphone-summary.json`
- `ios-native/validation/2026-11-28/epub-ipad-summary.json`
- `ios-native/README.md`
- `ios-native/VALIDATION.md`

## Explicitly unverified / remaining

No full SwiftUI/XCUITest file-picker, TOC-tap, scene/process-restoration or touch
selection matrix was executed. The tests exercise actual UIKit/TextKit
coordinators and persisted models, not every SwiftUI control. Author appearance,
rich/media content, broad real-book compatibility, EPUB CFI, all CSS/EPUB2 DTDs,
strict whole-directory ZIP validation, accessibility/large-type/language visual
matrix, long-book latency/memory, long-session speech/audio, physical hardware,
and new device-slice/release/signing/distribution builds remain unverified.
No private Naval-book check was performed in the November 28 increment; the
November 29 follow-up rejection/transaction check is recorded above.

TOC references to a repeated path resolve its first occurrence; previous/next
still visits each occurrence with its own stable identity. Progress is a
chapter-weighted visible-text estimate, not publisher pagination. Required
resources are eagerly parsed on import/open; TextKit pagination still runs on
the main thread using the existing reader boundary and needs large-book profiling.
Library/schema/sync compatibility with Android v22/settings v5, rich EPUB,
reader skins/full chrome, full Me/notes/actions/undo, background speech and AI
transport/tasks/coaching remain M7 work. No model was automatically invoked.
Implementation and evidence are ready for parent review; parent owns commit/push.

---

# Historical stage: M7 SharedCore iPhone/iPad runtime XCTest — 2026-11-28

**Actual simulator build and XCTest execution passed on both device models.**
This section supersedes earlier runtime-unavailable statements below. It is
bounded regression evidence, not full M7 feature/UI acceptance. The existing
installed iOS **26.4 (23E244)** runtime was used without another download. No
Android device, production source or Gradle setting was changed, and no user data
was deleted.

## Runtime scope and changes

- Created dedicated ARM64 simulators **Inkflow M7 iPhone / iPhone 17**
  (`75AD4C60-8B3A-466B-8F5E-6C6DA798E70E`) and **Inkflow M7 iPad / iPad (A16)**
  (`22439CA5-0334-4DA2-962E-EB544555CA17`), both iOS 26.4 build 23E244. Booted
  sequentially and reused one DerivedData directory; devices are retained for
  follow-up and shut down after verification.
- The existing **37 tests first passed on iPhone**, including the eight UIKit /
  TextKit methods that previously had only type-check evidence. No failures
  required a production-code change in this stage.
- Added four **real shared-core runtime tests** in
  `InkflowNativeTests/SharedCoreBridgeTests.swift` and refreshed the Xcode source
  membership. They execute the built Kotlin/Native registry, local request
  preparation, exact progress and spoiler boundary, explicit authorization /
  unknown identifier rejection, and unseen/split UTF-16 selection rejection.
  The Swift bridge's actual projections and local-preparation output are also
  exercised, preserving Japanese user input. They configure no transport and do
  not invoke `execute` or a model. The class is compiled only when the actual
  `InkflowCore` module can be imported; source-only/host checks have no substitute.
- The final full SharedCore suite is **41 tests on each simulator**, with **0
  failures, 0 skips and 0 expected failures**, confirmed independently using
  `xcresulttool get test-results summary` on both result bundles. No selection
  filter, disabled test or retry-until-pass option was used.
- Launched the real shared-core app after testing and inspected native screenshots
  of the Chinese classic Home: bottom Home/Library/Me tabs on iPhone, equivalent
  three-item sidebar on iPad. This is a root-screen launch smoke check only.
- Production Swift and shared bridge behavior are unchanged in this stage. Changes
  are the new test file, generated project membership, README and this record.

## Fresh verification

| Check | Exact result |
| --- | --- |
| iPhone 17 SharedCore `build`, then initial `test` | **BUILD SUCCEEDED; 37/37 tests passed.** Initial result `/tmp/inkflow-native-runtime-28-iphone-initial.xcresult`. |
| iPad (A16) SharedCore `build`, then complete `test` | **BUILD SUCCEEDED; TEST SUCCEEDED; 41/41 passed, 0 failed/skipped.** Result `/tmp/inkflow-native-runtime-28-ipad.xcresult`. |
| iPhone 17 final SharedCore `build test` | **BUILD SUCCEEDED; TEST SUCCEEDED; 41/41 passed, 0 failed/skipped.** Result `/tmp/inkflow-native-runtime-28-iphone.xcresult`. |
| `ios-native/scripts/test_foundation.sh` | **25 macOS XCTest cases passed, zero failures.** Executes actual Foundation/preferences/library/location sources; excludes UIKit and Kotlin/Native execution. |
| `ios-native/scripts/check_swift.sh /tmp/inkflow-native-runtime-28-swift-check shared-core` | **Passed:** all 12 app Swift sources compile/link against the real simulator slice; all 41 shared-suite XCTest methods type-check. Direct link retains the historical clang sysroot warning and exits zero. |
| Project regeneration, Ruby/Bash syntax, plist and tracked/new-file whitespace | **Passed.** 12 app / 6 test source memberships; generation idempotent, project SHA-1 `c0abad4892377a43ab762a3c6748200e4efffff8`. |

The complete simulator suite comprises 8 preferences, 5 language, 2 Home/library,
7 library recovery, 4 original library, 3 pure location, 4 shared bridge and
8 UIKit/TextKit tests. Existing actual PDF import/load fixtures execute PDFKit;
they do not exercise PDFView touch gestures. The invalid-PDF rejection fixture
prints a CoreGraphics PDF diagnostic while passing. Xcode also reports skipped
AppIntents metadata extraction because the app has no AppIntents dependency;
this is a build warning, not a skipped XCTest.

Exact final iPhone command, from the repository root:

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=75AD4C60-8B3A-466B-8F5E-6C6DA798E70E' \
  -derivedDataPath /tmp/inkflow-native-real-core-runtime \
  -resultBundlePath /tmp/inkflow-native-runtime-28-iphone.xcresult \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO build test
```

For the recorded iPad checks the destination UUID was
`22439CA5-0334-4DA2-962E-EB544555CA17`; `build` and `test` were separate invocations,
and only `test` supplied `/tmp/inkflow-native-runtime-28-ipad.xcresult` as its
result bundle. Use a fresh result path when rerunning, as Xcode does not overwrite
existing bundles.

Evidence:

- Build/test logs: `/tmp/inkflow-native-runtime-28-iphone-build.log`,
  `/tmp/inkflow-native-runtime-28-iphone-initial.log`,
  `/tmp/inkflow-native-runtime-28-ipad-build.log`,
  `/tmp/inkflow-native-runtime-28-ipad-test.log`,
  `/tmp/inkflow-native-runtime-28-iphone-test.log`.
- Parsed results: `/tmp/inkflow-native-runtime-28-iphone-summary.json`,
  `/tmp/inkflow-native-runtime-28-ipad-summary.json`.
- Host/source logs: `/tmp/inkflow-native-runtime-28-foundation.log`,
  `/tmp/inkflow-native-runtime-28-swift-check.log`.
- Inspected root-screen images: `/tmp/inkflow-native-runtime-28-iphone.png`,
  `/tmp/inkflow-native-runtime-28-ipad.png`.

## Post-test disk cleanup — 2026-11-28 09:49 +0800

Both simulator test runs had finished before cleanup; neither xcodebuild nor
xctest was running. Only these session-generated, reproducible build directories
were removed (all under `/tmp/`):

- `inkflow-native-real-core-runtime` (the shared DerivedData directory).
- `inkflow-native-runtime-28-swift-check`.
- `inkflow-native-real-core-28-check`, `inkflow-native-real-core-28-device`,
  `inkflow-native-real-core-28-source-only`,
  `inkflow-native-real-core-28-existing-config`,
  `inkflow-native-real-core-28-derived`.
- `inkflow-native-m7-followup-check`.

Their measured allocated size totaled **200.21 MiB**. Observed filesystem free
space increased **194.04 MiB**, from 15,223,410,688 to 15,426,875,392 bytes
(**14.37 GiB free**); concurrent work can affect the filesystem-wide delta.
Exact paths, sizes and observations are retained in
`/tmp/inkflow-native-runtime-28-cleanup.json`. All XCTest result bundles, logs,
summary JSON and screenshots listed above remain. Both shutdown simulators and
their data remain (approximately 2.1 GiB iPhone / 1.9 GiB iPad). The installed
runtime, pre-existing/global caches, actual shared XCFramework and concurrent
Android jobs were left intact. Repeating the documented commands regenerates
the removed build outputs; cleanup did not rerun or invalidate recorded tests.

## Final batch handoff self-check — 2026-11-28

`git diff --check -- ios-native` and the corresponding staged-diff check passed.
All 11 untracked source/test/script files also passed trailing-whitespace and
final-newline checks. Inspection of all 28 files under `ios-native/` found no
build outputs, temporary logs, user-specific Xcode state, credential files or
matches for the checked private-key/provider-token/credential-assignment
patterns. Bash/Ruby syntax checks and Info.plist/project plist validation passed.
README now separates implemented capabilities from verified acceptance, and the
older records below are explicitly historical. This final review changed only
README/VALIDATION; the runtime and host results above were not rerun for these
documentation-only edits. Commit and push are left to the parent task.

## Remaining M7 acceptance

There is no longer a missing-runtime blocker for these two simulator destinations.
The passing tests do not cover full SwiftUI state restoration after process/scene
recreation or compact/regular changes, the file-provider picker, touch/selection /
PDFView gestures, speech/audio/background behavior, all four languages and four
Home styles visually, large type/VoiceOver, long-session/large-document performance,
or physical hardware. No full XCUITest interaction matrix was run. Reader skins,
EPUB, Android v22/settings v5 compatibility and backup/sync, notes/actions/undo,
full Me features, provider transport/tasks/coaching, release assembly, signing and
distribution remain as previously documented. Full M7 parity is not claimed.

---

# Historical validation records

The sections below preserve results and blockers at their respective stages.
Statements that the runtime was unavailable, the download was still running, or
shared-core linkage / iOS XCTest execution was unverified are historical and
superseded by the completed two-device verification at the top of this file.
They are not current blockers or instructions to download the runtime again.
Later results do not imply that the interactive acceptance gaps were closed.

# Historical stage: M7 real shared-core compile/link — 2026-11-28

**Real binary build and Swift linkage passed; UIKit/XCTest runtime is still
unverified.** This section supersedes older statements below that no actual
framework was available. Android production sources and Gradle settings were not
modified. Existing concurrent Android work was preserved; only ignored build
outputs were generated there. No other process was killed or stopped.

## Changes and integration evidence

- Ran the existing opt-in Gradle target after inspecting current Android build
  logs/processes. Kotlin/Native **2.2.20** was provisioned with its matching LLVM
  19 dependency using the normal download path. No alternate compiler, stub,
  header-only substitute or Gradle configuration workaround was used.
- Output: `android/core/build/XCFrameworks/debug/InkflowCore.xcframework`, containing
  real static archives for `ios-arm64` and `ios-arm64-simulator`, about 25 MB each.
  Both slices expose the current generated `InkflowCoreApi` interface.
- The old SharedCore search path pointed to the XCFramework's parent directory.
  Compiling with that path and `INKFLOW_SHARED_CORE` reproduced **no such module
  InkflowCore**. Fixed only the iOS linking setup: `generate_project.rb` and the
  generated project now select the correct slice using conditional SDK paths in
  both app and test configurations. Source-only configuration remains available.
- `check_swift.sh` now accepts an optional second argument `shared-core`; it
  requires the actual simulator archive, enables the existing bridge conditional,
  propagates the module search path to XCTest type-checking, and links InkflowCore
  and libc++. Also checked its source-only mode under macOS's bundled Bash.
- **No changes to `SharedCoreBridge.swift` or `SpeechController.swift` were
  necessary.** No AI request/provider invocation was added. All bridge calls
  remain at the existing explicit local-preparation boundary.

## Fresh commands and exact results

| Command / check | Result and limit |
| --- | --- |
| From `android/`: `./gradlew :core:assembleInkflowCoreDebugXCFramework -PenableIos=true --console=plain` | **BUILD SUCCESSFUL in 45s**, 6 actionable tasks executed: both Native compilations, both framework links and actual XCFramework assembly completed. Gradle deprecation warnings remain. This does not execute core tests. |
| `ios-native/scripts/check_swift.sh /tmp/inkflow-native-real-core-28-check shared-core` | **Passed:** all 12 app Swift sources compiled/linked against the real simulator slice with `-D INKFLOW_SHARED_CORE`; all **37 XCTest methods** type-checked with that module dependency. `vtool`: IOSSIMULATOR, minimum iOS 17.0, SDK 26.4. |
| Direct `swiftc` device command below | **Passed:** all 12 app sources compiled/linked against the real device slice. `vtool`: IOS, minimum iOS 17.0, SDK 26.4. Unsigned validation executable only; no device install/run/archive acceptance. |
| `nm` on both executables | **Passed:** each includes `_OBJC_CLASS_$_InkflowCoreInkflowCoreApi`, the Kotlin implementation and ObjC-to-Kotlin thunk for `prepareReadingRequest`, and `_Kotlin_initRuntimeIfNeeded`. This establishes actual static linkage beyond import/header type-checking. It does not execute those functions. |
| `ios-native/scripts/check_swift.sh /tmp/inkflow-native-real-core-28-source-only` | **Passed:** source-only compilation/link and all 37 XCTest source methods still type-check. Both link modes retain the existing clang sysroot warning, with exit zero. |
| `xcodebuild -project ios-native/InkflowNative.xcodeproj -scheme InkflowNativeSharedCore -configuration SharedCore -destination 'generic/platform=iOS Simulator' -derivedDataPath /tmp/inkflow-native-real-core-28-derived CODE_SIGNING_ALLOWED=NO build` | **Blocked before compilation, exit 70:** no eligible destination; Xcode reports iOS 26.4 is not installed. This is not an Xcode scheme build pass. `-showBuildSettings` also cannot resolve a destination in the current state. |
| Project parser and generation, Bash/Ruby syntax, whitespace | **Passed:** both target configurations have the two appropriate slice paths. Generator is idempotent; project SHA-1 `22e34eea2fd8b126d4a2540f72c0934c53c38151`. |

Exact additional device check, from the repository root:

```sh
mkdir -p /tmp/inkflow-native-real-core-28-device
xcrun swiftc -sdk "$(xcrun --sdk iphoneos --show-sdk-path)" \
  -target arm64-apple-ios17.0 -D INKFLOW_SHARED_CORE \
  -F android/core/build/XCFrameworks/debug/InkflowCore.xcframework/ios-arm64 \
  -parse-as-library -enable-testing -module-name InkflowNative \
  -emit-module -emit-module-path /tmp/inkflow-native-real-core-28-device/InkflowNative.swiftmodule \
  -emit-executable -o /tmp/inkflow-native-real-core-28-device/InkflowNative \
  ios-native/InkflowNative/*.swift -framework InkflowCore -lc++
```

Archive SHA-256, at this build (future rebuilds may differ):

- Device: `8e7d6a97f37bf0dd2e2e3a4ea2c77bd4a7bbc3e5eedf32ce896c4fa0e0505d24`.
- Simulator: `1f6d533f0541f614f17fad163b76d746f348d59c496eaa64a1d3ad1007e9ef10`.

Logs: `/tmp/inkflow-ios-real-core-28-build.log`,
`/tmp/inkflow-native-real-core-28-existing-config.log`,
`/tmp/inkflow-native-real-core-28-check.log`,
`/tmp/inkflow-native-real-core-28-device.log`,
`/tmp/inkflow-native-real-core-28-source-only.log`,
`/tmp/inkflow-native-real-core-28-xcodebuild.log`,
`/tmp/inkflow-native-real-core-28-settings-sim.log`,
`/tmp/inkflow-native-real-core-28-artifacts.log`.

## Runtime handoff and remaining scope

The parent's already-running `xcodebuild -downloadPlatform iOS -buildVersion 26.4
-architectureVariant arm64` is left untouched. Its log is
`/tmp/inkflow-ios-runtime-28-download.log` (parent session 83007). No duplicate
platform download was started. At this stage's last check it was at 58.8%
(4.97 GB / 8.46 GB), with the original download process still running;
`simctl list runtimes` and `simctl list devices available` were empty.

After that download completes, first verify an available iOS 26.4 runtime and
actual iPhone/iPad simulator destinations. Then run the SharedCore scheme's real
build/tests against their device IDs, for example:

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=<available-device-UUID>' \
  -derivedDataPath /tmp/inkflow-native-real-core-runtime \
  CODE_SIGNING_ALLOWED=NO test
```

No UIKit, PDFView, SwiftUI navigation, bridge execution or iOS XCTest runtime pass
is claimed here. The existing 37 methods primarily cover preferences, library and
pagination; native bridge behavior/authorization/spoiler execution on iOS still
needs dedicated runtime acceptance, beyond their successful app linkage. Release
XCFramework assembly, signing/distribution, provider transport and full M7 feature
parity also remain. Earlier Foundation test results are historical, not rerun in
this linking-only stage.

---

# Historical stage: M7 localization, restoration and local reading recovery — 2026-11-28

This follow-up still delivers **partial M7 foundation, not parity acceptance**.
The write set is `ios-native/` only. No Android/core edit, Gradle operation,
large platform/runtime installation, UIKit launch or automatic AI call was added.
The initial foundation and P3 records below are historical session results.

## Fixed gaps and concrete behavior

- Audited Home, Library, Me, Settings and reader/context chrome for English UI
  constructor literals: only the `Inkflow` brand remains. The sample question
  and PDF page label now use four-language strings. Existing typed question
  drafts, book content/titles, file names and custom mottos stay verbatim.
  App-owned library/reader failures now retain typed causes and localize at
  display time; wallpaper failures also resolve at display time. OS errors and
  shared-core output keep their original language. The audit is a source check,
  not native-speaker or device-layout acceptance.
- Selected Tab, search query, Home/Library scroll targets and both settings paths
  now have persistent, validated state. Unknown routes, deleted-book targets,
  obsolete style targets and hidden-component targets are rejected/cleared.
  Nil updates while views disappear do not clear the saved scroll target.
  The iPad optional sidebar binding cannot replace the selected Tab with nil.
  SwiftUI/iPad runtime restoration is still unverified; persistence/validation
  decisions execute in host XCTest.
- Batch imports process every file and report each success, existing duplicate,
  repaired copy or failure in a visible, dismissible Library results panel.
  Each successful result opens its real current library entry explicitly.
  Import no longer simultaneously requests a reader modal and an error alert;
  it does not mark books read. A failed file does not roll back successful peers.
- Import hashes normalized bytes with system CryptoKit SHA-256. UTF-8 BOM and
  BOM-marked UTF-16 versions deduplicate without rewriting book titles/content.
  Legacy entries without a digest are compared against bounded local contents
  during explicit import. A missing digest-bearing copy can be repaired by
  matching reimport while preserving ID, position, font and recency. A legacy
  entry whose file AND digest are missing cannot be matched safely; reimport
  creates a new entry. No filename/title guess is used to attach it to old data.
  Existing readable copies with different contents are not overwritten.
- Duplicate IDs and unsafe index paths enter preserved/read-only failure mode.
  Imports fail without touching that index; newly copied files roll back if an
  index write fails. Removal uses the actual indexed identity and canonical
  managed filename. Old valid indexes remain compatible; negative anchors/page
  indexes, invalid progress bounds and out-of-range font sizes are normalized.
- Real TXT/PDF loading now uses `LibraryStore` validation, with localized reader
  error/retry UI. TXT font size persists per book. Restore offsets clamp at
  composed-character boundaries through one Foundation helper shared with
  TextKit pagination. A new host regression exposed NSString splitting CRLF;
  resume bounds, pagination lookahead and tiny-container fallback now explicitly
  keep CRLF together, alongside emoji and combining-character clusters.
  PDF page restore clamps both bounds. Go-to-page validates
  Unicode decimal digits/range/overflow, then explicitly updates the existing
  TXT/PDF coordinator; it adds no reader identity reset or model invocation.
  Pending TXT page callbacks and PDF page notifications discard stale revisions.
- `SharedCoreBridge.swift` and `SpeechController.swift` are unchanged. Request
  preparation remains on the explicit button; import, route restoration,
  language changes, font changes and page navigation add no provider call.

## Fresh checks

| Command / check | Result and limit |
| --- | --- |
| `ios-native/scripts/test_foundation.sh` | **25 XCTest cases passed, zero failures on macOS.** Uses the actual preferences, localization, library and location sources. Includes persisted navigation/search/anchors, hidden/unknown targets, per-file partial import, normalized/legacy deduplication, missing-copy repair, write rollback, damaged index preservation, font/position restoration, a real three-page PDF import/load, page input and Unicode cluster bounds. PDFKit loading on macOS is not PDFView/UIKit runtime acceptance. |
| `ios-native/scripts/check_swift.sh /tmp/inkflow-native-m7-followup-check` | **Passed:** plist lint; all **12 app Swift files** compiled/linked for arm64 iOS Simulator; all **37 XCTest methods** source-type-checked. `vtool`: IOSSIMULATOR, minimum iOS 17.0, SDK 26.4. Existing clang sysroot warning remains, exit zero. No iOS XCTest execution. |
| English UI constructor audit of `HomeView.swift`, `NativeRootView.swift`, `ReaderView.swift`, `InkflowNativeApp.swift` | **Passed:** only `.navigationTitle("Inkflow")` remains as an English-leading literal. New labels/errors/sample question use the four-language table. This is a bounded source audit, not a translation-quality proof. |
| `ruby ios-native/scripts/generate_project.rb` twice; `xcodebuild -list -project ios-native/InkflowNative.xcodeproj` | **Passed:** 12 app / 5 test source memberships; both schemes retained. Consecutive project SHA-1: `a7cc71898c3456c7c0fec321f0a5c28d59407bf5`. |
| `xcodebuild -version`; `xcrun simctl list runtimes`; `xcrun simctl list devices available` | Xcode **26.4 (17E192)**; runtime and available-device lists still **empty**. No runtime installation attempted. The initial foundation's destination-selection failure still applies; no fresh UIKit run/build via an Xcode destination is claimed. |
| Shell/Ruby syntax, plist lint, tracked and new-file whitespace checks | **Passed.** |

Logs: `/tmp/inkflow-native-m7-followup-foundation.log`,
`/tmp/inkflow-native-m7-followup-check.log`,
`/tmp/inkflow-native-m7-followup-project.log`,
`/tmp/inkflow-native-m7-followup-ui-audit.log`.

## Remaining scope after this follow-up

- UIKit/SwiftUI runtime verification: compact/regular rebuilds and process/scene
  restoration, exact scroll placement, tab/settings return, import-result panel,
  file picker, jump/selection/speech interaction, font/rotation recovery, PDFView
  page gestures, VoiceOver, large type and four-language × four-style layouts.
  The TXT coordinator jump fixture is type-checked, not executed. The reader
  itself is not auto-restored/opened at launch; saved per-book locations are used
  only when the user opens a book. Import reports are transient; results already
  committed to the library remain persistent.
- Import, legacy duplicate comparison, hashing and pagination are still
  synchronous; large-library/64 MB document latency and memory need profiling.
  File-provider coordination, inbound share/deep-link routing and general
  corrupt-index recovery/export UI remain beyond this slice; no destructive
  reset or false repair control is exposed.
- EPUB, Android v22/settings v5 compatibility, backup/sync, grouping/bulk
  management, rich details, notes/actions/undo, full Me knowledge/statistics,
  independent reader skins, dual-page/AI workspace, advanced selection,
  mini/full/background narration, online TTS, AI tasks/evidence/coaching,
  long-reading performance, signing/distribution and full platform parity remain.
- Physical E-INK policy, crop editor and native-speaker translation review remain.
  The actual SharedCore framework build/link is still unverified and was not
  attempted while the parent works on Android. No new bridge implementation or
  fallback provider path was introduced.

---

# Historical stage: M7 iOS/iPadOS foundation validation — 2026-11-28

**Foundation only; full M7 parity is not delivered or accepted.** Changes in this
lane are confined to `ios-native/`. No Gradle/Kotlin toolchain operation was run;
concurrent Android changes are outside this lane. The P3/pagination records below
are historical evidence and were not rerun unless explicitly listed here.

## Delivered source behavior

- Compact Home/Library/Me tabs and regular-width iPad sidebar; Home and Library
  use the same full-screen TXT/PDF reader. No reader `.id` is tied to style,
  theme or UI language. The existing import copy/normalization, TextKit paging,
  PDFKit, speech lifecycle, and `SharedCoreBridge` boundaries are retained.
- Four Home styles use a single index-only `LibraryHomeSnapshot`: real featured
  and recent books, progress and opened/completed counts. No text scans, model
  calls, fabricated time totals or remote telemetry were added. New optional
  `lastReadAt` metadata round-trips; old indexes still decode and retain anchors.
  Deleting books removes them from the next Home projection.
- Local persisted style/component/motto/wallpaper/theme/language settings. Home
  reset leaves language/theme intact. A locally imported wallpaper has a size
  limit, is sandbox-copied/normalized, can be removed and has a missing-file
  fallback. E-INK Home uses static black/white line styling; this is a style,
  not a claim of hardware E-INK refresh support. The clock updates by minute
  only while Home is visible and the scene is active. Minimal Home intentionally
  hides recent/history panels while keeping navigation/settings available.
- en/zh-Hans/ja/ko interface strings, including reader controls/context-panel
  chrome. Automatic: supported region → exact enumerated IANA zone → first
  supported raw preferred language → English; explicit choice overrides all.
  No broad timezone-prefix/offset guesses or Bundle-negotiated language input.
  Default mottos follow UI language; custom mottos, titles, book contents,
  question text, voice selection and shared-core output remain unchanged.

## Fresh checks and exact limits

| Command / check | Result |
| --- | --- |
| `ios-native/scripts/test_foundation.sh` | **Passed: 12 XCTest cases, zero failures**, executing on macOS against the actual preferences, interface table, and library sources. Includes all four manual language overrides; conflicting region/zone/language precedence; unknown zone/offset rejection; raw zh-Hant/underscore/case tags and English fallback; complete string-table entries; every style and language persistence; custom motto preservation; default/unknown-key behavior; device-store isolation; legacy index migration; real import/recency/progress/deletion. These are host tests, not iOS UI tests. |
| `ios-native/scripts/check_swift.sh /tmp/inkflow-native-m7-check` | **Passed:** plist lint; all 11 app Swift files compiled and linked for arm64 iOS Simulator; all **23 XCTest methods** type-checked. `vtool`: IOSSIMULATOR, minimum iOS 17.0, SDK 26.4. Existing clang sysroot warning persists; exit was zero. No iOS test execution. |
| `ruby ios-native/scripts/generate_project.rb` (twice) | **Passed:** project parses, 11 app sources and 4 test sources have correct target membership; original target/file IDs and both schemes retained. Consecutive generated project SHA-1: `d72a1637c42c00067d28e30c2dd60c8eae2578cd`. |
| `xcodebuild -list -project ios-native/InkflowNative.xcodeproj` | **Passed:** app + test targets, Debug/Release/SharedCore configurations, both schemes. |
| `xcodebuild -project ios-native/InkflowNative.xcodeproj -scheme InkflowNative -configuration Debug -destination 'generic/platform=iOS Simulator' -derivedDataPath /tmp/inkflow-native-m7-derived CODE_SIGNING_ALLOWED=NO build` | **Blocked before compilation, exit 70:** no eligible destination; Xcode reports **iOS 26.4 is not installed**. |
| `xcodebuild -version`; `xcrun swiftc --version`; `xcrun --sdk iphonesimulator --show-sdk-path`; `xcrun simctl list runtimes`; `xcrun simctl list devices available` | Xcode **26.4 (17E192)**, Apple Swift **6.3**; simulator SDK 26.4 exists. **No simulator runtimes or available devices.** No component installation attempted. |
| `plutil -lint ios-native/InkflowNative/Info.plist`; `bash -n ios-native/scripts/check_swift.sh ios-native/scripts/test_foundation.sh`; `ruby -c ios-native/scripts/generate_project.rb`; `git diff --check -- ios-native` | **Passed.** |

Fresh logs: `/tmp/inkflow-native-m7-foundation.log`,
`/tmp/inkflow-native-m7-check.log`, `/tmp/inkflow-native-m7-project.log`,
`/tmp/inkflow-native-m7-xcodebuild.log`.

## Remaining M7 / acceptance scope

- **iOS/iPadOS runtime acceptance remains blocked by missing platform/runtime.**
  Install it, then execute README `xcodebuild ... test` on iPhone and iPad.
  Neither the existing 11 UIKit/PDF/pagination tests nor the new tests have run
  on iOS in this lane. No simulator/device screenshot, VoiceOver, native menu,
  wallpaper rendering/crop, import picker, rotation/split view, large type,
  full-screen reader return/scroll restoration, manual/system locale change
  during reading, visual theme matrix or speech interaction is accepted here.
  Same-width navigation stays mounted behind the full-screen reader; exact
  scroll/navigation restoration across compact/regular reconstruction needs
  runtime verification and potentially additional restoration state.
- Four interface tables are present and nonempty; native-speaker review and the
  four-language × four-style × phone/iPad × large-type visual matrix remain.
  Underlying OS errors and shared-core skill/preparation diagnostics may use
  their original language. No automatic translation is applied to those outputs.
- Library search/import/single deletion and a responsive grid are implemented;
  grouping, multiselect/bulk management, rich book details, deep-link/external
  opening restoration, full knowledge/statistics areas in Me, reading-time
  history and explicit quote-to-motto actions remain. Wallpaper has fit-to-fill
  rendering, replacement/removal and fallback; an interactive crop editor is
  not implemented. The E-INK style does not detect/control physical E-INK panels.
- The existing local JSON library is **not** Android v22; preferences are **not**
  settings v5 backup/sync. EPUB, cross-device compatibility/sync, note/action/undo
  persistence, five independent reader skins, wide dual-page/AI workspace,
  advanced selection, mini/full narration player, background/online TTS, full
  AI tasks/evidence/actions/coaching, long-session/performance and release
  signing/distribution parity are still outside this foundation.
- No real `InkflowCore.xcframework` binary is present in the existing build output.
  `SharedCoreBridge.swift` is unchanged. The SharedCore configuration remains
  explicit; no replacement registry/provider/prompt path was added. No new KMP
  build, SharedCore conditional type-check or actual shared-framework link is
  claimed; the older header-only results below are not fresh verification.

---

# Historical stage: P3 startup validation — 2026-11-26

These checks apply to this starter, not feature parity or device acceptance.

| Check | Result |
| --- | --- |
| `cd android && ./gradlew help` | Passed after replacing the Kotlin-only `XCFramework` factory import with Groovy `XCFrameworkConfig`. |
| `:core:tasks -PenableIos=true -Pkotlin.native.home=<installed 2.3.0> --all --offline` | Passed; both ARM64 target link tasks and debug/release XCFramework assembly tasks registered. This is configuration validation with a local toolchain override, not a 2.2.20 framework build. |
| `:core:jvmTest --tests com.aceinandroid.inkflow.core.ai.InkflowCoreApiTest --offline` | Passed: 4 tests, zero failures/errors. |
| `scripts/check_swift.sh` | Passed: all source-only Swift sources compiled and linked; Mach-O load command confirms arm64 `IOSSIMULATOR`, minimum iOS 17.0, SDK 26.4. Eleven XCTest source methods type-checked (four library + seven pagination fixtures). No XCTest execution. |
| Shared-core Swift sources with `-D INKFLOW_SHARED_CORE` | Passed type-checking against the real ObjC header generated by the installed Kotlin/Native 2.2.0 compiler. The generated header is temporary; it is not a stub or a linked framework. |
| Xcode project parser | Passed: app/test targets, Debug/Release/SharedCore configurations, two checked-in shared schemes. |
| Android JA/KO resources | Final integration expanded both locales to all 535 base strings. XML key coverage and format placeholders match; strict Android build/lint and device smoke results are recorded in `android/NATIVE_MIGRATION_PLAN.md`. |
| `git diff --check` | Passed. |

## TXT pagination source checks — 2026-11-26

This follow-up changed only `ios-native/`; no Gradle task, Android change, runtime
installation, or toolchain download was performed. Earlier Android/KMP results in
the table above are retained session records, not rerun claims.

- `scripts/check_swift.sh /tmp/inkflow-native-pagination-check`: source-only app
  compiled and linked for arm64 iOS Simulator; all eleven XCTest methods
  type-checked. The new seven fixture/test methods cover page coverage and Unicode
  cluster boundaries, empty/tiny containers, measured font/container changes,
  independently rendered UIKit page line fit, offset lookup, coordinator
  resize/font/next/previous/global-selection behavior, and library anchor reload.
- Shared-core source type-check with `-D INKFLOW_SHARED_CORE` also passed after
  pagination integration, using the existing real generated ObjC header under
  `/tmp/inkflow-p3-native-check`. No framework binary was built or linked.
- A temporary macOS AppKit adaptation of the same measurement helper executed
  two smoke fixtures: mixed CJK/Latin (8 pages, 2,800 UTF-16 units) and composed
  emoji/combining marks/CRLF (15 pages, 3,100 units). Both had complete, contiguous
  cluster coverage. This checks the shared TextKit algorithm on macOS; it does
  **not** validate UIKit rendering or replace iOS XCTest execution.
- The checked-in Xcode project was regenerated to include `TextPageLayout.swift`
  and `TextPageLayoutTests.swift`; project parsing confirms both target memberships.
- TXT page state reuses the existing library, speech controller, and context
  bridge. Repagination retains the original UTF-16 anchor; user page turns save
  the destination page start. Page selection maps to full-source UTF-16 offsets.
- Whitespace checks included all 16 iOS source/project/documentation files using
  `git diff --no-index --check` against `/dev/null` (the starter files are currently
  untracked); no whitespace diagnostics.
- **No pagination XCTest was executed.** Measured line fit, cluster coverage,
  rotation/font resume, native selection, accessibility, and speech interactions
  remain runtime acceptance gaps. In particular, synchronous whole-book page-index
  generation has not been profiled on large TXT files.

Pagination source-check logs: `/tmp/inkflow-native-pagination-check.log` and
`/tmp/inkflow-native-pagination-shared-check.log`. The temporary AppKit smoke source
is `/tmp/inkflow-pagination-appkit-smoke.swift`.

## Historical environment blockers (superseded above)

- `xcodebuild ... -destination 'generic/platform=iOS Simulator' ... build` could
  not select a destination: Xcode reports the iOS 26.4 platform component is not
  installed. Simulator SDK 26.4 is present, but `simctl` lists no available
  devices/runtimes. No simulator launch, physical-device run, or XCTest run is
  claimed. Install the platform/runtime in Xcode Settings → Components and rerun
  the README commands.
- The default 2.2.20 Gradle XCFramework attempt was cancelled after over two
  minutes without advancing past task-graph configuration. It was not allowed
  to hold up Android validation. An offline attempt using an already-installed
  Native compiler reached ObjC export but could not link because
  `llvm-19-aarch64-macos-essentials-74` is missing. No XCFramework binary or
  shared-core app link is claimed. Provision the matching 2.2.20 Native
  dependencies, then run the documented opt-in Gradle assembly and SharedCore
  Xcode scheme.
- Direct Swift linking emitted a toolchain sysroot warning; it exited zero, and
  `vtool` independently confirmed the resulting platform as `IOSSIMULATOR`.

Logs used during this session are under `/tmp`: `inkflow-p3-gradle-help.log`,
`inkflow-p3-ios-configure.log`, `inkflow-p3-core-tests.log`,
`inkflow-native-swift-final.log`, `inkflow-native-shared-swift-typecheck.log`,
`inkflow-native-ios-build.log`, and `inkflow-p3-native-check/compile.log`.

---

# Signed EPUB presentation spacing compatibility — 2026-11-29

This appended record is the fresh status for this bounded compatibility slice.
The earlier Naval `unsupportedEPUB` / negative-margin refusals above remain
historical evidence for their source snapshots; **the current private book now
accepts**. Earlier simulator and SharedCore test counts are not fresh validation
of this change. This does not establish full M7 parity.

## Acceptance boundary and canonical-content rationale

- `EpubCSS` permits an optional ASCII `+` or `-` only on the existing `margin`
  shorthand/sides and `text-indent` numeric lengths, including supported `@page`
  rules. Existing units, zero-only unitless numbers, margin-only `auto`, one/four
  token arity, 64-byte token cap, finite-number check and cancellation remain.
- These properties are validated presentation metadata, then discarded. The
  simplified native reader lays out canonical text and decoded rasters with its
  own font/container geometry; publisher spacing never enters TextKit or the
  canonical projection. Accepting a sign therefore neither removes nor invents
  canonical characters, image markers, fragment offsets or raster identities.
  This preserves the canonical input used by reading context/Evidence. It is
  not a claim of publisher-layout or off-screen-position fidelity.
- Negative padding and sizes, malformed/exponential/nonfinite lengths, unknown
  properties, positioning/transforms, functions/URLs, variables, `!important`,
  executable/generated CSS and unsupported selectors still reject. Existing
  explicit visibility exclusions/refusals, equal-color checks, raster/SVG
  integrity checks, network/script refusal and ZIP limits are unchanged.
  Projection remains v2; archive/chapter identities, Evidence authorization,
  spoiler boundaries and provider/shared-framework code are unchanged.
- Two new synthetic methods compare inline/embedded/linked signed-spacing
  publications with an unstyled text/raster baseline (including a hidden-text
  canary, Unicode, fragments and anchor restoration), and prove signed spacing
  cannot excuse unsafe declarations. Existing length/root/`@page` regressions
  now distinguish signed margins/indent from forbidden negative padding. The
  actual ZIP import/deduplication/repair/persistence test now includes signed
  inline indent and linked element/page margins.

## Exact fresh host verification

Apple Swift 6.3, arm64 macOS host. No dependency or package-lock change. Changes
are limited to `InkflowNative/EpubXML.swift`, `InkflowNativeTests/EpubTests.swift`
and this validation record; no commits were made.

| Check | Actual result / retained evidence |
| --- | --- |
| Foundation | **67/67 passed, 0 failures**, including both new methods and signed-spacing ZIP persistence; `bash ios-native/scripts/test_foundation.sh`; `/tmp/inkflow-naval-spacing-29-foundation.log`. |
| Private full publication + actual LibraryStore import/open/persistence | **2/2 passed, 0 failures**; **66 spine chapters, 16 illustration occurrences**; `/tmp/inkflow-naval-spacing-29-private.log`. |
| Private input integrity | Unique authorized Downloads prefix; **651242 bytes**, SHA-256 unchanged against the pre-edit manifest; no publication text, archive, image, model output or keys added to repository/logs. |
| Production source identity | **9/9** host-harness source files byte-identical to current production sources; `/tmp/inkflow-naval-spacing-29-source-manifest.json`. |
| Diff hygiene | `git diff --check` passed for all three owned paths; no unrelated changes reverted. |

Private tests use the production archive/CSS/raster/LibraryStore/session paths:
full publication parsing, import into an empty library, canonical/raster open,
saving an image anchor, rebuilding LibraryStore and reader session from disk,
reopening with exact canonical/fragment/raster identities, duplicate import, and
successful import/open in a populated library with its synthetic TXT sentinel
preserved. Staging is clean afterward; source SHA-256 is unchanged. Temporary
import libraries are removed. This is **process-state reconstruction, not an
actual app process-kill/relaunch or a rendered iOS UI open**.

The fixture-free temporary harness location is recorded in
`/tmp/inkflow-naval-spacing-29-harness-path.txt`; run it with:

```sh
xcrun swift test --package-path "$(cat /tmp/inkflow-naval-spacing-29-harness-path.txt)" \
  --force-resolved-versions --jobs 2
```

Pre-edit hashes are in `/tmp/inkflow-naval-spacing-29-before-manifest.json`;
post-validation integrity/source hashes are in
`/tmp/inkflow-naval-spacing-29-final-manifest.json`.

## Explicit validation gaps / parent handoff

Per the active Android resource-coordination gate, **no iOS simulator was booted
or used and no Xcode build was started for this slice**. Source-only iOS compile,
SharedCore iPhone/iPad runtime tests and rendered private-book UI validation are
left to the parent after that gate finishes. Foundation/private-host results
above are fresh; prior iOS and unchanged shared-core suite counts are historical,
not rerun here. No Android/Gradle/adb commands, dependencies, framework refreshes
or provider calls were introduced. Broad CSS cascade/inheritance/contrast,
publisher-layout fidelity, physical hardware and full M7 acceptance remain out
of scope.

## Fresh compile/runtime addendum after resource gate — 2026-11-29

The parent lifted the Android resource gate after its terminal pass. This
addendum supersedes only the compile/simulator deferral immediately above;
all prior host evidence and historical refusal records remain preserved.
`EpubXML.swift` and `EpubTests.swift` are unchanged from the passing host snapshot.
The parent independently retained the safe host hashes/counts in
[epub-signed-spacing-host-summary.json](validation/2026-11-29/epub-signed-spacing-host-summary.json).
Its `iosXcodeOrRuntimeRun: false` describes the earlier host-only stage; the
fresh iOS results below are separate evidence.

Xcode 26.4 (17E192), Swift 6.3; existing iOS 26.4 simulators only. Reused
`/tmp/inkflow-epub-images-29-derived`, locked `/tmp/inkflow-epub-28-packages`, and
the real existing `android/core/build/XCFrameworks/debug/InkflowCore.xcframework`.
No framework refresh, dependency change, Android command, simulator creation,
user-data reset/deletion, private-book simulator seeding or commit occurred.

| Fresh check | Actual result / retained evidence |
| --- | --- |
| Source-only app + XCTest compile/link | **TEST BUILD SUCCEEDED**, exit 0; `/tmp/inkflow-naval-spacing-29-source.log`. |
| SharedCore iPhone 17 build + runtime XCTest | **88/88 passed**, 0 failed/skipped/expected failures, **TEST SUCCEEDED**, exit 0; `/tmp/inkflow-naval-spacing-29-iphone.log`, `/tmp/inkflow-naval-spacing-29-iphone.xcresult`. |
| SharedCore iPad (A16) build + runtime XCTest | **88/88 passed**, 0 failed/skipped/expected failures, **TEST SUCCEEDED**, exit 0; `/tmp/inkflow-naval-spacing-29-ipad.log`, `/tmp/inkflow-naval-spacing-29-ipad.xcresult`. |
| Private-host follow-up recheck | **2/2 passed**, 0 failures; still 66 chapters / 16 illustration occurrences, successful import/open/anchor persistence/deduplication and populated-library preservation; `/tmp/inkflow-naval-spacing-29-private-runtime-followup.log`. |
| Runtime input/data integrity | **28/28** Swift/project/package source hashes and real framework SHA-256 unchanged on each device; existing simulator Documents and app-owned preference hashes unchanged. Both simulators returned to **Shutdown**. Per-device manifests: `/tmp/inkflow-naval-spacing-29-{iphone,ipad}-preservation.json`. |
| Final source/private integrity | **9/9** private harness sources still match production; original private source still **651242 bytes**, SHA-256 unchanged; `/tmp/inkflow-naval-spacing-29-runtime-final-manifest.json`. |

Both runtime suites include the new signed-spacing equivalence/unsafe-CSS
regressions, signed-spacing actual ZIP import/persistence, native TextKit
cross-chapter callback/reflow/anchor restoration, the EPUB hidden-context
SharedCore regression and all four `SharedCoreBridgeTests`. The Foundation
**67/67** record remains applicable to these unchanged sources. AppIntents
metadata extraction warnings were the only build warnings; ImageIO PNG errors
came from intentional malformed-raster rejection fixtures, whose tests passed.

Exact source-only command:

```sh
INKFLOW_PACKAGES_DIR=/tmp/inkflow-epub-28-packages \
  bash ios-native/scripts/check_swift.sh /tmp/inkflow-epub-images-29-derived source-only
```

Exact runtime command (run sequentially for each device):

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=75AD4C60-8B3A-466B-8F5E-6C6DA798E70E' \
  -derivedDataPath /tmp/inkflow-epub-images-29-derived \
  -clonedSourcePackagesDirPath /tmp/inkflow-epub-28-packages \
  -disableAutomaticPackageResolution -onlyUsePackageVersionsFromResolvedFile \
  -resultBundlePath /tmp/inkflow-naval-spacing-29-iphone.xcresult \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO build test
```

The iPad substituted destination `22439CA5-0334-4DA2-962E-EB544555CA17` and
`/tmp/inkflow-naval-spacing-29-ipad.xcresult`. Scalar summaries exported with
`xcrun xcresulttool get test-results summary --path <bundle>` are
`/tmp/inkflow-naval-spacing-29-iphone-summary.json` and
`/tmp/inkflow-naval-spacing-29-ipad-summary.json`. All three owned paths pass
`git diff --check`; production/harness and private-source hashes match the
parent's independently retained host summary.

**Remaining gap:** the existing scripts provide compile/unit-runtime checks and
a macOS private-host harness, but no isolated private-book UI import harness.
The app uses its normal library/file-importer path. No private source was seeded
into simulator app storage, and no actual-book rendered UI smoke or process-kill
relaunch is claimed. Fresh runtime evidence is synthetic XCTest, including native
UIKit/TextKit behavior; private-book import/open/persistence remains host
process-state reconstruction. Full M7, publisher-layout fidelity and physical
hardware acceptance remain outside this bounded slice. Verification stops here;
parent owns integration and any further acceptance.


## Durable runtime summary links — 2026-11-29

The parent independently reviewed the terminal Xcode logs and both result
bundles, then retained the safe scalar XCTest summaries:

- [Signed-spacing iPhone summary](validation/2026-11-29/epub-signed-spacing-iphone-summary.json): **88/88 passed**, zero failures/skips/expected failures.
- [Signed-spacing iPad summary](validation/2026-11-29/epub-signed-spacing-ipad-summary.json): **88/88 passed**, zero failures/skips/expected failures.

These durable summaries supplement the runtime evidence above. This final
change only adds documentation links; no source/test changes or further test
runs occurred. The private-book rendered-UI gap remains as stated. Parent owns
commit/push; the bounded compatibility and verification work is complete.


## Fresh private EPUB rendered UI and process relaunch — 2026-11-30

This run closes the bounded private-book rendered-UI and process-relaunch gap
recorded above. It is fresh evidence after the host restart; earlier `/tmp`
helpers and logs are not required. Parent owns commits; no commit was created.

The original CPU hang was reproduced on renderer source from `8050a8cd`.
Live stack sampling and scalar debugger traces ranked the hypotheses:

1. **Observed: intrinsic page-size feedback.** Consecutive complete pagination
   passes received widths 502, 501, 500, 499, 498 and 497 points at the same
   486.67-point height. A non-scrolling UITextView sized itself from its displayed
   attachment; the attachment width is the available width minus one point.
   SwiftUI fed that intrinsic size back as the next viewport and repaginated.
2. **Tiny positive viewport: not observed.** Actual viewport dimensions were
   hundreds of points, including 411.33 × 486.67 points.
3. **Fragment/lookahead loop: not observed.** Pagination advanced through the
   5909-unit UTF-16 chapter before restarting from zero with a different viewport.

The eight-line `TextKitReader.sizeThatFits` implementation accepts SwiftUI's
finite, bounded viewport proposal instead of deriving it from the displayed
page. This fixes the shared EPUB/plain-text renderer boundary. Pagination itself
is unchanged. The regression hosts a synthetic illustrated page in an actual
SwiftUI window with navigation and safe-area controls, allows five layout/runloop
cycles, and checks proposed width, visible attachment, exact anchor and settled
callback count. No production test hooks were added.

| Fresh check | iPhone 17 | iPad (A16) |
| --- | --- | --- |
| Renderer tests | 11/11 | 11/11 |
| Synthetic viewport regression | 0.590 s | 0.599 s |
| Private production import/render seed | 1/1 | 1/1 |
| UI navigation, termination and relaunch | 1/1 | 1/1 |
| Total; failures/skips | 13; 0/0 | 13; 0/0 |
| Actual rendered viewport (points) | 402 × 546.67 | 820 × 912 |
| Visible private illustration attachments | 1 | 1 |
| Screenshot/source pixel mean absolute error (0–255) | 0.12109 | 0.10303 |
| Blank-image reference error (0–255) | 4.05103 | 4.05103 |
| Relaunch spine ordinal / UTF-16 anchor | 21 / 275 | 21 / 864 |
| Exact restored visible page length (UTF-16) | 351 | 22 |

The image proof compares an actual captured window crop with the decoded source
illustration at 64 × 64 pixels. The crop search is bounded to the attachment's
text-line vertical neighborhood. Both comparisons passed the absolute error
limit and the stricter error-versus-blank limit. Decoded raster bytes, canonical
source slice, attachment geometry and TextKit vertical layout were also checked.

The seed attachment page and UI relaunch page are separate proofs. The seed
captures canonical UTF-16 range `[5864, 5909)` on iPhone and `[5908, 5909)` on
iPad. The later UI navigation persists offsets **275** and **864**, respectively;
its restored visible pages contain **351** and **22** UTF-16 units. The seed image
match is not claimed for those later UI pages. Exact private screenshot paths,
roles and SHA-256 values are recorded under each device's `privateScreenshots`
in the scalar acceptance summary for parent visual review. They remain outside
the repository; parent should not commit those screenshots or other private
evidence. Each device directory contains:

- `private-render.png`: seed attachment page.
- `private-ui-initial.png`: initial page after opening the seeded book.
- `private-ui-before-relaunch.png`: UI-navigated page before termination.
- `private-ui-after-relaunch.png`: restored page after relaunch and explicit reopen.

The UI test opens the book from the unchanged library shelf, navigates using
Next page, checks that actual UITextView accessibility text is an exact canonical
source slice containing the saved anchor, backgrounds to exercise the production
flush boundary, calls `terminate()`, verifies `.notRunning`, launches a new
process and explicitly reopens the book. Every persisted position field and the
exact visible text agree before and after relaunch. Per-device page SHA-256,
archive/chapter identities and scalar results are retained in the summary below.
This is an actual process relaunch with a background flush, not a crash-durability
test or automatic reader reopening.

The source-only Debug app was built once with Xcode 26.4 (17E192), then tested
sequentially on iOS 26.4 using unique isolated bundle identifiers. The persistent
ZIPFoundation checkout is revision
`e7048f0569f0ba37df26f8357f560b9d25e9a284` (0.9.21). Exact command:

```sh
python3 ios-native/scripts/validate_private_epub_ui.py \
  --device 75AD4C60-8B3A-466B-8F5E-6C6DA798E70E \
  --device 22439CA5-0334-4DA2-962E-EB544555CA17 \
  --output /Users/bingzhang/Library/Caches/InkflowValidation/2026-11-30-relaunch
```

All **26 tests passed**, with zero failures/skips. The original
`com.inkflow.native` Documents/preferences digests match before/after on both
devices (80 iPhone files; 73 iPad files). Both simulators returned to Shutdown.
The authorized input remains 651242 bytes with SHA-256
`db667ee3625a0a78667fefa0d5435d4bfec520b1182fae37ce166226166e7f76`.
Production source, copied source and harness/test hashes match the accepted run.

Durable evidence contains only scalar values, hashes and test metadata:

- [Baseline viewport trace summary](validation/2026-11-30/private-epub-viewport-baseline-summary.json)
- [Fresh UI/relaunch acceptance and integrity summary](validation/2026-11-30/private-epub-ui-summary.json)

Private screenshots, canonical oracle, logs and xcresults remain locally inside
the mode-0700 evidence directory named in the command. No private body text or
images are repository fixtures. Syntax checks for the Python/Ruby harness and
`git diff --check -- ios-native` passed.

Limits: import uses isolated Documents input and the production
`LibraryStore.importFilesAsync` boundary; the system file-importer UI was not
exercised. This source-only simulator slice does not claim SharedCore runtime,
physical hardware, publisher layout fidelity or full M7 acceptance. Android,
core and Flutter changes remain outside this slice.

# M7 system document picker to TXT reader — 2026-12-01

`DocumentPickerTests.testImportTextFromOnMyIPhone` passed on an English iPhone 17
simulator running iOS 26.4 (23E244), using Xcode 26.4 (17E192). XCTest recorded
1 pass, 0 failures and 0 skipped in 17.410 seconds of test execution.

The runner placed `InkflowPickerSample.txt` in the simulator’s Files local
provider. XCUITest tapped Library → Import → Browse → On My iPhone, selected the
file and tapped Open. In the production SwiftUI interface it checked both the
filename and Imported status, tapped Start reading, and matched the entire
synthetic sentence in a hittable TextKit reader. The test used the existing
isolated UI host and a new app bundle identifier. The fixture was removed after
the run.

To reproduce, run `ios-native/scripts/validate_document_picker.sh <booted-iPhone-UDID>`
from the repository root on a fresh English iPhone simulator. The runner prints
the temporary directory containing `test.log` and `picker.xcresult`. It uses the
existing Ruby `xcodeproj` setup and locked ZIPFoundation checkout. Set
`INKFLOW_PACKAGES` to override the default source package cache.

This covers a successful single TXT selection from On My iPhone. iPad and
physical devices, cloud and third-party providers, PDF/EPUB selection,
multiple selection, cancellation and failure handling remain outside this run.


# M7 external TXT import and reading protection — 2026-12-03

Local TXT system delivery now shares the existing serial copy-import queue with
the picker. Batch cancellation releases pending security scopes while preserving
independent deliveries. Import results never automatically replace an active
reader. The iPad multiple-scene regression found by real handoff was fixed with
an intentional single-scene declaration in Info.plist, build settings and the
project generator.

Fresh final checks: Foundation **76/76** (external **9/9**), source-only app/XCTest
compile and link, external Files Share handoff **1/1 on iPhone + 1/1 on iPad**,
and existing picker regression **2/2 on each device**, all zero failures/skips.
Both real UI flows advance to page3 and restore exact visible text after process
termination/relaunch. External delivery additionally preserves the frontmost
reader on a second file and verifies duplicate import.

[Complete acceptance, retained failures, source hashes and synthetic UI evidence](validation/2026-12-03/external-txt/acceptance.md).
These are local-provider TXT/source-only simulator checks. Physical devices,
cloud providers, external EPUB/PDF, SharedCore runtime and full iPad AI/Skill/backup
parity remain outside this increment; M7 is not complete.


# M7 automatic language resolver parity — 2026-12-03

Swift now matches the approved Android region/zone table, normalization and raw
preferred-language ordering. Removed Singapore inference and filled explicit
legacy aliases without guessing from UTC offsets. All manual choices persist
across input changes/reloads. Foundation **78/78** and source-only app/XCTest
compile/link passed. Independent table check matches12regions/138zones exactly.
[Acceptance, commands, source hashes and logs](validation/2026-12-03/language-parity/acceptance.md).
No new simulator UI or real system-region/time-zone event acceptance is claimed;
M7 remains partial.


# M7 Skill Files and title followup — 2026-12-03

Explicit Files import populates the editor, then requires shared preview and user confirmation. Foundation91/91, production @main SharedCore iPhone/iPad31/31 each; frozen four-language plus Files matrix5/5 each. [Files acceptance](validation/2026-12-03/skill-files/acceptance.md). Subsequent inline-title fix has a separate English/Korean matrix2/2 each on SE3/iPad with actual accessibility text size; reviewed English screenshots show the complete title. [Title acceptance](validation/2026-12-03/skill-files/title-layout-acceptance.md). No new live provider, task, backup/sync, real-device or complete M7 acceptance is claimed.
