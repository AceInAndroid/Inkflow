# Inkflow implementation and validation — 2026-11-28

This continues the complete M0–M7 objective. It does not release all milestones.
The approved requirements remain in [the master roadmap](../docs/todo/inkflow-master-roadmap.md).
The previous [integration24 report](IMPLEMENTATION_2026-11-27.md) remains historical evidence;
its results must not be presented as tests of these new changes.

## Implemented in this batch

- Reader menu: five capability-aware entries, native TXT/Markdown/FB2/MOBI/PDF bookmark anchors,
  existing EPUB CFI bookmarks, quick bookmark and AI/listen actions, five paper skins.
  The existing v22 note/bookmark storage and native settings v5 are reused.
- Page turns: actual old/new page content for Slide and Cover over 200 ms; None, reduced motion
  and E-INK configuration stay static. Hardware turns carry an explicit token; restoration,
  source navigation and typography reflow do not replay it.
- Local suggested questions: three method/context questions and authorized-answer follow-ups,
  invalidated by book/boundary/method context. Opening the suggestions is local; sending uses
  the existing registered gateway.
- QueryBack: original reader CFI/offset plus AI session, draft, stable message scroll anchor,
  tab and expansion state. Source navigation continues to validate original Evidence.
  Navigation state is ephemeral and never grants additional context to a new model request.
- Automatic reading: explicit start/stop, sentence pacing at 0.5–3x, transient highlight and
  real saved character positions. Toolbar, lifecycle, selection, dialogs, AI, lookup, speech
  and loading each own a pause bit. A live pre-write check also handles the interval before
  Compose cancels an old effect. Manual page navigation stops the timer; process restart
  does not enable it.
- Local Chinese selection: a documented, hand-authored seed lexicon, deterministic longest
  match, injectable local vocabulary and safe unknown-character fallback. Existing selection
  boundaries now share the UTF-16/combining/emoji cluster helper. It is not a full segmenter
  or a full UAX #29 implementation.
- iOS/iPadOS: Home/Library/Me, four Home styles, device-local appearance and language,
  persistent navigation/search, real TXT/PDF import recovery and position/font restoration.
  See [iOS validation](../ios-native/VALIDATION.md) for platform-specific scope and limitations.

## Verification checkpoint and regressions

- `/tmp/inkflow-integration-26.log`: core **244** and standard JVM **236** passed, zero
  failures/errors/skips; standard production and test APKs built.
- `/tmp/inkflow-integration-28-all.log`: both flavors, core/JVM, both instrumentation APKs
  and strict lint built successfully. Further production corrections below require the
  final validation recorded separately; this checkpoint alone is not final-package evidence.
- `/tmp/inkflow-r4-api31-device-final.log`: **4/4** page-animation device tests passed on
  API31 arm64, emulator-5582, **18.343 s**. Actual old/new pages, direction, intermediate
  frame, cancellation, accessibility and static modes are asserted.
- `/tmp/inkflow-menu-auto-31-api31.log`: **1/1** integrated real-reader device test passed,
  **30.092 s**. It exercises all menu entries, native bookmark add/remove, skin and animation
  persistence/v5 restore, materials/suggestions, sentence advancement, background and AI
  pauses/resume, hardware stop and a loopback provider canary asserting **zero requests**.
- iOS foundation: **25 macOS XCTest** cases passed. Twelve app Swift files compiled/linked
  for arm64 iOS Simulator; **37 XCTest methods were type-checked**. These counts alone do not
  claim UIKit/SwiftUI runtime execution. A subsequent real shared-core build and Swift
  link are recorded below; runtime execution remains a separate gate.

Failures were retained and fixed, not waived:

1. The first animation device run failed all four pixel comparisons because captures could
   precede the committed frame. Waiting for the frame commit and using PixelCopy fixed it
   without relaxing pixel thresholds.
2. Menu runs 26–28 exposed typography controls clipped below a partially expanded sheet;
   the content was not actually scrollable. The sheet now skips partial expansion and
   bounds its scroll viewport to the window height.
