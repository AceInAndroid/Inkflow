# Inkflow implementation and validation — 2026-11-29

This is a batch report, not M4/M5/M6/M7 release approval. Earlier results and
failures remain in [the November 28 report](IMPLEMENTATION_2026-11-28.md).

## C4 local transport-attempt observation

The registered shared gateway now has an optional synchronous metadata observer.
It observes transport attempts only after preflight and context assembly, with
STARTED and terminal states, actual selected provider/model/workload/role and
optional book/task IDs. A structured HTTP status is recorded only when exposed by
the transport. Existing bounded key retries stay on the selected provider; callback
failure, cancellation and partial output cannot silently resend or switch providers.
Observer exceptions and assertion failures cannot replace transport results;
other runtime Errors deliberately propagate. No prompt, source, response body,
error text, key, endpoint or config is added to the observation.

Android stores bounded device-local metadata in the existing AI workspace
preferences: up to 2048 attempts, 1 MiB and 366 days, with explicit truncation or
unreadable reporting. The synchronous ordered loop runs on Dispatchers.IO; a
cancellation terminal is written inline before propagating cancellation. The
health summary separates success, failure, stopped, unfinished and retry attempts.
Unfinished is not inferred failure, and missing tokens/prices are never invented.
These preferences do not enter portable settings, ZIP or WebDAV configuration.
No database, task, scope-authorization, source validation or sync format changes.

Validation performed so far:

- Integration73: API31 standard and API34 fullOcr each **44/44** component tests,
  zero failures/skips, with installed app/test hashes verified before reinstall.
  [API31](validation/2026-11-29/attempt-health/api31-health73.json),
  [API34](validation/2026-11-29/attempt-health/api34-health73.json).
- Integration77: shared-core **332/332**, standard JVM **300/300**, fullOcr JVM
  **300/300**, zero failures/errors/skips; both app and test APKs built. Each lint
  report has zero errors and zero MissingTranslation, **136 existing warnings**
  and six hints. A new UseKtx warning from integration73 was removed. All four
  locales have **904 keys** with duplicate/key/format-placeholder parity checked.
  [Build and exact source/APK hashes](validation/2026-11-29/integration77/build.json).
- The shared suite includes 14 attempt-observer contracts; the component suites
  include 12 Android journal contracts, actual loopback HTTP response status,
  cancellation, retained unknown metadata and portable-settings exclusion.
  Earlier build70's 26-test component result is retained as historical evidence.
- A mistaken core fixture assumed automatic cross-provider retry; it was corrected
  to test the existing selected-provider key policy, without changing routing.
  [Retained initial failure](validation/2026-11-29/attempt-health/retained-core-fixture-failure67.json).

Integration77 API34 fullOcr default instrumentation finished in **433.238s**:
**329 passed, 0 failed, 45 skipped** (374 terminal results). Skipped opt-in
network/real-book/specialized UI tests are not counted as passes. Installed app
and test hashes matched the frozen pair.
[Full per-test result](validation/2026-11-29/integration77/api34-full-suite.json).
The explicit current-build live gateway diagnostic also passed **1/1 test in
4.921s**, exercising **two real calls**: OpenAI-compatible and Anthropic, each
one attempt with the configured local model. The persisted attempt journal has
SUCCEEDED for both provider.test observations. The supplied private config was
kept in memory and restored byte-for-byte after the opted-in test cleaned its
input file. No provider registry setting was changed and no credential, endpoint,
prompt or generated body was exported.
[Terminal result](validation/2026-11-29/attempt-health/live-gateway77-api34.json),
[safe journal observations](validation/2026-11-29/attempt-health/live-gateway77-observed.json).
This validates provider diagnostics, not Anthropic whole-book generation or
semantic answer quality.

The new health UI has not received a full four-language visual/device matrix.
Physical-device network behavior, failure token accounting, real pricing and the
entire C4/milestone are not claimed complete.

## C5 pure ReaderProfile foundation

Commit f62b01a3 adds pure common rules and a bounded codec, with no production
capture/adoption/storage/UI activated. Three distinct reading-session witnesses
are required for inferred candidates; explicit input is still only a candidate.
Confirmed values are preserved and rejection suppresses collection for 90 days.
Unknown kinds/keys/statuses/versions stay opaque and inactive. The 14 rule and
10 codec tests passed in the shared suite. Kotlin Native simulator/device source
compilation passed, not a rebuilt framework link or new XCTest run.
[Architecture, follow-up boundaries and evidence](../docs/architecture/native-reader-profile.md).

Stable authenticated session capture, global authorized actions/undo, confirmed
prompt adoption, portable-snapshot privacy filtering, confirmed/rejected sync and
native confirmation UI remain implementation work. C5 is not enabled or complete.

