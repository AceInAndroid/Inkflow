# Inkflow native iOS / iPadOS foundation

This is a separate SwiftUI app, not the Flutter `ios/` runner. Requires Xcode 16+
(with the iOS platform and a simulator runtime installed), iOS/iPadOS 17+, and an
Apple Silicon Mac for the supplied simulator framework target.

The EPUB increment provides a **bounded EPUB 2/3 native text and raster adapter**
using ZIPFoundation exact **0.9.21**. The November 29 extension adds local
illustrations, image-only SVG wrappers and conservative publisher CSS support;
it also fixes root visibility, unsafe spacing and repeated-spine work bounds.
Final review hardening adds cancellable forward CSS scanning, explicit SVG
viewport proof and fail-closed equal foreground/background declarations.
The local-search slice adds explicit, cancellable whole-book search and canonical
result navigation without changing parser/CSS support. Fresh verification:
**65/65 host XCTest and 86/86 SharedCore XCTest on each of iPhone 17 / iPad (A16)**,
with real source-only/SharedCore compile/link. Exact
commands, logs and remaining gaps are in `VALIDATION.md`. Full M7 parity is not
claimed.

Supported now:

- Actual Home / Library / Me navigation: bottom tabs on compact widths and a
  three-entry sidebar on regular iPad widths. Both Home and Library open the
  existing reader full screen, with a close action back to the source screen.
- Classic, wallpaper, minimal, and static high-contrast E-INK Home styles share
  one projection of `LibraryStore` metadata. Continue/recent books, stored progress,
  and opened/completed counts use the real index; there are no invented reading
  durations. Old indexes without `lastReadAt` retain their existing anchors.
- Device-local style, component visibility, custom motto, wallpaper, system/light/
  dark theme, and automatic/manual interface-language preferences. Me exposes
  settings and an accurate capability summary. Wallpaper images are copied from
  Files (20 MB limit), normalized to JPEG at up to 2048 pixels, and use a solid
  background if missing. The minimal style intentionally shows only the clock,
  motto and featured book; other entry points stay in the navigation/settings.
- English, Simplified Chinese, Japanese, and Korean interface copy. Automatic
  selection uses **supported region → explicit IANA time-zone mapping → first
  supported raw `Locale.preferredLanguages` entry → English**. A manual choice
  overrides every system signal. Region/time-zone changes are reevaluated on
  activation and system notifications; switching language does not change the
  reader identity, speech voice, book titles/text, custom mottos or questions.

- Import UTF-8 or BOM-marked UTF-16 `.txt`, and unlocked `.pdf` files from Files
  (up to 64 MB each). Files are copied into the app sandbox before access ends.
- The system Files share sheet can also deliver local `.txt` documents through
  the registered TXT viewer. Picker and external deliveries share a serial import
  queue and the existing validation/deduplication boundary. Security-scoped access
  is held from receipt through consumption. Cancel stops the current picker batch
  while retaining independently received later files. PDF/EPUB external delivery
  is not registered; these formats use the existing app-internal picker.
- This native foundation uses one application scene: an external delivery must
  return to the active reader instead of opening a second iPad window. Import
  results remain available in Library after explicitly closing that reader.
- A persistent local bookshelf with deletion and reading-position restoration.
  Multi-file import reports success/failure per file and continues after failures.
  Results stay visibly accessible in Library; importing never forces a reader
  presentation or invents a reading event. Each successful row opens the actual
  stored book explicitly.
- SHA-256 duplicate detection on normalized content (including legacy entries
  without a digest). Reimporting the same book preserves its identity, title,
  anchors and font size. If a digest-bearing entry's managed copy is missing,
  explicitly reimporting matching contents repairs it without losing position.
  Existing files with different contents are never overwritten by duplicate
  repair. A failed index write rolls back a newly copied file.
- Local page-number navigation for TXT and PDF. Decimal digits in different
  scripts are accepted, invalid/out-of-range input is rejected, and explicit
  jumps reuse the existing reader coordinators. TXT font size is persisted per
  book; UTF-16 resume positions clamp to whole composed characters. PDF restore
  positions clamp to the actual document's page bounds.
