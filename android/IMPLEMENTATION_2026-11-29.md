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

The subsequent native/Flutter transport adapters below implement their bounded
portable-privacy work. Stable authenticated session capture, global authorized
actions/undo, confirmed prompt adoption, full decision/default synchronization
and native confirmation UI remain implementation work. C5 is not enabled or complete.

## Real whole-book and two-hour stability gates

The build46 OpenAI-compatible WHOLE_BOOK task completed **63/63 checkpoints**
after an explicit same-task recovery from its earlier transport failure. This is
not an uninterrupted run or current integration77 generation validation.
[Final report and preserved failure](IMPLEMENTATION_2026-11-28.md#final-openai-whole-book-completion-after-resume--build46--api34).

The formal two-hour reading run **passed** on dedicated API34 emulator-5584,
using the frozen integration65 fullOcr application / harness66 pair. This is
historical measured acceptance for65/66, not long-reading acceptance of current86.
The host gate was independently re-evaluated from the final numeric stage reports
with the unchanged, hash-verified validator and returned `meetsTwoHourGate=true`:

- **7,200.634 seconds active reading**, **5,222 real hardware page turns**;
  **240 forward / 236 backward chapter crossings**, seven distinct chapters.
- **118 background restores**, one verified force-stop/new-process boundary and
  exact persisted-anchor match before continued reading.
- **0 model requests**, unchanged usage accounting; calibrated fail-if-called
  canary; **0 crashes / 0 ANRs** with complete process-exit evidence.
- Peak PSS **247.12MiB**, peak native heap **38,919,616 bytes**, below the declared
  1,024MiB PSS cap. Per-stage first/last PSS were253,046/242,336KiB and
  239,169/242,523KiB; samples are retained, not a general leak-freedom claim.
- The private real EPUB was exercised without exporting text, images or model
  credentials. Owned fixtures were cleaned; existing library/config were retained.

[Final result](validation/2026-11-29/reader-stability-2h66/result.json),
[stage0](validation/2026-11-29/reader-stability-2h66/stage-0.json),
[stage1](validation/2026-11-29/reader-stability-2h66/stage-1.json),
[process exits](validation/2026-11-29/reader-stability-2h66/process-exits.json),
[provenance](validation/2026-11-29/reader-stability-2h66/provenance.json).
The earlier failed2h39 and corrected harness attempts remain recorded. Physical
multi-hour reading, TTS/Bluetooth/E-INK/foldable and current-build long reading
remain uncovered; this emulator result does not complete M4/M6 or full-book AI.

Current86 was separately smoke-tested on API34: **121.196 seconds** active
reading, **83 turns**, four background restores and one exact process restore;
zero model requests/crashes/ANRs, unchanged usage, owned-fixture cleanup passed.
Both installed hashes match86. The host correctly reports
`smoke_passed_below_2h` / `meetsTwoHourGate=false`; this is not an extension of
the65/66 formal run. [Result](validation/2026-11-29/reader-stability-smoke86/result.json).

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

## Additional real-book Anthropic whole-book test — failed, preserved

Frozen integration78 standard on API31 emulator-5582 ran an explicitly authorized
WHOLE_BOOK task against the configured local Anthropic-compatible endpoint and
specified EPUB (source SHA-256 is in the provenance). The one-test suite failed
in **102.024s**: **3/63 checkpoints**, **5 real completed requests/attempts**,
then JSON/schema validation failed after the existing single same-provider repair.
The service did not relax schema/Evidence validation or broaden scope. Four safe
materials had been retained; the partial all-view count was also four. Checkpoint
integrity was verified, the isolated fixture is preserved, and explicit same-input,
same-task recovery is available. No recovery has been executed for this task.

The server reported input5/output5702 tokens across the attempt, with no estimated
flag. These are exposed server counters, not an independent prompt-token audit or
cost estimate. App/provider preferences were isolated; private test-input files
were restored byte-for-byte after the run. An initial host source-transfer attempt
stalled before instrumentation/model invocation; the transfer was repaired before
this measured test, and it is not counted as a generation attempt.

[Safe failure](validation/2026-11-29/real-generation78-anthropic/initial-safe.json),
[APK/input provenance](validation/2026-11-29/real-generation78-anthropic/initial-provenance.json),
[complete terminal test result](validation/2026-11-29/real-generation78-anthropic/initial-terminal.json).
This failure remains a cross-protocol whole-book acceptance gap; the earlier
OpenAI63/63 explicitly resumed run is a separate result on build46.

## Book Hub projection revocation and stale async publication

Integration80 fixes two scope leaks in the existing Book Hub UI: a projection
remembered only by book could retain later material after full-view revocation
or a reading rewind, and copied source/correction dialogs could retain a body
outside the new accepted projection. `BookHubProjectionState` now binds accepted
boundary/materials to the current book, exact reader snapshot and view grant.
The scope change starts empty synchronously. Monotonic load tickets reject old
async completions; pollers and action/task finalizers invoke the current refresh.
Source IDs resolve against accepted records, and correction also requires the
current record version. A→B→A scopes do not revive an old dialog. This changes no
model request, generation permission, persisted reading progress or repository
filter authority.

Evidence distinguishes the production build from its UI harness:

- Original production78 with test79 failed all **3/3** scope regression cases on
  API34, demonstrating the stale dialog/editor behavior. This expected failure
  is retained in [the baseline](validation/2026-11-29/book-hub-scope/baseline78-harness79-api34.json).
- Production79 and production80 are byte-identical. Initial79 suites on each API
  retained **11 passes/1 failure**; API31 selected a preceding card's repeated
  Correct button, while API34 asserted dismissal before the explicit Close had
  settled. Harness80 fixed the dismissal wait; its API31 diagnostic still proved
  the editor contained “Early fixture body”, rather than the required late body.
  [Retained79 API31](validation/2026-11-29/book-hub-scope/retained79-api31.json),
  [API34](validation/2026-11-29/book-hub-scope/retained79-api34.json),
  [retained80 API31](validation/2026-11-29/book-hub-scope/final80-api31.json).
- The final81 harness locates the action below the requested material title,
  retaining the body assertion and all revocation/regrant assertions. Frozen
  production80 with this corrected harness passed **12/12** on API31 standard
  in **193.849s**, and **12/12** on API34 fullOcr in **228.316s**. Each suite has
  three actual source/correction/polling scope flows and nine next-action UI
  flows. The scope fixture calibrates a loopback canary and verifies zero
  application requests, usage records and persistent writes. Installed app/test
  hashes were checked before reinstalling either device.
  [API31](validation/2026-11-29/book-hub-scope/final80-harness81-api31.json),
  [API34](validation/2026-11-29/book-hub-scope/final80-harness81-api34.json),
  [exact harness provenance](validation/2026-11-29/book-hub-scope/final-harness-provenance.json).
- Frozen production80 builds passed core **332/332**, each Android JVM flavor
  **303/303**, both app/test APK builds and strict lint. Each lint has zero
  errors, zero MissingTranslation, 136 existing warnings and five hints.
  Four-language parity remains **904** keys with no key/duplicate/format errors.
  [Frozen80 source/APK hashes](validation/2026-11-29/integration80/build.json).

Installable production80 APKs are under `build/deliverables/integration80/`.
The next portable-profile batch is excluded from these production APKs and this
scope acceptance claim. Full default instrumentation of production80, the wider
UI matrix, physical devices, novel closure and whole milestones remain open.

## C5 native outbound portable database boundary

Native ZIP export and the existing full-library WebDAV upload now share a closed,
private v22 database projection. Candidates are removed; confirmed/rejected rows
retain opaque keys/values, rejection expiry and decision timestamps but carry zero
session witnesses/evidence count, normalized confidence1/0. Whole profile action
records are removed, including originating session IDs and before/after snapshots;
native scopes and direct profile keys are inspected on both sides. Other actions
remain byte-for-byte unchanged. Strict bounded JSON, privacy-layout/trigger checks
and unknown native-layout rejection fail before opening a ZIP destination or any
WebDAV publication. Missing privacy tables remain compatible with minimal existing
v22 fixtures. The private copy is securely deleted/compacted and integrity checked;
all temporary snapshot files are removed even on callback failure.

An independent worker's SQLite connection exposed a preexisting raw-copy race.
The helper now reserves SQLite's single writer across copying in rollback and WAL
modes. Android requires a writable handle for that reservation; it executes no
source data/schema writes or explicit checkpoint, preserves the journal family,
disables source locale-metadata initialization, and has a nondeleting corruption
handler. Nonempty source WAL/rollback journals fail before opening the source and
again after acquiring the reservation, rather than guessing at committed state.
With no intervening external commit, source-byte preservation, failure unlock,
WAL behavior, absent locale metadata and an independent atomic two-table writer
blocked during copying are verified on both APIs. This is an
outbound database fix, not activation of profile collection or prompt adoption.

Read-only review found no remaining copy-consistency blocker. One host-probed
limitation is explicit: if another writer commits WAL frames between preflight
and lock acquisition, export rejects them before publication, but closing the
last writable connection may let SQLite implicitly checkpoint those committed
frames. No committed data is discarded; source-byte identity under concurrent
external writes and absence of implicit checkpoints are not promised.

Validation and retained failures:

- Frozen86: core **332/332**, standard JVM **303/303**, fullOcr JVM **303/303**;
  both app/test APKs and strict lint pass, with zero errors/MissingTranslation,
  136 existing warnings/five hints per flavor. Production APKs match frozen85;
  only the stronger test harness changed. Four-language resource parity is904.
- Final86 **38/38** component/transport tests passed on API31 standard in
  **9.913s** and API34 fullOcr in **11.801s**. This includes17 direct snapshot
  tests and21 existing/new backup-manager tests: SQL and exported-byte sentinel
  removal; opaque decisions and local evidence preservation; ZIP restore and
  fake-WebDAV file-before-database publication; incompatible schema rejection
  before destination replacement/publication; both rollback/WAL concurrency.
  [API31](validation/2026-11-29/portable-profile/final86-api31.json),
  [API34](validation/2026-11-29/portable-profile/final86-api34.json),
  [build/source/APK provenance](validation/2026-11-29/integration86/build.json).
- Earlier83's API31 **34/34** pass preceded writer-reservation repair and does not
  prove concurrency. An invalid KTX import caused the retained82 compile failure.
  The first readonly-lock attempt84 failed API31 **22/37**, while rejecting a
  legitimate persisted-WAL source caused API34 **1/37** failure. These failures
  drove the platform-correct writable reservation; they are retained in the
  [portable-profile evidence directory](validation/2026-11-29/portable-profile/).
- The initial unrestricted default-suite launch incorrectly used the dedicated
  isolated UI runner. It stopped at three terminal tests on each API and is
  recorded as an invalid/incomplete harness run, never a production or suite pass.
  The corrected normal AndroidJUnitRunner rerun completed against the same frozen86
  installed hashes: API31 standard **344 passed / 52 conditional skips / 0 failed**
  in **511.059s**, API34 fullOcr **348 passed / 48 conditional skips / 0 failed**
  in **560.247s**, 396 terminal results each. Opt-in real-provider/stability cases
  remain skipped in this default run; they do not count as passes.
  [API31 default suite](validation/2026-11-29/integration86/api31-default.json),
  [API34 default suite](validation/2026-11-29/integration86/api34-default.json).

Frozen86 APKs: `build/deliverables/integration86/`. This does not complete C5.
The later Flutter outbound and native inbound slices below close their stated
transport gaps. Flutter incoming merging, global incremental decisions/default
tombstones, authentic session capture,
authorized global undo/default actions, typed confirmed-only context and UI remain
gates. API24–30 reservation behavior, physical WebDAV and the broad UI matrix are
uncovered; API31/34 component passes do not stand in for them. Backup version and
SQLite version remain unchanged. Evidence-free portable rows are never decoded
as witness-bearing local ReaderProfile records.


## Flutter outbound portable database boundary

The legacy Flutter full-WebDAV producer and ZIP export now share
`DatabasePortability.createSnapshot`. It uses SQLite `VACUUM INTO` for a consistent
private copy, validates the v22 privacy layouts and bounded strict action JSON,
removes candidates and whole profile actions, clears decision witnesses, preserves
opaque confirmed/rejected values/keys/clocks/expiry, and compacts deleted bytes.
The snapshot is closed before either transport uses it. ZIP admits exactly one
`databases/app_database.db`; live database directories, WAL and SHM are excluded.
Encoder failures remove partial archives; the export owner cleans snapshots and
uses the existing localized failure toast. No new dependency or schema/version.

Fresh Flutter3.35.6 / Dart3.9.2 validation: **81/81** targeted+database-migration
checks; **16/16** retained preference-credential/allowlist and incremental-sync
checks; focused analysis of all four changed files reports **no issues**.
Independent read-only review found no concrete actionable issue and separately
reran the **66/66** portability tests (a repeat, not66 additional distinct tests).
[Sources, commands, results and gaps](validation/2026-11-29/portable-profile/flutter-outbound.json).

Compatibility is explicit: SQLite **<3.27 cannot export** through these two
Flutter paths, affecting some Android<=28 environments. Export fails closed;
there is no checkpoint-then-raw-copy fallback. Host FFI does not validate every
platform driver; real Flutter-device/WebDAV and toast widget behavior remain
uncovered. Writer tests check consistency without deterministically forcing
write overlap during VACUUM; simultaneous exports and cleanup-I/O failures are
not proven. Incoming Flutter merge/default semantics remain separate C5 gates.


## Instrumented100k-character reader sample — integration86

API34 fullOcr completed **20/20 real bookshelf opens and100/100 hardware page
turns** in the existing opt-in performance harness (**501.670s**). Every open
restored the same exact persisted anchor/visible source page; turns matched the
fixture's source intervals. Existing book positions, preferences and accounted
AI usage were preserved; fixture cleanup passed.

Observed p50/p95: all20 opens **2348.52/3003.99ms**;100 hardware turns
**3619.89/7463.71ms**. The first fixture open was5236.60ms and was not a
process-cold measurement. These durations include instrumentation/source-semantics
observation. Gradle87 ran during part of the sample; there is **no controlled
before/after baseline**, no demonstrated cache speedup and no10-percent regression
acceptance from these numbers. The source is the synthetic100k single chapter;
private-book performance, process-cold starts and physical-device timing remain
uncovered. High observed latency remains a measurement/diagnosis item.

[Terminal test](validation/2026-11-29/integration86/api34-performance-test.json),
[all samples](validation/2026-11-29/integration86/api34-performance-samples.json),
[provenance and limits](validation/2026-11-29/integration86/api34-performance-provenance.json).


## Native inbound staged-profile protection — integration88

ZIP restore and full-WebDAV download now call `NativePortableProfileImport` after
BookStore closes and before the recovery marker/live replacement. The adapter
reads local decisions without writes, validates imported profile clocks/layout,
merges only confirmed/rejected opaque decisions, then reuses the existing strict
privacy sanitizer on the staged database. Imported candidates, evidence and whole
profile action records are removed; deleted bytes are compacted before install.

Greater `updated_at` wins; equal-time rejection wins; equal time/status retains
local. Absence/candidates cannot erase local decisions. Winning value, timestamps
and expiry remain unchanged, including an already-expired rejection. Creation/
update/expiry require valid integral clocks; rejection expiry must follow its
update timestamp. Missing incoming privacy table with local decisions, malformed
clocks/layouts and ambiguous action snapshots fail before replacement. A minimal
backup with no decisions remains supported; no new schema owner/table/version.

Independent review identified one P1 after87's original tests passed: an imported
extra `UNIQUE(status) ON CONFLICT REPLACE` constraint retained expected column
metadata but could silently evict another local winner during ordinary INSERT.
The fix explicitly uses `CONFLICT_ABORT` and checks unsuccessful insertion. This
also overrides imported IGNORE policies; failure rolls back staging before live
replacement. A new component case tests both REPLACE and IGNORE, and ZIP/fake-
WebDAV malformed-backup coverage checks database bytes, files, appearance and
restore-artifact cleanup. Review of the fix found no remaining actionable issue.

Retained regression evidence: frozen87 app plus corrected88 test harness fails
**0 passed /1 failed** as expected on API31 in **0.052s** because no IOException
was thrown for REPLACE. Its installed hashes/mixed-pair provenance are explicit.
[Red regression](validation/2026-11-29/portable-profile/inbound88-regression-red87-api31.json).
The original87 build,51+17 per-API passes and missed constraint coverage remain
in this evidence directory;87 is not the final delivered build.

Final frozen88 validation:

- Core **332/332**, standard JVM **303/303**, fullOcr JVM **303/303**.
  Both application/test APKs built; strict lint has **0 errors**, **0 missing
  translations**,136 existing warnings/five hints each. Four-language parity904.
  [Build, sources and hashes](validation/2026-11-29/integration88/build.json).
- API31 standard **69/69** in **11.587s**; API34 fullOcr **69/69** in **13.885s**;
  no skips/failures.52 privacy/backup cases comprise11 import +17 snapshot +24
  backup/transport cases.17 related restore-caller regressions cover AI session
  persistence, unknown-message compatibility, private config exclusion and
  completed-book archive/actions/undo backup behavior.
  [API31](validation/2026-11-29/portable-profile/inbound88-final-api31.json),
  [API34](validation/2026-11-29/portable-profile/inbound88-final-api34.json).

Current installable APKs: `build/deliverables/integration88/`; copied hashes were
verified against the frozen pair. This boundary is deliberately separate from
witness-bearing `ReaderProfileCodec`; it fabricates no evidence, authorization
receipt or model invocation. The current application has no native profile
writers. Enabling them requires a shared capture-to-replacement mutation gate;
the backup mutex alone is not arbitrary-writer protection. Same-time/local ties
do not promise convergence; clock skew, unconfirmation/default tombstones,
Flutter incoming merging, global deltas, collection/context/actions/UI and physical
WebDAV remain gaps. The65/66 two-hour and86 default/performance evidence above
retain their own build attribution; no88 two-hour/default-full-suite pass is claimed.
