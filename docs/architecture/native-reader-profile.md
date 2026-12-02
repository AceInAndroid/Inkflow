# Native ReaderProfile foundation (C5, preliminary)

Status: shared-core rules, atomic native state/actions and portable transport are implemented.
The native settings surface now exposes a device-local default-off gate and explicit
explanation-depth confirmation/rejection/reset/history/30-day undo through
NativeReadingActions. Explicit chat/explain can adopt confirmed typed preferences;
each gateway attempt records only the exact adopted keys. Fresh device acceptance
is recorded in [the explicit-use report](../../android/validation/2026-12-03/preference-adoption/acceptance.md).
Android now collects the bounded accepted-send behavioral slice described below:
one-shot bullets/prose choices in authenticated active reading sessions, through the
same action/undo boundary. [Accepted-send observation validation](../../android/validation/2026-12-03/preference-observation/acceptance.md) records the original layered coverage; the [three-session UI report](../../android/validation/2026-12-03/preference-promotion/acceptance.md) adds actual reader disposal/reentry, settings approval and subsequent transport adoption.
[Final process-recovery attempt3](../../android/validation/2026-12-03/reader-process-recovery/acceptance.md)
proves exact-anchor cold opening with a new reader UUID after foreground process
force-stop on two emulators, with Beta-enabled passive collection and model requests
both zero. Android task SavedState restoration, the two-hour gate and real
multi-device exchange remain open. This does not establish iOS observation
collection or complete C5/M6.
Earlier sections below describe their own historical slice, not the current caller graph.
Fresh transport evidence: [December 3 acceptance](../../android/validation/2026-12-03/preference-state/acceptance.md).
Historical complete-suite failures remain recorded: API31 library navigation,
API34 initial TXT page and API34 initial EPUB anchor. The latest chapter-load
snapshot/validity fix and new device results are tracked in
[the incremental sync and reader report](../../android/validation/2026-12-03/preference-delta-reader-load/acceptance.md).
A later green replay does not establish the cause of every historical timeout.

## Requirements and existing boundaries

- `DESIGN.md`, Reader Profile: candidate/confirmed/rejected; only confirmed enters
  context; explicit expression can surface immediately; behavioral inference
  needs three distinct reading sessions; rejection suppresses suggestions for
  90 days. `docs/todo/reading-loop-closure-gaps.md`, Reader Profile, additionally
  requires explainable signals, adopted-key audit, undo/default, Beta-off no
  collection and confirmed/rejected-only WebDAV sharing.
- Flutter `lib/service/ai/reading_agent_repository.dart`,
  `recordProfileEvidence` / `setProfileStatus`, owns same-value session-set
  accumulation and rejection expiry. `profileCandidates` uses confidence 1.
  `lib/models/reading_agent.dart`, `ReaderProfileItem`, owns the value map and
  timestamps. Supported keys are `explanationDepth`, `explanationOrder`,
  `teachingStyle`, `outputStructure`, `interruptionTolerance`; there is no
  per-key value vocabulary to port. Values here remain JSON data, not prompt
  instructions. Do not invent a native vocabulary without a separate contract.
- Flutter `lib/service/ai/agent_action_service.dart`, `recordProfileEvidence` /
  `setProfileStatus`, wraps writes in `ValidatedAiMutation` and requires runtime
  session/authorization. `reading_agent_runtime.dart` creates reading-session
  identity; `langchain_registry.dart` projects confirmed values into context.
  The repository test uses one/two/two/three and exercises confirmation undo
  and rejection. Repository-wide lookup found no production behavioral-signal
  caller of the wrapper; declarations and unit tests are not collection proof.
- `android/app/src/main/assets/schema_v22.json` already defines global
  `tb_reader_profile_items` with value JSON, confidence, session IDs, rejection
  expiry and timestamps. `tb_agent_actions` already permits action type
  `profile`. `BookStore.kt` installs this schema. No new table is needed.
- `android/app/src/main/kotlin/com/aceinandroid/inkflow/ai/NativeReadingActions.kt`
  is the existing authorized transaction / before-after snapshot / hash-checked
  undo boundary. Its scope allowlist omits `tb_reader_profile_items` and its
  history is book-scoped. It needs an explicit reusable global-profile action
  adapter before any native write; the pure reducer is not authorization.
- `android/core/src/commonMain/kotlin/com/aceinandroid/inkflow/core/ai/CoachActionTypes.kt` is a precedent for dependency-free
  local rules, not a profile action registration. `SkillCodec.kt` has bounded
  JSON handling, but its parser is private. This slice reuses its internal JSON
  string quoting helper only; it does not copy a parser or modify Skill code.
  `sync/ReadingAgentDelta.kt` already uses parsed `Map<String, Any?>` rows.
- `android/core/src/commonMain/kotlin/com/aceinandroid/inkflow/core/ai/AiRequestGateway.kt` / `AiContextAssembler` have no
  ReaderProfile projection. Android `NativeAiGateway` rebuilds trusted persisted
  context on each attempt. Integrate confirmed data there only after typed
  projection and adopted-key audit are designed; no UI-owned prompts or direct
  provider calls. No gateway/attempt/cost files are changed in this slice.
- `AiSessionRepository.kt` tracks chat sessions. `ReadingSessionTracker.kt`
  tracks duration, not a durable reading-session identity. Chat IDs, view
  rebuilds and individual interactions cannot count as distinct reading sessions.