- A selectable **TextKit 2** paged TXT reader with previous/next controls and a
  page counter. Pages use measured line fragments at the actual container width,
  height, and scaled font; the page view does not scroll. Type-size controls,
  Dynamic Type changes, rotation, and split-view resizing trigger repagination.
- A **PDFKit** reader with native page gestures and zoom.
- **AVSpeechSynthesizer** for the text selection/remaining TXT or current PDF page;
  speech stops when leaving the reader or deactivating the app.
- A frozen reading-context panel. The shared-core scheme lists built-in and
  locally stored custom KMP Skills and explicitly prepares a bounded request
  through `InkflowCoreApi` → `AiContextAssembler`. Its custom Skills sheet offers
  paste preview, explicit copy-on-conflict confirmation and JSON/Markdown text
  export/share. Opening, selecting, importing, reading and restoring never invoke
  a provider. See the source scope and limits below; this is not M7 acceptance.

This foundation does **not** implement general EPUB rendering, Android database or
sync compatibility, background speech, PDF OCR, AI provider configuration/sending,
notes/actions, or the full Android feature set. Scanned PDFs can be read visually;
speech/context require an existing text layer. Local storage is a native JSON
index and copied documents; it is not SQLite v22 or a portable Inkflow backup.

## Local preferences and language decisions

`AppPreferences` uses `UserDefaults.standard` with `inkflow.native.*` keys. The
library remains `Documents/NativeLibrary/library.json`; preferences do not enter
that index or a shared-core request. Wallpaper files live under
`Application Support/NativeAppearance/`. Reset Home clears its style, wallpaper,
motto and component choices while retaining theme and language. This is native
local persistence, not Android settings v5 backup/sync compatibility.

The selected Tab, library search, Home/Library scroll target IDs and Home/Me
settings paths also persist in the same local preferences boundary. Missing book
scroll targets and unknown routes are discarded. Changing Home style or hiding
an anchored component clears its obsolete target. Transient nil scroll updates
from disappearing views do not erase a saved target. Actual SwiftUI restoration
across iPad width/scene changes still needs runtime acceptance; storing and
validating that state is covered by host tests. No reader is auto-opened on
launch. Import reports are transient; successfully imported files/index entries
persist independently of the report.

The language resolver is explicit: CN/TW/HK/MO map to zh-Hans, JP to ja, KR to
ko, and US/GB/AU/CA/NZ/IE to en. SG has no region override, and
`Asia/Singapore` has no time-zone override. Unmapped regions fall through to the
enumerated zone IDs in `AppPreferences.swift`, then supported system language
tags, then English. Unknown zones, arbitrary GMT offsets and broad
`Asia/*` prefixes are not guessed. Raw language tags are checked in order, with
`zh` variants mapped to the supported Simplified Chinese UI. The four languages
are declared in `Info.plist`; application copy is a typed four-column table.
App-owned errors retain their typed cause and resolve in the current interface
language when displayed, including after a language switch. The context panel's
initial sample question and PDF page label use localized interface copy; an
existing editable question is never rewritten on language change. Underlying OS
diagnostics and shared-core skill/preparation output retain their own language;
these are not translated by the UI resolver. Translation coverage
tests do not constitute native-speaker or device visual acceptance.

## Bounded EPUB native adapter

Files accepts `.epub` alongside TXT/PDF. Copy, hashing, ZIP decompression, XML/CSS
validation, projection and ImageIO raster decoding run on detached worker tasks;
the main actor commits the local index and renders UI. Failed/cancelled imports
remove their own staging/new copy; mixed batches retain successful peers. Raw
archive SHA-256 deduplicates EPUBs and repairs missing matching copies without
losing book identity or position. Different archives are never merged by text.