3. Menu runs 29–30 lacked the actual Activity after the isolated test Context replaced
   `LocalContext`. The corrected harness explicitly provides `LocalActivity`; the hardware
   assertion and zero-request canary remain enforced.
4. Independent review identified progress writes on a separate chapter-load path, a timer
   pause/recomposition interval, child image-dialog visibility and repeated source navigation
   against a regressed current cursor. These require the integration fixes and targeted
   follow-up evidence; earlier passes cannot substitute for those checks.

## Open gates

Full M5 coach/outline/archive/novel closure, R6 complex table/formula reinsertion,
M6 confirmed preference/card synchronization and complete iOS parity remain unfinished.
The full milestone and UI/device matrix remains required. No physical Android device is
currently connected; physical WiFi, usable speech callbacks/lockscreen/Bluetooth,
E-INK/foldable hardware and two-hour continuous reading are not proven by these emulator
checks. No comparative performance improvement is claimed.

The supplied LAN model became TCP-reachable during this batch. Real-model endpoint and
whole-book generation results must be recorded from explicit gateway/service runs before
claiming those acceptance items. Credentials and original book content must stay out of
this report and version control.

The iOS 26.4 arm64 runtime is now installed. Actual SharedCore builds and XCTest
execution passed on dedicated iPhone 17 and iPad (A16) simulators: **41 passed,
zero failures/skips on each**. This verifies the implemented TXT/PDF shell and
shared-core boundary tests, not EPUB support or complete M7 feature/UI parity.
Machine-readable summaries are retained in `validation/2026-11-28/`.

## Follow-up checkpoint: integration31/32 and real model scopes

- Shared core source batch `477986de` was committed and pushed to `main` after the
  244-case JVM suite passed. It contains local word selection/character boundaries
  and the independent automatic-reading pause/pacing contract.
- `integration31-all` completed in **2m16s**; `integration32-all` completed in
  **1m48s**. Core **244**, standard JVM **237**, fullOcr JVM **237**, all zero
  failures/errors/skips. Both app/test APK pairs built. Integration32 also replaces
  screen configuration height with actual window height for the menu viewport,
  uses float state cells, and removes two preference-edit lint hints.
- Integration32 strict lint: **142** findings per flavor (**136 warnings, 6 hints**),
  **zero errors**, **zero MissingTranslation**. Four-language resource checker:
  **849** base keys, no missing/extra/duplicate/format discrepancies.
- API34/fullOcr integration31 full run executed **298** tests and reported **3 failures**.
  Two `ReaderVolumeKeysTest` methods failed before their first key, because expected
  initial text was absent from accessibility. `ReaderMenuDeviceTest` timed out waiting
  for a hardware turn to stop automatic reading. These remain failed pending root-cause
  fixes and a fresh run; earlier targeted API31 passes do not override them.
- Independent review confirmed the shared position queue and live pause guard by
  static timing analysis. `AutomaticReadingDeviceTest` passed **1/1**, **6.967s**,
  covering real image-popup pause/resume including the parent callback. The live guard
  race itself is not claimed as a separately injected deterministic device test.
- QueryBack source-boundary and real-reader regressions passed **7/7** on API34.
  A new send after a source excursion uses the current boundary; original navigation
  authorization never enters the model request. See the native AI contract for the
  process-local, book/content-bound source-display capability.
- The exact iOS26.4 arm64 runtime is now installed. Real Kotlin/Native2.2.20
  `assembleInkflowCoreDebugXCFramework` succeeded in **45s**, producing actual device
  and simulator slices. Twelve Swift app files compile/link against each real slice;
  **41 XCTest methods type-check**. Binary symbols include the actual shared API and
  Kotlin runtime. Actual iPhone17 and iPad(A16) full suites each passed **41/41**
  with zero failures/skips; both builds succeeded. Detailed runtime scope and
  remaining EPUB/UI gaps are recorded in `../ios-native/VALIDATION.md`.

Real gateway/service runs use the user-supplied EPUB in isolated app data. No provider
credentials, book text, model answer or raw transport headers are retained in these
reports. Safe numeric reports are in `validation/2026-11-28/`:

| Protocol / scope | Result | Requests / checkpoints | Safe / explicit-all materials |
| --- | --- | --- | --- |
| OpenAI / initial title-only read fixture | Failed useful-output check; task completed with empty output | 1 / 1 | 0 / 0 |
| OpenAI / READ_BOUNDARY, including a substantive completed passage | Passed, **105.831s** | 4 / 4 | 13 / 13 |
| OpenAI / SELECTED_CHAPTERS, explicit unread-source consent | Passed, **215.900s** | 2 / 2 | 12 / 24 |
| OpenAI / WHOLE_BOOK | **Failed**, AiTransportFailure after **1,537.59s** | 16 attempted / 15 complete checkpoints of 63 | 15 / 130 retained before fixture cleanup |
| Anthropic / READ_BOUNDARY | **Failed**, JSONException after the allowed correction | 5 / 3 complete checkpoints of 4 | 1 / 1 retained before fixture cleanup |

Both passing generation runs verify exact source quotations and persisted checkpoints,
safe/full visibility, invalid-view-grant rejection, durable reopening, and unchanged
actual reader progress/CFI/offset. The title-only failure is retained; the fixture now
includes a real passage so empty metadata cannot count as useful generation acceptance.
A valid empty array is still permissible for an uninformative production fragment.

The long-reading host/runner compiles and its **4** host gate tests pass. It requires
measured active reading, real key turns across chapters, background recovery and a real
force-stop/new-process boundary. A short smoke cannot meet its >=7200s gate. No two-hour
result is claimed at this checkpoint; runtime smoke must precede the full run.

## R6 canonical metadata checkpoint

Core commit `875aab07` is pushed. The fresh core JVM suite passed **266** cases,
zero failures/errors/skips, including **22** fragment tests and nine frozen
canonical text/CFI snapshots. Table/Math metadata retains original UTF-16 ranges
and bounded untrusted HTML without changing text or anchors. Safe table rendering
and native pagination integration are still in progress; this checkpoint does
not certify R6 completion.

The real whole-book run above failed in transport and the Anthropic run failed
structured-output validation; neither is accepted as a completed scope. Their
numeric failure reports are retained. The opt-in harness originally cleaned all
fixtures even after failure; a durable resume mode is being added to permit
real checkpoint recovery without repeating already committed chunks. No
provider/schema/Evidence rule has been relaxed.

## 2026-11-29 follow-up: retained failures and R6 review

- Integration40 broad core, both JVM flavors, both app/test APKs and strict lint
  completed successfully in1m10s. Lint still reports136warnings/6hints and
  zeroerrors per flavor; no translation waiver was added. Later focused builds
  replace test XML, so counts must be read from the matching broad run.
- R6 API31 inline table device run39 passed4/4, including actual WebView pixels
  and native pagination/CFI reflow. Independent review subsequently found visual
  delivery, bitmap touch-coordinate and stale producer-reference gaps. Corrections
  and expanded touch tests are in progress; the earlier4passes do not cover them.
- API34 full-order rerun34:274passed,22skipped,2failed (Menu hardware DOWN delivery
  and Language page geometry). Volume assertions now use a fresh accessibility
  tree. The two remaining failures are not waived or reported as production fixes.
- Formal reading run39 completed both measured stages but **failed** native heap
  evidence validation. Original numerical reports and the failure are retained in
  [reader-stability-2h-39](validation/2026-11-29/reader-stability-2h-39/README.md).
  No model requests/crashes/ANRs were recorded; the complete2hgate remains open.
- iOS EPUB adapter is awaiting independent review. Jason's final SharedCore XCTest
  reports show61/61 on iPhone17 and iPad(A16); this does not establish complete M7
  parity or real-book/UI-matrix acceptance.

## Integration45 and API34 input/anchor diagnosis

- Fresh integration45 broad build succeeded in **1m20s**: core **266**, standard
  JVM **285**, fullOcr JVM **285**; zero failures/errors/skips. Both app/test
  pairs and strict lint built. Translation check has **857** base resources and
  zero missing/extra/duplicate/format errors for zh/ja/ko.