- Book memory (`appendMemory`, wiki.memory, card-review actions) and
  `tb_book_reading_profiles` classification are not global ReaderProfile.
  Do not use those stores as a shortcut.
- `sync/ReadingAgentDelta.kt` and Android `NativeIncrementalSyncPackage` do not
  expose a global-profile extension. `NativeSkillSyncController.kt` provides a
  global Skill adapter precedent, but its artifact handling is Skill-specific.
  Flutter `reading_agent_sync_service.dart` also omits the global profile table.
  `NativeBackupManager.kt` copies the whole database and `NativeWebDavSync.kt`
  uploads that backup: excluding candidates from incremental rows alone cannot
  keep evidence local. Profile rows AND action snapshots need portable-snapshot
  filtering before claiming private evidence or confirmed/rejected-only sync.
- iOS has no ReaderProfile storage/action adapter. None is added here.

Exact native follow-up paths (read only in this slice):

- Storage: `android/app/src/main/kotlin/com/aceinandroid/inkflow/BookStore.kt`.
- Actions: `android/app/src/main/kotlin/com/aceinandroid/inkflow/ai/NativeReadingActions.kt`.
- Trusted context: `android/app/src/main/kotlin/com/aceinandroid/inkflow/ai/NativeAiGateway.kt`.
- Chat vs reading lifecycle: `android/app/src/main/kotlin/com/aceinandroid/inkflow/ai/AiSessionRepository.kt`
  and `android/app/src/main/kotlin/com/aceinandroid/inkflow/ReadingSessionTracker.kt`.
- Book delta: `android/core/src/commonMain/kotlin/com/aceinandroid/inkflow/core/sync/ReadingAgentDelta.kt`
  and `android/app/src/main/kotlin/com/aceinandroid/inkflow/NativeIncrementalSyncPackage.kt`.
- Global adapter precedent: `android/app/src/main/kotlin/com/aceinandroid/inkflow/NativeSkillSyncController.kt`
  and `android/app/src/main/kotlin/com/aceinandroid/inkflow/NativeSyncIntegration.kt`.
- Full database transport: `android/app/src/main/kotlin/com/aceinandroid/inkflow/NativeBackupManager.kt`
  and `android/app/src/main/kotlin/com/aceinandroid/inkflow/NativeWebDavSync.kt`.

## Reusable extension implemented in new files

`ReaderProfile.kt` provides pure, synchronous local state transitions and a
read-only record. `ReaderProfileCodec.kt` validates/snapshots already-parsed JSON
fields. It is a local domain envelope (`kind = reader-profile`, schema version 1),
**not** a new WebDAV artifact, database migration, v22 row decoder or wire parser.
A future storage adapter must map v22 fields, parse JSON using its existing
platform parser and derive evidence_count from distinct IDs. Duplicate JSON keys
and raw input byte limits remain that parser's responsibility.

The codec limits a record to 16 KiB of normalized JSON, 512 nodes, depth 8,
128 members per collection and 4096 UTF-16 units per string. It rejects invalid
Unicode, non-finite/non-JSON numbers, malformed known fields and invalid clocks.
Integral JVM/KMP number types normalize to Long; floating types normalize to
Double. Object ordering is irrelevant, but integer and floating representations
are deliberately not conflated. No cryptographic identity is inferred from this
structural comparison. Session IDs are bounded nonblank tokens; at most the
three distinct threshold witnesses are retained in deterministic order. A confirmed local envelope
also requires at least one local witness; a future evidence-free portable profile
needs its own validated projection/adapter rather than fabricated session IDs.

Unknown kind, schema version, key, status or additional envelope fields survive
bounded decode/encode as opaque records. They cannot expose confirmed data,
surface a candidate, or enter a rule transition. Known-key value maps remain
opaque bounded JSON: recognition does not authorize interpretation as a prompt.
The codec is not an authorization token; storage and sync are untrusted until
validated by the future action/context adapters.

Rule details:

- For the same value, duplicate session IDs do not advance confidence. The
  first and second distinct IDs remain hidden; the third reaches confidence 1.
  Later evidence is bounded. A different value starts a fresh three-session set.
- Explicit expression gives a ready candidate immediately, never confirmation.
  Once ready, same-value passive evidence does not lower readiness.
- An existing confirmed item is preserved by evidence collection, including
  conflicting explicit evidence. Replacing it needs a separate authorized edit.
  This deliberately fixes the Flutter repository's unconditional demotion.
- Rejection suppresses all values for that key until `now == rejectedUntil`.
  Collection at expiry starts fresh evidence, even for the old value. Old
  witnesses and explicit confidence cannot bypass rejection. Milliseconds use
  an injected clock, reject backwards time and check 90-day addition overflow.
- Confirmation requires a ready candidate and an explicit local decision at the
  future action boundary. Unconfirmation returns a confirmed item to a ready
  candidate. Restore-default deletion and conflict-safe undo belong to the
  future transactional adapter, not this reducer.
- Input fields are detached; returned field/value maps are copies. No ambient
  clock, persistence, UI, task scheduler, network or model is referenced.

## Contract tests and unimplemented acceptance gates

New common tests cover exact third session, duplicate/noisy events, value
replacement, explicit candidate, confirmed preservation, rejected suppression
and expiry reset, confirmation/unconfirmation, clock overflow, bounded codec,
Unicode, detached maps and unknown-kind/key/status/version round trips. They
were source-only at handoff; parent integration results are recorded below.

Before calling native C5 implemented, add integration contracts for:

1. Stable reading-session lifecycle, authentic session IDs and Beta-off gating;
   ordinary reading, profile observation and local decisions cause zero model
   calls. Explainable signal vocabulary and bounded observation provenance.
2. v22 row mapping, atomic profile + action writes, explicit decision grants,
   global history, hash-conflict undo, restart, undo-confirmation and restore
   default. State transitions alone cannot grant write authority.
3. Confirmed-only typed context projection, actual adopted-key audit per prompt,
   routing/fallback/budget preservation, no candidate/rejected/unknown values
   in context, and verified source/spoiler behavior remaining unchanged.
4. Versioned global sync integration with existing transport/singleflight;
   confirmed/rejected merge, unknown compatibility, rejection expiry, deletion,
   and candidate/session evidence exclusion from deltas, full backup AND action
   snapshots. HTTPS progress remains position-only. Do not sync this envelope.
5. Native persistence adapters and UI confirmation/rejection/default/undo flows
   for Android and iOS. Existing AI/Book/Practice UI ownership is unchanged.

Only these five new files belong to this slice: this document, the two
`ReaderProfile*.kt` commonMain files and the two `ReaderProfile*Test.kt`
commonTest files. No existing source or configuration needs editing.


## Parent integration validation (2026-11-29)

After the source-only handoff, the parent ran `./gradlew :core:jvmTest`
(integration71):332 tests,0 failures/errors/skips. This includes the14 profile
rule tests and10 profile codec tests. This validates the pure foundation only;
no native persistence, session capture, prompt adoption, backup/sync filtering or
user-facing feature has been enabled. The absence of these gates remains an
implementation gap, not a device/service acceptance pass.


## Native outbound snapshot adapter (2026-11-29, integration86)

`NativePortableDatabaseSnapshot` now filters the private copy consumed by native
ZIP and existing full WebDAV export. Only confirmed/rejected profile rows leave,
without evidence counts/session IDs; confidence is portable1/0 and values/expiry/
timestamps remain opaque. Candidate rows and whole profile action records,
including session IDs and both snapshots, are excluded and deleted bytes compacted.
Unrelated journal records and source data remain unchanged. No local envelope,
new record type, database table/version or backup version was introduced.

The source helper uses SQLite single-writer reservation while copying, including
WAL mode, with source locale initialization disabled and journal family preserved.
Android needs a writable handle for that lock; no source data/schema SQL mutation
or explicit checkpoint is issued. Residual nonempty WAL/rollback journals fail
closed before publication. If a writer commits between preflight and reservation,
closing the last writable connection may implicitly checkpoint its committed
frames; no committed data is discarded, and byte identity under concurrent
external commits is not promised. The sanitized copy is closed before transport and cleaned on every exit;
privacy-layout/JSON ambiguity fails before publication. Integration86 passed17
snapshot plus21 backup/transport component tests on API31 and34, source-byte and
rollback/WAL concurrent-writer contracts included. Exact evidence and retained
platform failures are in the [November29 report](../../android/IMPLEMENTATION_2026-11-29.md).

Native and Flutter outbound full snapshots now have separately tested privacy
adapters. Native inbound decision protection is recorded below. Flutter inbound
merging, default/deletion semantics, global delta, authentic session capture,
global authorized actions, context/adoption audit and UI remain separate gates. Collection/adoption remain disabled. The earlier foundation
status and no-caller statement continue to apply to `ReaderProfileRules`/codec;
they are not the implementation status of the new outbound-only adapter.


## Native inbound full-snapshot decision boundary (2026-11-29, integration88)

The reusable transport adapter runs on the validated staged v22 database after
BookStore closes and before the recovery marker/live-file replacement. ZIP and
full WebDAV share this hook. It reuses outbound sanitation; imported candidates,
witnesses and whole profile action records are never installed. It then merges
existing local confirmed/rejected decisions through a separate evidence-free
projection, never the local witness-bearing ReaderProfile codec.

Per key, a greater `updated_at` wins. At equal timestamps, rejection wins over
confirmation; at equal timestamp and equal status, retain the local payload.
This last conservative rule is not a convergence guarantee. Import does not
change the winning value, creation/update timestamps or rejection expiry, even
when that expiry is already past. Clocks must be usable nonnegative integers and
update cannot precede creation; rejection expiry must be an integer greater
than its decision update clock (it may already be past relative to import time).
Malformed portable decisions fail before any live replacement. Opaque values/unknown keys remain data, never adopted context.
Missing incoming rows and candidates cannot erase local decisions. An incoming
minimal v22 database lacking the profile table is accepted only when there are
no local decisions to preserve; otherwise fail before replacement rather than
create a second schema owner or silently lose decisions.

This is snapshot conflict protection, not a local authorization/default action.
The current application has no native profile writers. Capture-to-replacement
relies on that precondition; enabling authorized global profile writes must add
a shared mutation gate covering restore. Existing general database writers are
not claimed to be synchronized by the backup-operation mutex.

The v22 layout cannot represent default/deletion tombstones or distinguish an
explicit unconfirmation candidate from an observation. Those semantics, clock
skew/causal ordering and global deltas remain unresolved gates. Collection,
context adoption, actions and UI must stay disabled until those contracts and
verification are complete.