The adapter accepts EPUB 2/3 reflowable XHTML spines, EPUB 3 nav / EPUB 2 NCX,
basic text/lists and local, manifest-declared JPEG/PNG/single-frame GIF images.
Images are decoded after MIME/type, completeness, CRC, length and budget checks.
Inline SVG or an `image/svg+xml` resource may wrap one local raster target with
full-image geometry; SVG is parsed, never executed or rendered. Vector text,
multiple children, crops, transforms, scripts, filters and external targets reject
the publication. There is no WebView, remote loading or handwritten ZIP reader.

The existing selectable TextKit 2 reader measures and displays the same native
attributed text and attachments. Images fit the page without cropping or changing
canonical offsets; nonempty alternative text is preserved as visible text after
the image. A localized notice discloses replaced typography/layout/colors and
that images are not transcribed for speech or shared context. No OCR, image zoom,
author appearance or visual understanding is claimed. Previous/next crosses spine
occurrences; TOC uses visible element IDs and page jumps are chapter-local. A TOC
URL for a repeated path resolves its first occurrence; previous/next still visits
all occurrences. Generation tokens reject stale load/page/selection callbacks.

Saved EPUB positions use projection **v2**, archive SHA-256, chapter SHA-256,
original spine ordinal, manifest ID/path and grapheme-safe UTF-16 offset. Each
image uses one U+FFFC code unit; chapter hashes additionally bind image offsets,
normalized target paths and raster-byte hashes. Reflow changes neither text nor
positions. **v1 text-only positions migrate only with identical archive/chapter
hashes and occurrence identity; v1 image positions, future versions and changed
identities fail explicitly.** TXT/PDF schemas and their anchors are unchanged.
The shared bridge is reused; ordinary reading/import never invokes a model.

Only required resources are CRC32/actual-length/budget checked: mimetype,
container, package, accepted spine XHTML, linked CSS, referenced SVG/raster assets
and selected TOC. **This is not strict whole-ZIP-directory validation:** public
ZIPFoundation enumeration can stop at an unsupported/unreadable record and unused
assets are not validated. No archive-specified filesystem paths are extracted.
Listed encryption/rights metadata, symlinks, duplicate normalized paths, escapes,
remote required references and unreadable required resources reject the import.
The exact SPM lock and bundled full MIT notice remain in `ThirdParty/`.

Limits: 64 MiB archive; 4096 entries; 1 MiB metadata/CSS/TOC/SVG; 4 MiB XHTML;
64 MiB distinct required bytes; separate 64 MiB projected UTF-8 text including
repeated spine occurrences; 2048 occurrences; 4096 illustration occurrences.
Raster limits: 8 MiB encoded each, 8192 pixels per dimension, 16 million pixels
each, 32 million unique decoded pixels and 128 MiB retained decoded bytes per
publication. XML allows UTF-8/BOM UTF-16 and is bounded to 128 levels, 100,000
nodes and 4 MiB decoded text. DTDs/entities, processing instructions and xml:base
fail closed. Validated XHTML projections and CSS are cached by normalized path
within a publication; repeat occurrences keep their own ordinal and still consume
the cumulative projected-text/illustration budget.

Root-hidden HTML rejects the publication. Hidden/aria-hidden/display:none body
subtrees and leaf visibility:hidden never enter text, anchors, speech or context;
visibility:hidden with child elements rejects rather than ignoring potential
visibility overrides. Stylesheet hiding, generated content, unknown properties,
functions/escapes and unsupported rules reject the entire publication. Nonnegative,
finite CSS lengths and margin `auto` can be simplified; negative or unverifiable
spacing rejects both inline and stylesheet CSS. Simple `@page` spacing rules are
accepted, without nested rules, generated content or page-size semantics.
CSS comments, rules and declarations use forward cursors with cancellation checks
roughly every 1024 scanned bytes and per rule/declaration; unterminated comments
reject. Numeric length tokens are bounded to 64 bytes before pattern matching.
Within a single declaration block, supported named/six-digit hex colors normalize
to RGB; identical effective explicit `color` and `background`/`background-color`
reject. Three-digit hex and alpha/function syntax remain unsupported. This does
not resolve inherited colors, cross-rule cascade or arbitrary low contrast.
Without a viewBox, an SVG wrapper must specify both positive numeric root dimensions
exactly equal to the child image dimensions. Percentage/missing viewport dimensions
without a viewBox reject; viewBox-backed full-image wrappers keep their prior rules.
These are stricter acceptance checks, with no change to canonical projection v2 or
accepted-book hashes/offsets; previously accepted unsafe books can now fail to load.