## Real whole-book and two-hour stability gates

The build46 OpenAI-compatible WHOLE_BOOK task completed **63/63 checkpoints**
after an explicit same-task recovery from its earlier transport failure. This is
not an uninterrupted run or current integration77 generation validation.
[Final report and preserved failure](IMPLEMENTATION_2026-11-28.md#final-openai-whole-book-completion-after-resume--build46--api34).

The formal two-hour reading run remains active on the dedicated API34
emulator-5584, using the frozen integration65 application / harness66 pair.
Its requested duration is not a result. Until the final host report records
`meetsTwoHourGate=true`, the two-hour gate remains **pending**. No installation,
force-stop or unrelated test is allowed on that device during this run.

## C3 next-action integration — component and actual UI validation

The live Hub/Practice projection now opens the exact current card or goal, keeps
answers hidden until the explicit reveal control, and sends source-backed
checkpoint/difficulty navigation through the existing source/QueryBack path.
Execution re-reads the persisted candidate under the actual reading boundary;
a view-all grant or historical completed-book plan cannot grant a recommendation.
The panel owns book-isolated restorable closure policy selection. Opening,
recomputation, switching policy/book, returning from source and lifecycle refresh
perform local work only.

Static review identified two concrete state issues before delivery: snapshot
selection/context changes could invalidate results without triggering a refresh;
and delayed execution could return after a foreground refresh. The implementation
listens to the same complete snapshot used to judge result freshness, cancels
invalidated execution, and checks both execution and live-projection versions
before success or error publication. Follow-up static review closed both findings;
a deterministic delayed-IO device-race test remains a gap.

Final integration78 validation:

- Shared core **332/332**, standard JVM **300/300**, fullOcr JVM **300/300**;
  zero failures/errors/skips. Both application and instrumentation APKs built.
  Both strict lint runs: zero errors/MissingTranslation, 136 existing warnings
  and six hints. Four locales: **904 keys**, no duplicate/missing key or format
  mismatch. Kotlin Native iOS device/simulator source compilation also passed;
  this is not framework-link or XCTest runtime coverage.
  [Build/source/APK manifest](validation/2026-11-29/integration78/build.json).
- API31 standard explicit UI suite: **9/9**, **80.515s**; API34 fullOcr:
  **9/9**, **144.867s**. Every fixture uses an actual local network canary with
  a calibrated request; all application-request and usage-delta assertions are
  zero. Coverage includes review A→B→undo→A, exact goal/card, deleted candidate,
  rewind despite view-all, foreground refresh, unknown data remaining passive,
  book-isolated policy, hidden-panel return, selection-only snapshot changes,
  historical plan rejection, and actual reader source/AI/original anchor return.
  [API31 original run identity](validation/2026-11-29/next-reading-action/api31-production77-ui-fixed.json),
  [API34 final78 pair](validation/2026-11-29/next-reading-action/api34-integration78-ui.json).
  API31 ran the repaired test harness against production77; both APK hashes are
  byte-identical to final78. The original77 test APK was different and is not
  retrospectively called final78.
- Final78 API31 standard default instrumentation: **325 passed, 0 failed,
  49 skipped**, 374 terminal results in **384.519s**. Installed app/test hashes
  matched the frozen78 pair before any reinstall. Skip counts reflect actual
  device/opt-in conditions; skipped UI/network tests are covered only by their
  separate explicit reports, never counted as default-suite passes.
  [Full per-test report](validation/2026-11-29/integration78/api31-full-suite.json).
- The saved-state test stops the real Activity to CREATED, invokes real
  Activity.recreate(), verifies one new isolated runner mount, resumes, and
  verifies distinct per-book policies. The resumed preserve-window path and
  process-death restoration are **not covered** by this result.
- Installable debug APKs are frozen at
  `android/build/deliverables/integration78/inkflow-{standard,fullOcr}-debug.apk`.
  The production APKs are byte-identical to integration77; the test APKs changed.

Retained failures remain in
[the next-action evidence directory](validation/2026-11-29/next-reading-action/):
compile72; run73's eight fixture failures from TXT auto-split; run75's source
uniqueness/horizontal-helper issues; run76's three UI-helper failures; and the
intermediate77 stopped/recreation harness precondition failure. The final fixes
reuse unique source identities, bound the fixture below auto-split, inspect real
chip checked state, and locate actual practice-card controls. No production
schema or assertions were relaxed to obtain the final passes. Completion of
this next-action slice does not complete the separate novel clue/reveal loop,
all of C3, or the M5 milestone.