Implementation now uses `NativePortableProfileImport` and the existing staged
sanitizer. Independent review found that schema-level REPLACE/IGNORE constraints
could evict local winners despite matching column metadata. Inbound inserts now
explicitly use CONFLICT_ABORT. A new device regression fails on frozen87; final88
passes **69/69** per API31 standard and API34 fullOcr:52 snapshot/import/ZIP/fake-
WebDAV cases (11 import,17 snapshot,24 backup) plus17 related AI persistence/
completed-book regressions. Original87 green results and its red regression are
retained; they are not final acceptance.
Clocks/conflict ties, expired rejection/idempotence, incoming legacy witnesses and
both action snapshots, missing table, failure-before-replacement and interrupted
recovery are covered. Shared core332 and each Android JVM303 pass; both APKs and
strict lint pass with zero translation errors. Flutter outbound has81 targeted/
migration plus16 retained-sync/preference tests; incoming Flutter remains pending.
See the [November29 report](../../android/IMPLEMENTATION_2026-11-29.md) for exact
hashes, commands, results and limitations. These passes do not enable collection
or validate physical WebDAV, concurrent profile writers or default tombstones.

## December 3: closed vocabulary and portable reset fences

`ReaderPreferenceVocabulary` recognizes five stable preference keys and fourteen
closed choices. Only the first four keys can produce fixed presentation hints;
interruption tolerance never produces an instruction or authorizes an interruption,
tool, write or request. Unknown values, extra fields, nested objects and instruction
text have no projection. Recognition alone does not establish confirmation.
Native collection, preference decisions, context adoption and settings UI remain
**disabled**; these helpers do not bypass the five integration gates above.

`NativePortableProfileResets` extends the existing staged ZIP/full-WebDAV database
projection, using the existing v22 `tb_reading_sync_tombstones` layout. The exact
case-sensitive entity `readerProfileReset.v1` represents a durable reset fence:
`book_id = 0`, `entity_id = profile_key`, stable device identity and a positive
integer `deleted_at`. It contains no value, candidate, witness or action snapshot.
Unknown entity/version spellings are retained opaquely and never executed.

Fences merge by `(key, device)` with the greatest observed reset clock; the union
is bounded to 10,000 recognized markers. All device fences remain available and
are not expired or pruned. A fence removes **every legacy/unversioned row** for
its exact key during staged import/export, even if a backup supplies a later or
far-future `updated_at`. Missing rows alone never imply reset. A later explicit
decision will need a versioned operation register acknowledging the reset; a
legacy timestamp cannot clear the fence. No production reset writer is enabled
by this transport foundation.

The staged import validates both inputs before writing, preserves local fences,
and fails if the incoming database cannot represent them; it never invents a
missing table. It does not touch local/source bytes. The existing portable
sanitizer removes candidates, witnesses and whole profile journal records and
securely vacuums discarded bytes. Rejected decisions retain their original expiry;
a reset does not fabricate or renew a rejection period.

Every recognized identity comparison explicitly uses SQLite `COLLATE BINARY`.
Writes explicitly select `CONFLICT_ABORT`, so imported REPLACE/IGNORE constraints
or nonbinary uniqueness cannot silently collapse two barriers or delete an opaque
future entity. Such collisions abort the staged transaction. Marker reading,
merged-union bounds, duplicate device fences, unknown versions, expired rejection,
source immutability and staged rollback require real SQLite fixture coverage.

This is the full-snapshot boundary only. Global incremental delta integration,
atomic versioned register/projection binding, authenticated collection, future writers acquiring the shared
capture-to-live-replacement gate, authorized decisions and 30-day undo
are still required before native writers are enabled. In particular, undo needs
an operation revision independent of the effective decision's original time;
restoring an expired rejection must not renew `rejected_until` or loosen legacy
validation for unversioned rows.

### Versioned operation register and raw JSON bridge (foundation only)

`ReaderPreferenceRegister` keeps the operation revision `(counter, deviceId)`
separate from the effective confirmed/rejected decision's original creation,
decision and expiry times. Explicit reset is a complete versioned operation,
not absence or a fabricated rejection. Undo proposes a new revision carrying the
original effective value/timestamps verbatim, or a new reset when the before-image
was absent. It never synthesizes a reading-session witness.

A decision must acknowledge the greatest observed reset revision before it can
supersede it. That acknowledged fence travels with the winning decision, preventing
later merges of old unacknowledged decisions from resurrecting a preference.
Equal-counter resets win before the device tie-break; identical revisions with
different effective content fail closed. Callers must durably retain observed
revision ceilings and reset fences, including losing observations; the winning
record alone is not a complete ingestion journal. Unknown kind/version/key/operation
records round-trip opaquely and cannot participate in operations. Recognition and
pure proposals grant no authorization, database access, prompt adoption or undo TTL.

`NativeReaderPreferenceRegisterCodec` owns the bounded raw JSON boundary using
Android JsonReader plus explicit lexical checks. It rejects duplicate keys at every
level, Android's permissive literals/escapes, trailing input, invalid Unicode,
nonfinite numbers and int64 overflow. Core retains parsed-map envelope validation.
Encoding sorts object keys recursively and preserves exact integer values. The
16 KiB, depth, node, collection and string limits match the core codec. The bridge
has no production persistence or gateway caller yet.

Native integration must bind each complete register atomically to its v22 profile
projection and reset acknowledgement, then extend staged import and the global delta
branch together. The current sticky legacy fence must not remove a valid future
acknowledged projection, nor may a missing/mismatched register be interpreted as
reset. Existing legacy expiry validation remains strict until that binding is
validated. The shared restore gate and native saveable reader identity are now available as
described below; at this slice, actual process-death identity validation, global
action history/hash-safe undo, adopted-key audit and explicit UI were pending.
Later sections record their bounded follow-ups; the final cold-open recovery result
below does not establish Android task SavedState restoration across process death.