Fixed layout, encryption/DRM, linear=no, media overlays, scripts, remote resources,
animated images, general SVG, MathML/tables, ruby/sub/sup markup and custom list
numbering remain explicit errors. Unsupported essential content is never silently
substituted. The privately checked Naval source now passes its raster and body
structure diagnostics, but **full import remains unsupported because its linked
CSS contains negative margins**. No book text, image or archive is in the repo.
Broad real-book compatibility, rich rendering and EPUB CFI remain M7 work.

## EPUB whole-book local search

The EPUB reader's **Search this book** sheet searches the immutable, validated
`EpubPublication` canonical text. Typing only edits input; Search/Return explicitly
starts a cancellable detached worker. Opening, editing, stopping or dismissing the
sheet does not navigate or persist a reading position. Selecting a current result
rechecks its source identity and exact match, then uses the existing canonical
chapter/offset navigation and LibraryStore persistence.

Search is literal and case-sensitive, with no Unicode normalization, regex,
stemming or cross-chapter matching. Only whole grapheme matches become anchors:
ZWJ emoji, combining sequences and CRLF cannot yield a partial-character target.
Repeated spine paths remain separate occurrences in book order. Results carry
projection v2, archive/chapter hashes, occurrence identity and UTF-16 offset;
stale/forged identities or ranges are refused. No projection or TXT/PDF anchor
schema changed. Queries/results are transient; only an explicit selection saves
its position through the existing reader route.

Limits: 1–256 UTF-16 units per query (not whitespace-only or containing the image
marker), 200 results, and 64 Mi UTF-16 units scanned per submitted search. A
visible notice distinguishes a result cap from a scan cap. Titles are bounded to
128 units and snippets to the query plus up to 48 units on either side (352 max),
rounded inward to full graphemes. Snippets use only this book's local projected
text; image markers display as spaces and there is no OCR. Matching supports
overlapping results and never combines the end of one chapter with the next.

Four-language UI uses semantic system fonts/colors. Search makes no I/O, network
or AI/model call and does not reread the archive. Generation tokens and current
result membership reject cancelled or superseded completions and stale row
callbacks. The existing parser/CSS support is unchanged; Naval's negative
margins still produce an explicit unsupported error.

`EpubSearchTests` adds eight host regressions and a UIKit/TextKit regression:
literal/case/overlap/CJK matching, repeated occurrences, Unicode/chapter end,
resource bounds, forged/stale results, real cancellation, adversarial completion
ordering, actual ZIP import/index reload and native pagination after a font
change. The reload test reconstructs LibraryStore/reader state from disk; it is
not an app process-kill test. Full SwiftUI taps, keyboard/dismissal behavior,
VoiceOver and physical-device search acceptance remain unverified.

## TXT pagination and reading positions

`TextPageLayout` measures plain-text lines with `NSTextContentStorage`,
`NSTextLayoutManager`, and `NSTextContainer`. Measurement and rendering share the
same font, zero line-fragment padding, and usable size after reader insets.
Bounded lookahead measures enough source for each page without repeatedly laying
out the entire remaining book. Ranges cover the full source without overlaps or
omissions. Page boundaries respect composed character sequences, including ZWJ
emoji, combining marks, flags, and CRLF. An unusably small container still advances
by one whole cluster; that cluster may be clipped when even one line cannot fit.

The persisted position remains a UTF-16 reading anchor. Resizing or changing the
font selects the new page containing that anchor and saves the same offset;
explicit previous/next navigation moves it to the destination page start. A page
change clears the old selection and stops speech. Selection ranges are translated
from page-local coordinates back to full-source coordinates before speech or the
shared context bridge uses them. The shared visible boundary is the measured page
end, while the library stores the stable resume anchor. Listening retains the
existing selection-or-remaining-TXT behavior.

