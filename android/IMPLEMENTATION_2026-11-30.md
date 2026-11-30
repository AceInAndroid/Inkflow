# Inkflow implementation and validation — 2026-11-30

This records individual implementation and validation batches. M0–M7 remain
partially implemented/validated. Prior failures, private-book and long-reading
limits remain in [November 29](IMPLEMENTATION_2026-11-29.md) and
[November 28](IMPLEMENTATION_2026-11-28.md); historical passes are not current-build
release approval.

## C1 native AI reading outline

The EPUB reader's contents menu and TOC dialog now open the existing book-material
workspace in outline mode. The pure common `ReadingOutlineProjector` first applies
`BookWikiProjector.visible` with the actual book, progress, chapter and character
boundary. Known overview/part/chapter roots and concept/argument/method/theme/question
leaves reuse persisted IDs and original Evidence. Unknown kinds remain stored and
inactive. Chapter grouping uses a matching nonblank first-source href; CFI-only
sources do not invent parent relationships. Stable source ordering preserves
distinct material IDs, including distinct entries with identical titles/evidence.

The outline supports local search, material-mode switching, explicit source
inspection/navigation and the existing per-book ephemeral view-all confirmation.
Generation is the existing WIKI capability with read/selected/whole-book scope
planning, final confirmation, registered gateway, scheduler/checkpoint and
Evidence validation. No new schema, provider, task kind, authorization or automatic
request is introduced. Opening an empty TOC still offers the outline.

Mode, local query, consumed entry request and list position are hoisted into the
existing AI workspace. Recreating the Activity must not replay an old outline
entry over a later mode choice. Safe projection loading does not compose an empty
list over a retained deep viewport. Reading position and QueryBack continue to use
the existing resolver/reader path. Four-language strings use each existing locale;
titles/body/source controls wrap, with 48dp controls or 56dp in E-INK.

The first integration89 compact-screen UI run is retained: each API had 5 passes
and 2 failures caused by test viewport assumptions (a source container was partly
visible before its text, and a view-all banner was above the viewport). The tests
were changed to scroll to those actual labels; these initial failures are not
silently removed.
[API31 initial89](validation/2026-11-30/reading-outline/initial89-api31.json),
[API34 initial89](validation/2026-11-30/reading-outline/initial89-api34.json).

## First physical Android TTS validation

A USB Pixel 8 (hardware `shiba`, API37), with an installed Google Android TTS
service, ran the existing real-system-engine tests against the frozen standard89
app/test pair. Tests temporarily disable the app's online speech setting and
restore it afterwards; no fake playback callbacks or model endpoint is used.

- `NarrationPlaybackCallbacksTest`: **3 passed, 0 failed/skipped**, 3.569s. Actual
  natural completion preserves chapter/source/timer callback identity, explicit
  stop preserves the return target, and opening the narrator does not play.
- `NativeNarratorDeviceTest`: **5 passed, 0 failed, 1 skipped**, 16.010s. The skip
  requires a device without a speech engine. Actual playback pause/resume/stop,
  voice persistence, natural-only completion, foreground notification controls,
  localized playback status and notification removal on stop/end passed.

[Callbacks](validation/2026-11-30/real-tts/pixel8-callbacks89.json),
[Controls/notification](validation/2026-11-30/real-tts/pixel8-controls89.json),
[Exact89 source/APK hashes](validation/2026-11-30/integration89/build.json).
The installed app and test APK hashes were checked against the frozen manifest.
This proves the tested actual-engine/service paths, not lockscreen appearance,
Bluetooth hardware controls, sentence-range accuracy, multi-hour playback, physical
E-INK/foldable behavior or full M4 acceptance. Those remain uncovered.

## Frozen builds and retained regression results