### Native reader lifetime and shared library serialization

One explicit book opening defines a device-local reading session. The reader owns
one UUID in its saveable state, independent of chat IDs, individual interactions,
page turns and sync generations. Background/resume and language/rotation/saved-state
restoration retain that ID. Closing the reader removes its saveable scope; explicitly
opening the same book again creates a fresh ID. A runtime handle is resolved only
for the resumed reader of the exact book. Pause/disposal revokes it, and a delayed
old handle cannot revoke the replacement handle. Handles and saved-state IDs grant
no mutation or model authority and never enter portable backup/sync. Native profile
collection still remains disabled, including Beta-off behavior; a future action
must validate the active handle together with the existing explicit authorization.

The duration tracker owns handle resume/pause/close alongside its existing monotonic
reading-time accounting; no profile evidence is collected by those lifecycle events.
`NativeLibraryMutationGate` exposes the same process-wide synchronous, reentrant
critical section used by whole-library export, restore and interrupted recovery.
Future profile writers must acquire it from their initial local-state capture through
commit; restore retains it through live replacement and rollback. It does not grant
authorization, replace SyncGate or cover existing unrelated writers automatically.

### Atomic v22 state binding contract

The native state and portable transport integration reuses `tb_reader_profile_items.value_json` for a bounded
`inkflow-reader-preference-state` schema-1 envelope. Its exact fields are `kind`,
`schemaVersion`, `key`, `register`, `observedCounter` and `candidate`. The complete
versioned register is evidence-free; candidate is the separate existing local
ReaderProfileCodec candidate, including its real session witnesses. The observed
counter retains the maximum revision encountered, even when that operation loses.
It must never be lowered by merge, decision or undo. No second table or schema
migration is required. The envelope's key must equal its containing SQLite key.

A candidate can coexist with a reset or with an expired rejection (candidate
creation must be at or after the original rejection expiry), but not a confirmed
choice. It never overrides a committed decision in prompt context. Candidate-only
state has no portable row. A portable committed state is reconstructed with
`candidate = null` and its original effective decision timestamps/expiry. Reset is
represented by a register with no effective decision and an inert candidate-status
SQLite projection with zero confidence/witnesses/timestamps; it is never fabricated
as a confirmed value or a 90-day rejection. The register, observed ceiling and all
projection columns must be written in one SQLite transaction under the shared
library gate. Declared projections that disagree with a known envelope fail closed.

Only this reserved exact kind is interpreted. Existing plain value maps remain
legacy decisions and are not silently upgraded or given fabricated witnesses.
Unknown state versions/fields and unknown register kinds/operations remain opaque
and non-executable. A future-version state cannot be exported by pretending to
understand its privacy layout: fail without modifying its source. Known state
transport must reconstruct its portable projection and remove the candidate before
any whole-database snapshot, incremental package or journal reaches a transport.
The existing legacy reset fence still applies until the corresponding complete
registered state explicitly acknowledges the observed reset. For this bridge a legacy
marker maps deterministically to a reset revision: counter = its positive `deleted_at`,
device ID = `legacy.` plus lowercase SHA-256 of the exact UTF-8 marker device ID.
The `legacy.` device namespace is reserved for this conversion. This operation has
no wall-clock decision time and does not manufacture a value or a witness. Every
observed marker participates in the register merge and durable counter ceiling;
its original tombstone remains portable. A later explicit decision must acknowledge
the greatest mapped reset. Unversioned rows remain subject to sticky deletion and
are never converted to a registered decision. Registered state takes precedence
over unversioned decisions, including a registered reset against a future legacy
clock. Import retains the maximum observed counter from both complete states,
even when one register loses, and reconstructs only evidence-free projections.

This binding contract is not a writer, authorization grant, sync rollout or prompt
adoption. Those call sites must be integrated and verified together before native
preference collection is enabled. Prompt projection uses confirmed supported
register decisions with exact closed vocabulary values, deterministic fixed hints
and actual adopted-key audit. Unknown/duplicate keys and interruption-tolerance
values never contribute prompt instructions or request authority.


## December3: global authorized native action adapter

`NativeReadingActions.readerPreferences` now exposes an internal global preference boundary using its existing snapshot/journal callbacks. Profile actions carry null book_id and a typed closed action metadata format; book-scoped undo refuses them. Capture/history/decision/reset/undo share `NativeLibraryMutationGate` with restore and transact atomically. Explicit authorization and exact row-plus-reset expectation precede writes. Thirty-day undo revalidates current hash, projection, reset markers and original action semantics, then calls the core reducer to create a higher operation revision. Rejection expiry is preserved, not renewed. Legacy/opaque rows remain inert and cannot be silently converted by this writer.

Twenty-two new SQLite cases and85 related actions/import/reset regressions pass107/107 per API31 FullOcr and API34 Standard. Core393, each flavor JVM303 passed/1 skipped, four APKs and strict lint pass. Independent static review reports no concrete finding; it did not run tests. [Detailed acceptance](../../android/validation/2026-12-03/preference-actions/acceptance.md) retains scope, exact build hashes and full-suite follow-up status. This adapter has **no production UI/collection/gateway caller**; it does not enable behavioral collection or complete C5/M6. Global incremental sync, authenticated collection/Beta gate, adopted-key audit and UI remain open. Existing full-snapshot sanitation removes both profile journal snapshots and witnesses, now also verified with actual writer records.