Pagination currently runs synchronously when the source, usable size, or scaled
font changes; normal selection and page turns reuse the page ranges. Large-file
latency, rotation, actual glyph clipping, native selection, VoiceOver, and speech
interactions still need broader device/simulator acceptance. The eight TextKit
XCTest methods now execute successfully on iPhone 17 and iPad (A16), iOS 26.4,
including actual line fit, reflow, selection coordinates and saved anchors. This
fixture coverage does not replace interactive/long-session acceptance; see
`VALIDATION.md`.

## Run the source-only app

Open `InkflowNative.xcodeproj`, choose **InkflowNative**, then an iPhone/iPad simulator
and Run. This scheme needs no Kotlin/Native installation and supports the readers,
imports, navigation/settings, bookshelf, and speech. Its context panel explicitly reports that shared
skills/preparation are unavailable; it has no replacement skill registry or prompt
pipeline.

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNative -configuration Debug \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath /tmp/inkflow-native-derived CODE_SIGNING_ALLOWED=NO build
```

For a physical device, select your signing team in Xcode. Imported documents live
under `Documents/NativeLibrary/`. A damaged index is left untouched rather than
silently reset; preserve its files before manually restoring/removing that index.

## Build and use the actual shared KMP framework

Coordinate this task with any running Android Gradle builds. Routine Android
builds do **not** register Native targets or download their toolchain. Opt in:

```sh
cd android
./gradlew :core:assembleInkflowCoreDebugXCFramework -PenableIos=true
# Production framework, when needed:
./gradlew :core:assembleInkflowCoreReleaseXCFramework -PenableIos=true
```

Kotlin Gradle plugin/Native version is 2.2.20. The first opt-in build downloads the
matching Native compiler/dependencies if missing. The static framework includes
`iosArm64` and `iosSimulatorArm64`; Intel simulator support is not included.
Debug output: `android/core/build/XCFrameworks/debug/InkflowCore.xcframework`.

Before the EPUB increment, the real 2.2.20 Debug XCFramework was built on
2026-11-28 and the then-current sources linked against both ARM64 slices.
This EPUB increment has fresh simulator build/test evidence; its device slice
has not been compiled or run in this increment.
`SharedCoreBridge.swift` required no API changes. The simulator executable contains
the actual Kotlin runtime and `InkflowCoreApi` symbols; no substitute header or
stub library is used. The SharedCore scheme now also builds and executes
the current XCTest suite on both iPhone 17 and iPad (A16), iOS 26.4 (23E244). See the newest section of `VALIDATION.md` for exact
commands, result bundles and the remaining acceptance limits.

To reproduce the simulator compile/link and XCTest source type-check without a
runtime, from the repository root:

```sh
ios-native/scripts/check_swift.sh /tmp/inkflow-native-shared-check shared-core
```

The optional `shared-core` mode requires the real Debug simulator binary, defines
`INKFLOW_SHARED_CORE` and links it with `libc++`. Omitting that argument retains
the source-only check. It compiles app and XCTest targets with the locked SPM
package through `xcodebuild build-for-testing`; it does not run tests. The check
uses arm64 because the supplied Native framework has no Intel simulator slice.
The Xcode SharedCore configuration selects the device or simulator slice using SDK-specific framework paths for both app and test targets.

Then select **InkflowNativeSharedCore** (configuration **SharedCore**) in Xcode, or:

```sh
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath /tmp/inkflow-native-shared-derived ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
```

The SharedCore scheme requires the real framework and fails to link when it is
missing. It never silently falls back to source-only mode. Device builds use the
same XCFramework's device slice. No build phase invokes Gradle behind the scenes.

### Shared API and ownership

`InkflowCoreApi.readingSkills()` projects `ReadingSkillRegistry`.
`withStoredReadingSkills(storedDefinitions)` returns a new immutable configured
facade using `SkillCodec.decodeStored`; it does not mutate the original facade.
Its registry and assembler are reused for catalog lookup, import preview/merge,
JSON/Markdown export and preparation. The shared `previewReadingSkills`,
`mergeReadingSkills` and `exportReadingSkill` operations do not write files or
call a provider. Swift retains this configured facade in `SharedCoreBridge`
instead of decoding definitions or assembling prompts itself.

Explicit `prepareReadingRequest(...)` validates registered skill/workload,
authorization, UTF-16 offsets and visible selection end, then uses `AiRequest`
and the existing `AiContextAssembler`. Fractional progress is calculated from
the captured chapter/page and offset; only preceding visible source enters the
prompt. Preparation has no network or persistence side effects.

The returned request captures the complete skill definition. Future sending via
`InkflowCoreApi.execute(request, gateway, onDelta)` checks equality against the
gateway assembler's registry before calling **AiRequestGateway**. A matching ID
with changed instructions or metadata, or a missing skill, is rejected before
transport. `requestAssembler()` supplies the configured facade's assembler for
gateway construction, preserving custom instructions during reassembly. The
gateway retains authorization, routing, preflight, bounded fallback, usage and
stream delivery. This guard covers facade-prepared execution; it does not change
every direct gateway caller. A future iOS transport must use that boundary.
Task/evidence/mutation features remain with the existing shared domain and need
platform persistence before being exposed here.

### M7 custom Skills: current source scope (2026-12-03)

This describes the shared-workspace implementation, not final tests or milestone
acceptance. In the SharedCore reader context panel, **Custom Skills** opens a
paste-only JSON/Markdown sheet. Shared `SkillCodec` validation limits imports to
64 KiB UTF-8 and 16,000 instruction characters per skill. Preview displays the
name, ID, summary, full instructions and conflict notice without saving. Changing
the pasted text, cancelling or closing the sheet invalidates the pending preview.
Selecting a method or opening a panel never prepares or sends a model request;
only explicit **Prepare** assembles the local result.

Explicit confirmation re-reads disk, revalidates the captured input against the
latest registry and merges through `SkillImportPreview` with `overwrite = false`.
Built-in IDs become custom copies; duplicate custom IDs receive unique copy IDs.
`NativeSkillStore` atomically writes only portable custom definitions/metadata to
Application Support at `NativeReadingSkills/skills.json` (2 MiB storage limit),
with its directory excluded from device backups. Only a successful write
publishes the new configured bridge used by the picker and subsequent Prepare.
Malformed/future/oversized or invalid UTF-8 files are preserved and reported;
failed reloads or confirmations keep the previously working in-memory registry.

Each custom method offers JSON and Markdown export as selectable text and a
system share sheet. Export contains method definitions only, with no provider
credentials/configuration, conversations, book source, reading state or task
authorization. Built-in display titles follow the four interface languages;
custom titles/instructions and stable IDs remain verbatim. Source-only builds
have no replacement registry/codec and cannot import or prepare Skills.

The manager also accepts an explicitly chosen JSON, Markdown or UTF-8 text file
through the system Files picker. Reading runs off the main actor, checks the
original 64 KiB byte bound (including BOM), preserves the source, and only fills
the editor. Preview and confirmation remain separate actions; cancellation or
dismissal suppresses a late read result. Errors and reading state have all four
interface languages.

Absent from this iOS increment: WiFi Skill import, existing-method
editing or overwrite UI, persistence of global defaults or per-book bindings,
Skill ZIP backup/WebDAV synchronization, and provider configuration/sending.
The context picker starts at `reading.general` and is transient; saved method
definitions do not save a selection or book binding. The shared APIs and Android
features do not imply iOS parity. Skill metadata cannot grant tools, mutation
rights, generation scope or unread access; local Prepare keeps the existing
captured reading/UTF-16/spoiler limits. The app has no provider transport.

The [initial Skill acceptance](validation/2026-12-03/custom-skills/acceptance.md)
retains its original four-language results and the root-only font audit gap.
The [file input and actual large-text acceptance](validation/2026-12-03/skill-files/acceptance.md)
records this increment's real Files flows, measured sheet font growth, retained
failed attempts, source provenance and explicit limits.

## Tests and reproducibility

```sh
cd android
./gradlew :core:jvmTest --tests com.aceinandroid.inkflow.core.ai.InkflowCoreApiTest
cd ..
# With an installed simulator and the real Debug XCFramework:
xcodebuild -project ios-native/InkflowNative.xcodeproj \
  -scheme InkflowNativeSharedCore -configuration SharedCore \
  -destination 'platform=iOS Simulator,id=<available-device-UUID>' \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO test