- API34's focused ordered language → volume → QueryBack → brightness → menu
  regression passed **19/19**. A final language helper rerun passed **1/1**.
  The full298-case suite has not yet been rerun against integration45.
- Menu instrumentation established that its first PAGE_DOWN DOWN left touch
  mode and established focus before Activity dispatch. The corrected fixture
  enters keyboard mode before injecting a single real DOWN/UP and restores
  touch mode afterwards; it still asserts real Window dispatch, key consumption,
  stopped automatic reading, stable offset and zero model calls. No production
  key handler was changed.
- Japanese reflow changed page27/50 to28/54 while preserving original offset
  **11748** inside the actual visible source slice **[11461,11880)**. The assertion
  now proves the unchanged exact source anchor remains visible rather than
  requiring a page number to survive geometry changes. Activity, chapter, progress,
  subsequent paging and zero-model checks remain enforced.
- The first durable whole-book apparatus run rejected an incorrect test expectation
  comparing authorized scope endpoint with the captured reading cursor, before
  sending any request. Production keeps these boundaries separate as required.
  The harness correction independently derives the authorized endpoint from the
  real chapter manifest and checks the captured snapshot separately; this is not
  a provider/schema/Evidence policy change. The failed probe is retained.

## R6 reviewed fixes and API31 original-preview evidence

- Review's three inline-table issues are corrected: retained layout owns its images
  and fragment bitmaps atomically; bitmap hits supply no fabricated character
  offset; invalidated producer references clear before unsupported-font/empty
  returns while an outgoing layout retains its own pixels until replacement.
  Independent static follow-up confirmed all three original paths closed.
- API31 latest synthetic original-preview2 + inline-fragment4 device tests passed
  **6/6,8.014s**, including real long-press/BACK/drag against the reader, theme/width
  reflow, canonical CFI equality, local CSS/image pixels, target scrolling and
  cancellation cleanup. [APK/source hashes and numerical evidence](validation/2026-11-29/epub-preview-api31/result.json).
- The reader menu's contents section now exposes a per-chapter original table/
  formula picker. Its temporary preview pauses automatic reading, owns its WebView
  and leaves global engine and persisted reading positions alone. Four-language
  loading/blocked/failure/limitation text is present; E-INK loading is static.
  Formula support remains explicitly dependent on the system renderer; a visual
  fence does not establish correct MathML rendering. Full reader-menu flow and
  API34/screen/theme matrix are still required.


## Original-preview review corrections (2026-11-29, integration50 pending)

- Independent review found unanchored CSS function scanning could repeatedly scan
  long identifier suffixes. Function and comment parsing now consume each input
  once, with cooperative cancellation and a monotonic processing deadline. Close
  publishes cancellation before waiting for a resource interceptor's monitor.
  Preparation also checks the caller's coroutine cancellation during ZIP/DOM/CSS
  processing. No script, network, MIME or URL policy was broadened.
- A chapter-loading race could associate the previous chapter's fragment metadata
  with the requested chapter. The menu and dialog now share a source snapshot
  guarded by `loadedChapter == position`, revalidate at activation, and reset the
  selected fragment when metadata changes.
- Targeted integration49 passed 28 preview-policy and 7 fragment-layout JVM tests,
  including megabyte identifiers, repeated unterminated comment prefixes, caller
  cancellation, a processing deadline and stale chapter rejection. Both standard
  APKs built. These are policy/regression results, not a full UI-matrix pass.
- Added a real reader-menu device regression for contents → original table → back
  → native text, checking exact CFI, device engine and zero model requests. Device
  execution and the fresh broad build are pending; earlier API31 six-test evidence
  remains historical and does not cover these security corrections.


## Reviewed preview/device follow-up and integration50

- Integration50 completed in **39s**: core **266**, standard JVM **290**, fullOcr
  JVM **290**, no failures/errors/skips; both app/test pairs and strict lint passed.
  Each flavor retains136warnings/6hints and zero MissingTranslation findings.
  Subsequent URL-boundary review required one more correction: URL rewriting is
  now in the same single-pass scanner; nested/unclosed URL arguments reject
  promptly, including200,000 repeated `url(` prefixes. Targeted build52 passed.