## Global incremental transport v1 contract (2026-12-03)

The next C5 increment extends the existing native WebDAV runner, package parser
and conditional-write branch. It does not add a synchronization service, table,
book, artifact, AI request or user decision journal entry. The fixed directory
is `inkflow/data/reader-preferences/v1`, with one existing device-ID JSON file
per installation. Its explicit envelope type is `inkflow.reader-preferences.v1`,
`schemaVersion` is 1, and neither `bookKey` nor `language` is permitted. The
branch validates the expected type independently of a nullable book key, on
both download and capture. Legacy book, vocabulary and Skill scopes continue to
reject profile rows. Existing byte/row/device/run limits, ETag compare-and-set,
bad-peer isolation and protection of unrecognized own packages apply unchanged.

Only `tb_reader_profile_items` and profile-specific reset rows in
`tb_reading_sync_tombstones` may occur. A profile row is reconstructed through
`NativeReaderPreferenceState.portable`/`values` after full projection validation.
It carries a complete supported register and the durable observed counter,
including losing operations. Candidate overlays, session witnesses, action
snapshots and metadata do not cross this boundary. A registered reset remains
portable even though its inert SQLite status is `candidate`; a candidate-only
row has no portable representation. Native plain legacy decisions are not
silently upgraded or assigned a new logical revision. Unsupported state privacy
layouts fail closed; remote files and local opaque data remain intact.

Capture and each whole-package merge hold `NativeLibraryMutationGate` before
obtaining the live `BookStore` database handle, then use one SQLite transaction.
All incoming rows must have the exact supported portable projection, no remote
candidate/evidence, no duplicate key and no foreign tombstone scope. Malformed
known state, same-revision different contents or a write failure rejects the
whole package. Merge reuses `ReaderPreferenceRegister.merge`, retains the maximum
observed ceiling and existing deterministic legacy reset bridges, and never
extends rejection expiry. Absence is not deletion. Live candidate preservation
must follow the existing state compatibility rules; staged-database sanitation
must never be applied to the live database.

This transport is invoked once outside the per-book loop, including an empty
library, under the existing manual/automatic synchronization lease. HTTPS
progress remains position-only. Transport does not confirm a candidate, create
an observation or grant prompt authority. Native collection/Beta gating,
production authorization UI, typed gateway adoption and adopted-key audit remain
separate release gates. Device and fixture evidence for this increment is
recorded separately from the historical full-snapshot validation above.


### Incremental implementation and compatibility boundary

`NativeReaderPreferenceSyncStore` now obtains `store.writableDatabase` only
inside the shared library gate. It checks each incoming SQLite projection with
the existing state validator, reuses the core register merge and deterministic
legacy-marker bridge, and writes with explicit `CONFLICT_ABORT`, including
updates. Imported extra UNIQUE constraints cannot silently replace another row.
There is no action journal entry for receiving a remote decision; a changed row
or fence invalidates the existing local action expectation by its normal hash.

Local candidate-only rows are absent from capture. A compatible local candidate
survives an unchanged register, a remote reset, or an expired rejection with a
suitable candidate creation time. A confirmed decision or a rejection incompatible
with that candidate clears it. Remote resets do not supply observation chronology
and cannot erase local witnesses merely by arriving later. Every outgoing copy
still removes the candidate and its witness projection. Plain legacy decisions
are skipped on capture, and receiving a decision/fence for an existing legacy row
rejects the entire package rather than inventing a revision or overwriting it.
This is an explicit compatibility limitation pending a separately authorized
migration; book/vocabulary/Skill package formats are unchanged. A rejected
profile capture can still fail the overall run after earlier branches have
committed, as in the existing per-branch transaction model.
Unknown state privacy layouts reject capture/merge and preserve their bytes.
Strict UTF-8 validation also covers legacy marker device strings.

The focused API31 FullOcr and API34 Standard suites each pass43/43 cases,
including23 new real-SQLite adapter cases and20 package/protocol/runner cases.
Both core/flavor unit suites, app/test APKs and strict lint pass; no translation
exemption was added. See the linked report for the complete regression outcome,
exact APK/source hashes and the retained interrupted intermediate test compile.
This is the native incremental adapter and fixture validation, not a fresh
physical multi-device WebDAV test, iOS integration or completion of C5/M6.


Final597-case regression: API31 FullOcr531 passed/65 skipped/1 initial-body failure
(448.078s); API34 Standard532 passed/65 skipped/0 failures(462.808s).
The API31 hardware-key test fails before dispatching any key; cached/following
snapshot reads disagree on spinner/body after the deadline. Cache staleness versus
late content completion is not yet established. All626 frozen sources match.
The complete Android release gate remains open; focused passes do not override it.


## Explicit preference use and audited request adoption (December 3)

`ReaderPreferenceSettings` is mounted in the existing AI settings entry from both
Settings and the reading AI panel using their existing BookStore. The device-only
`NativeAiStore.readingPreferencesEnabled` gate defaults off and is never portable.
A disabled gate retains decisions. A malformed/opaque preference cannot prevent
turning off this independent gate. This preceding explicit-use snapshot offered
explanationDepth only; the accepted-send increment below adds outputStructure
candidate approval and an observation writer. Other known confirmed keys still
contribute only their fixed vocabulary. There is no free-text prompt injection or
implicit model send.