Production code is identical in integration89–100 (standard SHA256
`d31d6f8c1abf5f863d37b86537c01790b720af187354242cca0cc59b4bffff4e`,
fullOcr `b74c455e2887a95a922e40efdb050c87e9e3b71e1e6825660cbebb3258f242d9`).
Each source/APK manifest records the exact test revision as well. The final100 build
passed core **345**, standard JVM **303**, fullOcr JVM **303**, packaging of both
app/test pairs and strict lint. Each flavor has **0 errors, 0 MissingTranslation**,
136 existing warnings and 5 hints. The four resource sets have 909 keys, with no
missing/extra/duplicate keys or format differences. No lint exemption was added.
[Build100 manifest](validation/2026-11-30/integration100/build.json).

Tests ran on isolated API31 standard and API34 fullOcr emulators at 360×640dp.
Historical attempts remain available:

- Initial89: each API 5 passed/2 failed on viewport assumptions, linked above.
- Retained90: recreation violated the isolated runner's unattached-window
  precondition; the first case terminated and the remaining eight were not run.
  The test now reuses the existing CREATED/recreate/RESUMED fixture path.
- Retained91: each API 8 passed/4 failed; tiny gesture travel and an offscreen
  full-view banner prevented the intended controls from being reached.
- Retained93: each API **9 outline UI tests passed**, including four languages,
  exact deep-list index/offset remount, actual Activity recreation, local search,
  revoked/rewound projections, empty TOC and no-request scope cancellation. The
  separate real-reader route failed because the modal owns another semantic
  window and outer fixture resource tags do not propagate.
- Scope94: each API **3 passed/0 failed/skipped**. Read, selected and full-book
  flows reach their existing confirmations, then cancel before final authorization;
  no model request or task is created. This does not prove model generation.
- Full default94: API31 **352 passed/6 failed/62 skipped**; API34
  **356 passed/6 failed/58 skipped** out of 420 each. Language settings (2), note
  editing (1) and QueryBack (3) UI failures remain explicitly recorded. Conditional
  opt-in and absent-engine skips are not passes.
- Reader95 and reader96: each API **0 passed/1 failed** after verified source
  navigation. The test incorrectly expected the original material to remain
  visible after moving the saved reader to the quote's start. Changing scroll
  direction did not fix it: live materials intentionally reproject against the
  current saved boundary, so the quote endpoint is now beyond that boundary.
  The corrected acceptance must prove retained mode, hidden out-of-bound rows,
  exact reading return and visible materials after reopening at that restored
  cursor, without widening a grant.
- Reader97: the full route/return/reopen assertions completed, but the final
  isolation assertion failed because its prefix match included the real reader's
  elapsed-time telemetry table. Only `tb_reading_time` is excluded from the AI
  table fingerprint; all AI/Wiki/task/action, preference/attempt and usage checks
  remain. No production telemetry behavior was changed.
- Recovery97: API31 7 passed/2 failed/2 skipped; API34 9 passed/2 failed/0 skipped.
  Note editing and all three QueryBack tests passed. The two language tests then
  reached Settings but assumed the Reading section was onscreen. The test now
  compares actual unclipped Compose layout positions for language-before-reading,
  and checks the visible appearance group when confirming Settings remains open.
- Reader99: each API **1 passed/0 failed/skipped**, 19.439s/23.336s. The real
  three-chapter EPUB ReaderScreen → contents → outline → verified source preview
  → actual source jump → return AI → exact original CFI/offset/progress return
  → reopen outline route passed. Current-boundary filtering and restored material
  visibility are both checked. A calibrated loopback endpoint saw zero app
  requests; no session/task/action, AI data, preference/attempt or usage change.
- Recovery99: API31 **9 passed/0 failed/2 skipped**, 81.565s; API34
  **11 passed/0 failed/skipped**, 127.123s. Both API33-only locale-manager
  cases correctly skip on API31. Language picker/manual/automatic/recreation,
  live dialog refresh, note editing and all three QueryBack regressions pass.
  [API31](validation/2026-11-30/integration99/api31-recovery.json),
  [API34](validation/2026-11-30/integration99/api34-recovery.json).