- Independent follow-up confirmed both original-preview findings closed in the
  latest source. Build54's API31 pair passed isolated preview/fragment **6/6** in
  **7.973s** and actual reader-menu **2/2** in **35.866s**.
  [Exact installed hashes, results and retained fixture failures](validation/2026-11-29/epub-preview-api31-54/README.md).
- The menu's keyboard setup now uses an actual non-paging TAB and proves the timer
  remains active before the single PAGE_DOWN. This resolves API31-specific input
  preparation; real Window dispatch/key consumption and stopped-timer checks
  remain. The earlier setter/focus precondition failures are retained.
- The separate540s native heap diagnostic reproduced allocated-byte zeros while
  verified live bitmap buffers existed. Raw counters and calibration are retained
  in [native heap probe evidence](validation/2026-11-29/native-heap-collector-probe/README.md).
  It does not change the failed two-hour gate or establish exact allocator-source
  attribution. No sample was discarded and residency is not allocated bytes.


## Integration55 and full API31 failure retained

- Fresh broad integration55 completed in **51s**: core266, standard JVM300,
  fullOcr JVM300; zero failures/errors/skips. Both app/test pairs and strict lint
  passed;136warnings/6hints per flavor, zero missing translations. Resource check
  remains857base keys and zero zh/ja/ko key/placeholder errors.
  [Build/source/APK hashes](validation/2026-11-29/integration55/build.json).
- Independent reader/AI review found three additional paths: returning during a
  chapter load, stale source lookup after a valid new send, and unknown animation
  settings blocking backup. The fixes retain queued-write order, invalidate source
  navigation revisions, and round-trip unknown string names with safe runtime
  fallback. Nine focused asynchronous JVM regressions passed. The two new strict
  backup device regressions passed in the full API31 run.
- Full standard API31 suite55 ran323tests: **289passed,31skipped,3failed**.
  All three failures are QueryBack's source-label scrolling before navigation;
  diagnosis remains open. [Per-test results and exact installed pair](validation/2026-11-29/integration55/api31-full.json).
  Earlier targeted passes do not supersede this failed full-order result.
- Matching fullOcr API34 suite55 completed on a separate temporary AVD
  (`emulator-5584`): **296passed,27skipped,0failed**,323unique tests in388.879s.
  All three QueryBack regressions passed here; the API31 failures remain open.
  [Per-test results and installed hashes](validation/2026-11-29/integration55/api34-full.json).
- The same API34 pair then passed all six opt-in fragment/original-preview tests
  under the isolated runner in9.837s. Local resources painted at the actual target
  while remote requests remained blocked.
  [Preview evidence](validation/2026-11-29/integration55/api34-preview.json).
  Device5580continues the retained live whole-book generation task independently.


## QueryBack API31 fixture diagnosis and retained follow-up

The original full323 result remains failed above. A matching production55 app
with a revised test pair reproduced stale API31 accessibility children/text/bounds
after the actual list scrolled. Per-node refresh changed the same lookup from
missing to the real citation; refreshing only the root was insufficient.
The fixture now refreshes every node before inspecting its children and bounds.
It retains source, draft, scroll, exact CFI/offset and zero-model checks.
The focused QueryBack run passed3/3; the final ordered34 run passed32, skipped2,
failed0. [Exact pair and per-test evidence](validation/2026-11-29/integration55/api31-queryback-ordered34.json).

The separate API34 480s allocator probe did not reproduce the API31 zero counter:
898 positive samples and both live-buffer calibrations were retained, alongside
its **failed reproduction assertion**. This is not reader acceptance.
[Raw diagnostic](validation/2026-11-29/native-heap-collector-api34-55/README.md).
The first API34 real-book smoke55 verified its initial anchor, then failed after
the first hardware turn with `source_page_timeout`,0credited turns/requests/crash/ANR.
Two unchanged-pair reruns passed30s smoke (32.976s/24turns and30.220s/22turns),
with exact anchors, both chapter directions and a verified process restore.
The original failure remains unresolved, not superseded;
[Diagnosis and both reruns](validation/2026-11-29/reader-stability-api34-diagnosis55.json). no two-hour gate
has passed and the earlier two-hour39 failed evidence remains authoritative.