```

The Kotlin JVM facade tests cover registry reuse, precise spoiler boundaries, invalid/unknown
requests, UTF-16 validation, and actual delegation through the existing gateway.
`LibraryStoreTests` covers sandbox copies, UTF-16 normalization, rejected formats,
PDF import/position persistence, and preserving a damaged index.
`TextPageLayoutTests` adds eight fixture/test methods for mixed CJK/Latin text,
long paragraphs, ZWJ emoji/combining marks/CRLF, lossless page coverage, small
containers, measured font/size changes, UIKit line fit, anchor lookup, actual
coordinator next/previous/selection behavior, and library resume persistence.
These tests require an installed simulator to execute; compilation alone does not
establish runtime layout correctness.

The new `AppPreferencesTests`, `HomeLibraryTests` and `LibraryRecoveryTests` use XCTest to cover manual
and automatic language precedence, raw language fallbacks, all preference choices,
unknown defaults, store isolation, motto preservation, old-index migration,
recency ordering, progress, and deletion. Recovery tests add real mixed-result
imports, UTF-8/BOM/UTF-16 deduplication, legacy digest migration, missing-copy
repair, rollback after index-write failure, duplicate-ID/path rejection,
per-book font restoration and an actual three-page PDF loaded through PDFKit on
the macOS host. Pure location tests validate page input, extreme bounds and
composed-character UTF-16 anchors. A further iOS-only coordinator test covers
explicit TXT jumps, stale queued callbacks and subsequent reflow; it has executed
on both simulator models above. Run the current 65 Foundation-compatible tests
against the real Foundation/Combine/library/EPUB sources on the macOS host even
without an iOS runtime:

```sh
ios-native/scripts/test_foundation.sh
```

This builds an isolated temporary Swift package using the exact locked
ZIPFoundation 0.9.21 dependency; it does not execute SwiftUI, UIKit pagination,
PDF rendering or speech. The earlier 82-source-only/four-bridge count is a historical snapshot. The
current Skill increment has 11 store and seven bridge/display test methods
when the real InkflowCore module is available, plus a source-only unavailability
test. They execute the actual Kotlin registry, configured Skill persistence and
export, precise reading/spoiler boundary, authorization/unknown-identifier
rejection and UTF-16 validation, plus the Swift bridge's local-preparation display. They neither
configure a provider nor call the gateway's execution method. The earlier 41-test
foundation record and 77-test EPUB record are historical snapshots. The file-input
increment passes 91 Foundation tests and 31 targeted SharedCore XCTest methods
on each of the explicit iPhone/iPad simulators (13 file + 11 store + seven bridge/display).
See `VALIDATION.md` for the scoped evidence and remaining UI/platform gaps.

The checked-in Xcode project and shared schemes are maintained with xcodeproj 1.27:

```sh
ruby ios-native/scripts/generate_project.rb
```

It updates source membership and settings in `ios-native/InkflowNative.xcodeproj`,
preserving existing target/file IDs and shared schemes; missing projects/schemes
are created. Repeated generation is idempotent. No Flutter file is read or modified. `scripts/check_swift.sh` can compile/link the source-only Swift
app against the installed simulator SDK without launching a simulator. This is a
compiler check, not runtime acceptance or a substitute for `xcodebuild test`.
Run it from the repository root:

```sh
ios-native/scripts/check_swift.sh /tmp/inkflow-native-m7-check
```