[Retained90 API31](validation/2026-11-30/reading-outline/retained90-api31.json),
[API34](validation/2026-11-30/reading-outline/retained90-api34.json);
[Retained91 API31](validation/2026-11-30/reading-outline/retained91-api31.json),
[API34](validation/2026-11-30/reading-outline/retained91-api34.json);
[Retained93 API31](validation/2026-11-30/reading-outline/retained93-api31.json),
[API34](validation/2026-11-30/reading-outline/retained93-api34.json);
[Scope94 API31](validation/2026-11-30/reading-outline/api31-scope94.json),
[API34](validation/2026-11-30/reading-outline/api34-scope94.json);
[Full94 API31](validation/2026-11-30/integration94/api31-full-suite.json),
[API34](validation/2026-11-30/integration94/api34-full-suite.json);
[Reader95 API31](validation/2026-11-30/reading-outline/api31-reader95.json),
[API34](validation/2026-11-30/reading-outline/api34-reader95.json).

## iOS illustrated EPUB viewport and process relaunch

Commit `879b3ccd` fixes a measured SwiftUI/TextKit viewport feedback loop:
non-scrolling UITextView intrinsic attachment sizes repeatedly shrank its proposed
width and triggered complete repagination. TextKitReader now accepts the finite
SwiftUI viewport proposal. The illustrated-page regression settles in under one
second on each tested simulator.

Fresh isolated iPhone/iPad iOS26.4 runs each passed **13 tests**, 26 total, with no
failures/skips. The designated private EPUB was imported through the production
LibraryStore path (66 chapters/16 illustrations). Decoded-image pixel comparison
proves actual illustration rendering; actual UI navigation/background/process
termination/relaunch/reopen preserves all stored position fields and exact visible
text. Illustration and relaunch proofs use different pages. Original app-data
hashes are unchanged. This source-only isolated harness does not prove the full
shared runtime, system file-importer UI, crash durability or physical iOS hardware.
See [iOS validation](../ios-native/VALIDATION.md)
and [machine summary](../ios-native/validation/2026-11-30/private-epub-ui-summary.json).


## Flutter inbound portable-profile sanitation (partial C5)

ZIP import, local backup restore and full WebDAV download now share
`DatabaseSyncManager.restoreDatabaseFromFile` →
`DatabasePortability.createImportSnapshot`. Confirmed/rejected local decisions
are preserved as captured, using the native clock/rejection/local-payload tie
rules. Opaque values remain unchanged; incoming candidates, session evidence and
whole profile undo records are removed. Ambiguous privacy schemas/unique
constraints/triggers/JSON and malformed clocks fail before live replacement.
The pre-existing backup/recovery boundary handles replacement failures.

The initial hard-v22-only integration was not shipped. Supported v1–v21 backups
now migrate in a separate copy via the existing DBHelper upgrade transaction,
then pass v22 sanitation. Pre-migration privacy/action checks prevent migration
from concealing an ambiguous layout or rewriting unsafe undo JSON. Staging never
renames live media, resets covers/preferences or marks live sync dirty. Original
stored media names are retained. Unversioned/future schemas and failed upgrades
leave the source and live database untouched.

The bounded Flutter suite freshly passed **186 tests**, including **37 real
sqflite FFI integration tests**, historical schema fixtures v1–v21 via local,
ZIP and fake WebDAV, source preservation, opaque decision merges, privacy removal,
migration failure and actual replacement rollback. Scoped analysis of all seven
Dart files reports no issues. Independent read-only review found no actionable
defect. ZIP coverage invokes extraction and restore directly, not the settings
UI asset/preferences sequence; old-media fixtures contain placeholder bytes;
rollback injection covers reopen failure, not disk-full/partial-copy/recovery
failure. Commit `7890ba73` is pushed to `origin/main`. Exact commands and limits:
[Flutter import contract](../docs/architecture/flutter-portable-profile-import.md).

This does not close C5. Legacy Flutter already has active profile writers and
context readers. Their DAO transactions and SyncRequestGate do not form a shared
restore gate; a decision committed after capture can still be lost. Stable-session
collection, global authorization/default/tombstone/delta behavior, physical media
rendering, credentialed WebDAV and atomic ZIP database/assets/preferences restore
remain separate gaps. No existing writer/context behavior is claimed disabled.