## Final integration65: reader and local completion slice

Fresh broad build completed in33s: core294, standard/fullOcr JVM300each, both
application/test APK pairs and strict lint. No test failures/errors/skips;
136warnings/6hints per lint, zero errors or missing translations. Four-language
validation passed897base keys with zero translation/placeholder issues.
[Exact source/APK hashes and commands](validation/2026-11-29/integration65/README.md).

- API31 standard full352:312passed/40skipped/0failed,401.733s.
- API34 fullOcr full352:316passed/36skipped/0failed,435.228s.
- All original QueryBack cases passed in final full order on both devices; the
  failed integration55 report and refreshed-node fixture diagnosis remain above.
- Both full suites include14local completion actions and6archive projection
  tests. Real v22/CFI, authorization/rewind/unknown data, conservative synced
  visibility, future sync timestamps with real30day expiry, different receiving
  local book IDs, incremental tombstone non-revival, and native ZIP plus undo
  passed. Existing interactive candidate defaults remain unchanged.
- Explicit Book Hub UI9 passed on API31 in46.609s and API34 as part of the11pass
  combined invocation. It covers actual summary/preview/confirm/history/reopen/
  undo, four-language compact controls, stale full snapshot invalidation and
  zero application requests. Its calibrated canary controls are counted separately.
  The earlier build60 UI8pass/1failure remains in
  [completion evidence](validation/2026-11-29/book-completion/api31-ui-build60-failure.json).
- The final API34 original-preview2 and fragment-renderer4 tests passed. The
  initial combined invocation's4fragment skips (missing opt-in flag) are retained;
  a separately enabled matching-pair run passed4/4 in8.401s.

C3 now reuses the existing v22 Artifact/action/tombstone/sync/ZIP boundaries,
not a new database or model request. Completion and reopen history labels use
stable action kind with localized display. Captured snapshots omit incidental
selection/context, while full UI snapshots still invalidate stale previews.
Live goals/cards/difficulties/progress are never completed by archival history.
Whole M5 and next-action cross-entry execution remain open.

## Retained smoke65 failure and harness66 preparation

The final application65 with test65 again failed its first real hardware turn:
initial source/CFI matched, but Window received only ACTION_UP for PAGE_DOWN,
not ACTION_DOWN; the reader handler was not called and the original page/cursor
remained stable through the30s deadline.0credited turns/requests/crashes/ANRs.
[Bounded numeric diagnosis](validation/2026-11-29/reader-stability-smoke65/stage-0-failed.json).
This narrows the failure to input delivery; it is not proof of an allocator,
reader pagination or exact platform binary defect.

Harness66 changes test code only. It prepares keyboard input once with a real
non-paging TAB, verifies actual keyboard mode plus unchanged exact page/CFI and
zero requests, and starts measured reading afterwards. Every paging press still
uses exactly one injected down/up pair. The30s wait,150ms stability requirement,
source/position/memory/elapsed-time gates and two-hour threshold are unchanged.
Both test APKs and strict lints built successfully in10s; host gate self-tests4/4.
[Harness hashes and production identity](validation/2026-11-29/harness66/build.json).

The matching API34 smoke66 passed31.168s verified reading,34turns,8background
restores and1real process restore, with0requests/crash/ANR and valid positive
memory samples. Both stages observed the actual first PAGE_DOWN down/up, with
handler/window consumption. Their pre-TAB touch-mode state was already false;
this successful run therefore does not independently establish the causal
explanation of the earlier missing-down failure. The prior failure is retained.
[Full smoke report](validation/2026-11-29/reader-stability-smoke66/result.json).

A fresh7200s,2stage API34 formal run using this same frozen pair is **running**
under runId b8c00816-e70e-4338-a277-0cc4e2bf0cd7. It is not a two-hour pass.
The earlier2hour39 failure remains in the report until a new final result is
available; no zero sample, failed turn or long stall has been discarded.

