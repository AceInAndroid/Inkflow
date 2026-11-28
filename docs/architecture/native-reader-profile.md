# Native ReaderProfile foundation (C5, preliminary)

Status: pure shared-core foundation, validated by parent integration71/75. This
slice adds no production callers, persistence, UI, model calls, dependency or sync
format. The initial source-only handoff was followed by the tests recorded below.
It does not complete C5 or change the master roadmap's status.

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

This closes only native outbound full-snapshot leakage. Flutter full snapshots,
incoming legacy data and merge/default semantics, global delta, authentic session
capture, global authorized actions, context/adoption audit and UI remain separate
unimplemented gates. Collection/adoption remain disabled. The earlier foundation
status and no-caller statement continue to apply to `ReaderProfileRules`/codec;
they are not the implementation status of the new outbound-only adapter.