`NativeReaderPreferenceActions.presentation` captures the displayed choice and its
state/reset-fence expectation under the library mutation gate. A fresh local
candidate takes presentation precedence over an expired rejected register; only a
confirmed winning register is eligible for prompt projection. The action path uses
abort-on-conflict writes so imported UNIQUE constraints cannot silently replace
another preference. Confirmation, rejection, reset and undo retain the existing
explicit authorization, transaction, monotonic revision and conflict checks.

`NativeAiGateway` supplies this projection to the existing `AiContextAssembler` only
when the local gate is enabled. Only explicitly authorized reading.chat/explain
without generation authorization consult it. Each transport attempt reprojects
the current state, including after a retry. `PreparedAiRequest` captures an immutable
adopted-key list that all observations for that attempt share. The private attempt
journal validates/sorts the prompt-capable key list, reads old missing fields as
empty and stores no preference values, witnesses or prompts. Translation, generation,
provider tests, ordinary reading, settings/navigation and gate changes stay outside
this adoption path.

Current verification and frozen artifacts are documented in the explicit-use
report linked above. The isolated UI test runs the actual AI settings Dialog through
NativeReaderStabilityRunner, with the Activity application's real locale/private
preferences; it uses a calibrated loopback request canary. Activity close/relaunch
proves persistence across Activity replacement. Its runner rejects Android's
attached-window recreate path, so this suite does **not** establish configuration
recreation or actual process-death persistence. Historical harness failures remain
in the report rather than being recounted as passing product cases.


## Android accepted-send format observations (December 3, 2026)

This slice extends the existing registered request, context assembler, native action,
local candidate and reading-session boundaries. It adds no provider, scheduler,
SQLite schema, portable entity, free-text inference or automatic model request.
Earlier no-observer statements describe the historical slices above.

- `AiReadingSheet` offers an optional, initially unselected **this reply only**
  bullets/prose choice. Only the explicit draft send forwards the typed
  `ReadingOutputStructure` on `AiRequest`. Default suggested-question sends forward
  no choice; quick-action/translation prefill, editing, choosing a chip, opening
  settings and ordinary reading do not collect. A locally rejected send (blank,
  already streaming, invalid selection or no provider configuration) cannot collect.
  Accepted local submission consumes the choice; it is never an account preference.
- `AiContextAssembler` maps the enum to fixed text only for authorized registered
  `reading.chat`/`reading.explain` without generation authorization. This one-shot
  instruction also works with Beta off, as an explicit request option. It overrides
  any confirmed outputStructure hint for that response. The overridden key is
  absent from `adoptedPreferenceKeys`; other confirmed keys keep their existing
  adoption/filtering/audit behavior. Candidate values never enter confirmed context.
- The collection event is **gateway transport admission**, not a draft callback or
  response completion. After a configured route, explicit authorization, first
  preflight and context assembly all succeed, `AiRequestGateway` mints an
  `AcceptedAiRequest` and invokes its acceptance observer once, immediately before
  the first transport attempt. Its constructor is internal to core; Android/UI
  cannot mint an acceptance capability. Failed preflight/assembly, unauthorized or
  unknown workloads, empty prompts and missing routes issue no capability. Fallback
  attempts revalidate normally and never invoke this observer again. An admitted
  send still counts if HTTP/streaming later fails or the user subsequently stops it;
  successful response generation is not a condition for observing a sent choice.
- `ReaderScreen` passes its existing `rememberSaveable(book.id)` UUID into the
  sheet/request. This is the same ID supplied to `ReadingSessionTracker`, whose
  `NativeReadingSessions` handle is active only while the reader is resumed.
  Neither request IDs nor `AiSessionRepository` chat IDs supply session witnesses.
  `NativeReaderPreferenceActions.observeAccepted` requires the exact active book
  and reader UUID. The active-handle lock remains held through the commit, so pause,
  replacement or delayed old-reader disposal cannot turn another reader into a
  witness. Restoring the same SavedState UUID remains the same witness.
- The default-off device gate is checked before collection and again under the
  shared library mutation gate. Gate updates acquire that gate too, linearizing
  disabling with the final check/commit. Beta off creates no candidate, observation
  journal or observation device identity. Disabling retains existing decisions and
  local evidence. It never authorizes transport.
- `NativeReadingActions.readerPreferences` is the sole observation writer. It
  reuses v22 projection validation, abort-on-conflict row writes, reset-fence
  resolution and the same transaction as the global `profile.observe` journal.
  The bounded local journal contains typed choice, request ID, book ID and the real
  reader UUID, never question/answer/source text. Opaque/legacy state remains inert;
  a failed observation rolls back and does not block an otherwise valid explicit
  send. No UI writes a profile table.
- A one-shot choice is behavioral evidence (`explicit = false`), even though choosing
  it is deliberate. Same-value sends retain at most three distinct reading UUIDs;
  duplicates and chat changes add none. A different choice starts a fresh witness
  set. `presentation` exposes local candidates only when `canSuggest` is true.
  The settings response-structure section has no candidate approval control before
  this threshold. Reaching it creates only a suggestion; separate explicit approval
  uses the existing confirm action. Confirmed decisions survive conflicting signals.
  Rejection is key-wide for the original 90 days, and expiry starts fresh witnesses.