The independent OpenAI whole-book task on build46 failed at45/63checkpoints
with AiTransportFailure. Its failure is preserved and the exact same task/model/
source/scope was explicitly resumed with45initial checkpoints; new requests
continued from checkpoint46. It remains in progress, not a whole-book pass.
[Retained failure and resume observation](validation/2026-11-29/real-generation46-resume45/provenance.json).


## Specified EPUB on final standard65

The authorized651242byte EPUB, SHA256
`db667ee3625a0a78667fefa0d5435d4bfec520b1182fae37ce166226166e7f76`,
passed the existing explicit transfer/UI acceptance1/1 in3.465s on API31.
Two host HTTP uploads returned201; the frozen test asserted unchanged bytes,
single duplicate identity, actual spine/TOC/search, exact character CFI,
NativePagedReader source semantics, open/close position and persisted usage
state. Existing library state remained unchanged and the new fixture was removed.
[Safe evidence](validation/2026-11-29/specifiedbook65-api31/results.json).

The successful route was host HTTP through adb forward and a temporary device
TCP relay to the WiFi-bound server. Physical WiFi was not tested. An earlier
loopback-forward connection failure and a host report-parser false negative are
both preserved beside the final report; the corrected conclusion uses the exact
terminal test status, OK1 marker and frozen assertion chain, not screenshot
existence. The screenshot contains source text and stays in device-private
storage. This test proves unchanged accounted usage, not an independent network
canary trace. No AI credentials were read by this transfer test.


## Final OpenAI whole-book completion after resume — build46 / API34

The earlier in-progress observation above is now superseded by final completion,
while its failure/resume evidence remains retained. On emulator-5580 the frozen
build46 standard app/test pair completed the explicitly resumed OpenAI-compatible
WHOLE_BOOK task: **1/1 passed, 1798.131s** for this final attempt. The terminal
method status is0, summary is `OK (1 test)`, and instrumentation completion is-1.
The parent reported host session31114 exit0. At verification time both installed APK hashes
were independently read and matched the frozen build46 APK files and original
provenance; this is **build46 evidence, not production65 generation acceptance**.
[Final terminal/provenance evidence](validation/2026-11-29/real-generation46-resume45/terminal-summary.json).

The only app-private content fetched for this verification was the named safe
report. It records completed **63/63 checkpoints**, **45 initial checkpoints**,
`checkpointIntegrityVerified=true`, `resumed=true`, and
`fixturePreserved=false` / `resumeAvailable=false`. The frozen test's successful
assertion chain verifies uncapped eligible WHOLE_BOOK chunks, frozen task/source/
provider/scope and captured reading boundary, an unchanged initial checkpoint
prefix, gateway calls only for pending chunk identities, all expected checkpoints,
nonempty source-backed materials, conservative safe visibility and an explicit
same-book grant. It also verifies the original reading anchor/text offset and
completed checkpoint persistence after reopening the fixture store, with no extra
model calls for those views/reopen checks. The original build46 APK provenance
contains APK hashes but no source-snapshot hash; the inspected source hash/line
references are recorded separately rather than inventing a historical source hash.
[Final safe report](validation/2026-11-29/real-generation46-resume45/final-safe.json).

The retained projections contain **13 safe / 629 explicitly authorized-all**
materials; safe is a subset, not an additional13. These are retained visibility
counts, not an independently reviewed semantic-quality claim. **THIS_ATTEMPT**
usage is18 requests,57126 input tokens and105113 output tokens, covering the18
remaining checkpoints; it is not cumulative usage for all attempts. Production
schema/Evidence validation and the bounded single-correction path remain in use.
The earlier45-checkpoint AiTransportFailure and in-progress47-checkpoint observation
are preserved byte-for-byte in
[retained-failure.json](validation/2026-11-29/real-generation46-resume45/retained-failure.json)
and
[resume-observed.json](validation/2026-11-29/real-generation46-resume45/resume-observed.json).

This proves **OpenAI-compatible whole-book completion after explicit recovery**,
not uninterrupted success, Anthropic whole-book completion, or an independent
content-quality audit. No private config, secret-bearing manifest, generated text,
model output or headers were exported. Verification performed no install,
force-stop or test execution and did not access emulator-5584 or any other device.