## Final device acceptance: retained full99 and targeted home100

The full default99 runs each completed 420 cases. Their original failures remain recorded:

| Device / flavor | Full99 passed / failed / skipped | Full99 seconds | Home100 passed / failed / skipped | Home100 seconds |
| --- | --- | --- | --- | --- |
| API31 / standard | 357 / 1 / 62 | 786.645 | 4 / 0 / 0 | 30.295 |
| API34 / fullOcr | 361 / 1 / 58 | 974.68 | 4 / 0 / 0 | 35.725 |

The only full99 failure on each device was HomeShellTest Settings lookup. Me retains
reading history, whose summary can push Settings below the 360×640dp viewport.
The test now scrolls to Settings and reacquires it; all navigation/theme/recreation
assertions remain. All four HomeShell cases pass in frozen100 on each device.
HomePresentation completed successfully; its API34 delay is unexplained.
No production source or app APK changed. The **only** test-source difference
between frozen99 and frozen100 is HomeShellTest.kt.

This is a completed full99 run plus explicit targeted recovery against identical
production APKs, **not a clean single-process full100 run**. The remaining full
release matrix and M0–M7 gates are not approved by this combined evidence.
Conditional skips remain skips. Source hashes, installed APK checks and raw counts
are retained in [acceptance provenance](validation/2026-11-30/integration100/device-acceptance.json).

[Full99 API31](validation/2026-11-30/integration99/api31-full-suite.json),
[API34](validation/2026-11-30/integration99/api34-full-suite.json);
[Home100 API31](validation/2026-11-30/integration100/api31-home.json),
[API34](validation/2026-11-30/integration100/api34-home.json).

## Release limits retained

M0–M7 are still active. The earlier OpenAI whole-book run completed 63/63 only
through explicit same-task recovery (45+18); Anthropic78 stopped at 3/63 after its
permitted same-provider correction and retains its checkpoint. Neither the outline
UI tests nor this batch closes cross-protocol full-book acceptance.

The two-hour reading proof belongs to integration65/66 (7200.634s, 5222 turns,
118 background cycles, one process restore, zero model calls/crashes/ANRs), not
this build or a physical device. Performance86 is an observation sample of 20 opens
and 100 turns, without the comparative baseline needed for the 10% regression gate.
Current-build two-hour reading, physical E-INK/foldable, lockscreen/Bluetooth,
complete M7 alignment and four-language native review remain uncovered.

## Reproduction and installable Android artifacts

The frozen100 command ran successfully from `android/`:

```sh
./gradlew :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest \
  :app:assembleStandardDebug :app:assembleFullOcrDebug \
  :app:assembleStandardDebugAndroidTest :app:assembleFullOcrDebugAndroidTest \
  :app:lintStandardDebug :app:lintFullOcrDebug
```

Each device run validates the installed app/test SHA256 against that frozen
pair before recording a scalar report. Dedicated reader route (replace serial
with `emulator-5582` for API31 standard or `emulator-5584` for API34 fullOcr):

```sh
adb -s emulator-5582 shell am instrument -w -r \
  -e class com.aceinandroid.inkflow.NativeReadingOutlineReaderDeviceTest \
  -e exerciseReadingOutlineReader true \
  com.aceinandroid.inkflow.test/com.aceinandroid.inkflow.NativeReaderStabilityRunner
```

The default suite uses `com.aceinandroid.inkflow.test/androidx.test.runner.AndroidJUnitRunner`
without opt-in flags. It does not run the opt-in outline UI/real-reader/scope
acceptance cases; those have separate reports. Frozen99 reader reports:
[API31](validation/2026-11-30/integration99/api31-reader.json),
[API34](validation/2026-11-30/integration99/api34-reader.json).
Retained failing reader96/97 and recovery97 reports remain in their versioned
validation directories. No integration98 device acceptance is claimed.

Installable Debug APKs are copied from the frozen100 pair into ignored local
`android/build/deliverables/integration100/`; they are never repository fixtures.