- Reset, rejection, confirmation and undo remain on the same global action path.
  Observation undo replays the closed typed reducer to validate its journal and
  restores only the prior local candidate, preserving normalized registers/fences.
  It deletes a candidate-only row if there was no prior candidate or register.
  Decision/reset undo now also restores the captured prior candidate with its new
  monotonic decision/reset revision. The existing hash/fence conflict checks,
  explicit undo authorization and 30-day limit remain mandatory.
- Action-history retention follows the existing separate domains, rather than a
  shared 200-row budget. The gated profile writer expires and retains at most the
  latest 200 device-local global `profile.confirm/reject/reset/observe` journals,
  ordered by `created_at DESC, rowid DESC` (including ties). This runs in the same
  state/journal transaction under `NativeLibraryMutationGate`. Unknown action types,
  future/foreign session prefixes and book-scoped rows are outside this cleanup;
  ordinary book actions cannot prune global profiles. Registers, observed revision
  ceilings and retained tombstone reset fences do not depend on journal retention.
  Pruned actions lose undo availability; the 30-day undo limit still applies to
  retained actions. Existing book/coach/mystery retention domains remain separate.
- Candidate-only state has no portable projection. Existing snapshot sanitization
  removes observation journals and witness bytes, including free pages, and existing
  delta capture excludes local candidates. Observation does not add synchronization.

Verification is bounded to core contracts, isolated SQLite/device actions and the
Android build checks reported by the implementing task. These tests use in-memory
transport or local fixture data, without calling a model. They do not constitute
end-to-end ReaderScreen UI, process-death, physical multi-device transport, final
both-flavor release acceptance or M6 completion; the parent task owns final native
integration acceptance. No iOS code or validation/roadmap report is changed here.


## Three-reader-lifetime approval and transport adoption UI (December 3)

The [promotion UI report](../../android/validation/2026-12-03/preference-promotion/acceptance.md)
adds one explicit opt-in integration method. It mounts the actual ReaderScreen,
uses production Back/disposal and a fixture-host reentry button to obtain four
unique real reader UUIDs, and submits three typed one-off bullets requests through
the actual composer, gateway and loopback SSE provider. Candidate witnesses and
acceptance records must match those real UUIDs/request IDs. It opens the real AI
settings dialog and response-structure tab, confirms through its approval dialog,
then submits a fourth ordinary request with no one-off choice. The captured payload
must contain the confirmed fixed instruction, and its actual attempt must audit
only outputStructure; global profile/action snapshots remain unchanged by this send.
Exactly three observe journals and one confirm journal are required.

The method passes independently on both API31 FullOcr and API34 Standard after
correcting its new scroll helper within the original15s budget. Initial failed
attempts are retained. Full related-suite results and frozen APK/source provenance
are recorded in the report. Confirmation wording in all four languages now explicitly
separates confirming from observing a sent format; settings confirmation never
creates an extra observation or model request. Large-font settings checks capture
the actual localized approval paragraph before Confirm.

This is fixture-host reader reentry, not a fresh full bookshelf-navigation test or
process-death proof. The first three requests have an explicit one-off choice;
their empty adopted-key audits alone cannot prove an unconfirmed no-override
transport scenario. Candidate exclusion is separately asserted on the exact native
projection and covered by layered core/native tests. Real model response-format
quality, cross-book UI adoption and multi-device exchange remain open.


## Foreground process force-stop and cold-open recovery (December 3, 2026)

The [final attempt3 report](../../android/validation/2026-12-03/reader-process-recovery/acceptance.md)
records passes on API31 FullOcr and API34 Standard emulators using UUID-owned,
synthetic three-chapter EPUBs in `NativeReaderStabilityRunner`. The actual ReaderScreen,
native pagination, system keys, persisted chapter/CFI/offset and real active reading
handles remain in the path. The host force-stops a still-resumed, focused reader,
verifies the old PID is gone, then cold-opens the same persisted fixture in a new
process. The initial recovered chapter/CFI/offset and anchor digest match exactly;
a new reader lifetime receives a new UUID. Background/resume within each lifetime
retains its UUID. This proves that cold-open boundary only; Android task SavedState
automatic restoration and same-lifetime UUID continuation across process death
remain unverified.

API31 records 16 + 18 turns and 10461 + 10383 ms of measured active reading;
API34 records 15 + 17 turns and 10007 + 10496 ms. Each records three
background/resume cycles per process. Beta remains enabled, with no profile/action
collection, transport attempts or model requests, unchanged usage and a calibrated
zero-request loopback canary. Both results confirm run-owned fixture cleanup and
explicitly set `taskSavedStateRestorationCovered=false` and `meetsTwoHourGate=false`.

The [review closure](../../android/validation/2026-12-03/reader-process-recovery/review.md)
records the superseded first-attempt false-pass risks and their checks: re-read the
final atomic checkpoint after force-stop, validate its live-state/identity/heartbeat
freshness, publish success only after final APK hashes and cleanup, and persist
failure/interruption through guarded cleanup. The frozen final host regression has
13 passing fault-injection tests; the new recovery validator and existing long-read
validator each have four passing tests. Earlier results and failures remain retained.
The first-stage instrumentation reports process termination because it is force-stopped;
each subsequent recovery stage reports `OK (1 test)`.

This isolated result does not establish the complete default test suite, two-hour
reading, physical-device long reading/lock screen/Bluetooth/E-INK/foldable behavior,
real cross-book adoption, multi-device exchange or a performance improvement.
Complete-suite runner correction and results are tracked separately by the main
acceptance task; C5/M6 and the overall milestones remain open.
