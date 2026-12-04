# Inkflow native AI migration contract

Updated 2026-12-03. The Flutter gateway cannot be called from the standalone
KMP/Android application. Native P0 first introduces the same reusable boundaries;
features must extend these rather than instantiate another provider pipeline.

- `core.ai.AiRequest` identifies a registered workload, provider role, immutable
  reading snapshot, skill, history and explicit user authorization.
- `AiContextAssembler` alone constructs provider context. It filters local book
  context at the captured progress boundary and applies a character budget.
- `AiRequestGateway` owns routing, bounded key retries within the selected provider, and usage. Its
  transport is the existing Android `NativeAiClient`; pages never call it directly.
- Reading events, selection changes, opening panels and restoring sessions have
  no model side effects. Only explicit sends and confirmed tasks enter the gateway.
- Persistent sessions use existing v22 `tb_ai_sessions`; provider credentials stay
  in private device preferences and are excluded from portable backups.
- Long-running book generation must extend one task scheduler with safe points,
  durable paused restoration and validated Evidence. AI mutations must go through
  an authorized action service with conflict-safe, 30-day undo, never page SQL.
- Unknown workload/skill/artifact/task identifiers must fail closed or preserve
  opaque stored data. A provider failure cannot silently switch roles or add
  another provider's book context.

Native sync uses WebDAV, self-hosted HTTPS progress and local ZIP backups.
These are the supported synchronization and recovery boundaries.

Success is demonstrated by request/role/fallback/authorization and spoiler tests,
SQLite session compatibility/backup checks, targeted reader/dictionary tests,
then core tests, Android unit tests and both APK builds. Device acceptance and
credentialed provider tests are reported separately from local validation.

## Generation scope extension contract (2026-11-27)

Status: implemented with scoped regression evidence in the
[2026-11-27 implementation record](../../android/IMPLEMENTATION_2026-11-27.md).
Integration15 passed all 13 generation methods on both API31/34, covering the
three scopes, persisted authorization, source changes, legacy compatibility,
one same-provider correction and checkpoints. Integration16 passed all 10
preflight methods on both devices, including the production constructor and
local HTTP/SSE transport path. Production integration24 (native commit `dcc3606d`) built both flavors and
passed core/JVM checks; its API31 standard suite reports 262 passed, 21
assumption-skipped, 0 failed; API34 fullOcr reports 266 passed, 17
assumption-skipped, 0 failed. These are bounded regressions, not full live-model scope/UI acceptance
or M0–M7 milestone delivery. Whole-book live generation and physical-device
acceptance remain open. This section defines required behavior; the 2026-11-26
completed/read-chapter-only result remains a historical baseline.

### GenerationAuthorization and payload v2

Extend the existing scheduler and request boundary with a reusable
`GenerationAuthorization`, with an explicitly confirmed scope:

- `READ_BOUNDARY`: chapters permitted by the captured exact reading boundary.
- `SELECTED_CHAPTERS`: the immutable chapter list shown in the confirmation;
  unread chapters require an explicit spoiler and source-transmission disclosure.
- `WHOLE_BOOK`: all eligible chapters listed for this book, including unread
  content, after one explicit confirmation for this generation task. “Whole book”
  is an authorization scope, not a promise to send one unbounded provider request.

Authorization fixes `bookId`, `taskId`, scope, the ordered chapter list, source
hashes (book identity and chapter-content hashes), and explicit user consent.
Store the confirmed scope and consent provenance with the durable task; a Boolean
`userAuthorized` alone cannot authorize unread content. Allocate the task identity
before binding authorization and persist both atomically. Freeze or invalidate a
plan when its sources change; never silently append new chapters to a task.
A resume can reuse the same authorization only for the same task, sources and
chapter list. New scope, new task, expanded list or changed content requires a new
confirmation. Pause/cancel and recovery remain available at safe points.

Generation task payload **v2** carries a version discriminator and the complete
`GenerationAuthorization` alongside the existing kind, pipeline version, captured
reading snapshot, source manifest and checkpoint information. Existing payload
**v1** (including legacy payloads without the new version discriminator) means
`READ_BOUNDARY` only: keep its original captured boundary and chapter list, never
infer `WHOLE_BOOK` from a high progress value or migrate consent by default.
Unverifiable legacy payloads remain paused or fail closed with an actionable
message; unknown future payload versions are preserved and cannot execute.
Reuse v22 task/payload storage rather than introducing a parallel task table.

### Request routing and repeated validation

`AiRequest` gains an optional generation-scope authorization reference/envelope.
Only registered **generation workloads** may consume it: the current registry
identifies `reading.wiki`, `reading.atlas` and chapter-generation `reading.notes`;
any future generation workload must explicitly declare that capability. A shared
workload ID does not automatically authorize every caller: note organization
under `reading.notes` remains limited to its own frozen selected-note sources and
cannot acquire unread book context through a generation authorization.
Chat, selection explanation, translation, provider diagnostics, local reading
events and unknown workloads cannot use this envelope to expand their boundary.

The gateway and `AiContextAssembler` validate workload capability and the bound
book/task/sources; UI code cannot directly bypass the assembler or alter the
reading snapshot to look fully read. Generation permission widens only this
confirmed task's source input, never ordinary chat history, local projections,
reading progress or provider fallback roles. Exact quotations, chapter identity,
source offsets and `visibleFromProgress` remain required Evidence.

Revalidate **before reading sources**, **before every provider call** (including
retries/corrections), and **before committing results**. Check book/task identity,
explicit consent, scope, chapter membership, content hashes, task state and
applicable captured boundary. Reject revoked/cancelled, stale, mismatched or
expanded inputs; do not consume the model or overwrite usable data on failure.
The write gate remains the authorized action/mutation service with atomic
checkpoint/result commits and conflict-safe undo. Scheduler restoration stays
paused; an explicit resume does not broaden the original permission.

### Generation consent and viewing consent are independent

The confirmation shows selected range, unread coverage/spoiler warning, provider,
estimated input scale/batches (not invented billing), output kinds and controls.
One confirmation authorizes the frozen whole-book generation task; do not request
consent per chapter. Never fake reading progress to obtain full-book inputs.

Default Book Hub, Wiki, Atlas, search, suggestions and context projections remain
filtered to **already read** content, even after whole-book generation. “View all
results” is a separate explicit **local authorization for this book and this
viewing session**. It may expose already generated unread material and its sources
only within that view. It does not run a model, change reading position/progress,
change default spoiler visibility, grant another book/device access, or expand
ordinary chat context. Leaving the viewing session, switching books or restarting
clears that viewing grant; returning to the safe view restores read-boundary
filtering. Source navigation revalidates the applicable viewing grant.

### Schema correction, checkpoints and failures

Malformed Wiki/Atlas structured output may trigger **at most one schema correction
with the same provider** (same selected provider identity, no cross-provider
correction). Reuse the same authorization, validated source slice, role, budget
and schema; record correction usage and failure separately. Do not loop on bad
JSON, invent evidence, widen scope or silently switch providers to correct it.
This limit complements the existing gateway's bounded transport/key retries;
a partial stream must not be duplicated by a new fallback attempt.

Validate corrected output through the same schema, unknown-kind, exact-Evidence,
spoiler and mutation gates. If still invalid, retain all valid checkpoints and
previous usable results, mark the failed unit with a retryable/actionable reason,
and expose pause/resume/cancel. Resume skips committed source hashes; explicit
retry cannot erase completed checkpoints or regenerate unrelated chapters.

Implementation acceptance must cover v1/v2 compatibility, all three scopes,
workload/caller isolation, forged and stale authorization, each validation gate,
restart/resume/cancel, one-correction exhaustion, atomic checkpoint writes,
unknown versions/kinds, local view-all revocation and ordinary-reading zero model
calls. Fresh evidence belongs in the implementation's acceptance record.


## Approved specification references

The [master roadmap](../todo/inkflow-master-roadmap.md) owns milestone states.
The [AI/Skill specification](../todo/inkflow-ai-interaction-and-skills-spec.md)
defines the product flows, the [UI specification](../todo/inkflow-ui-structure-and-specs.md)
defines phone/wide-screen presentation, and the
[reader interaction specification](../todo/inkflow-reader-interaction-spec.md)
defines selection and source-return behavior. These specifications extend this
contract; their approval is not implementation or acceptance evidence.

## QueryBack source display boundary (2026-11-28)

An excursion through a verified source can move the saved reading cursor backwards.
`NativeBookSourceResolver.NavigationAuthorization` therefore captures the minimum of
an existing validated reader snapshot and the actual `BookStore` cursor before the
first jump. Its constructor is private; capture validates the persisted EPUB CFI or
native offset and binds the capability to the book, canonical file, content hash
and exact snapshot. Repeated source clicks can reuse that process-local capability
to display sources that were already inside the original boundary. Every click
still checks the exact quotation, chapter, offset, progress and unchanged content.

The capability belongs only to ephemeral `QueryBackAiAnchor` navigation state. It
is not persisted, backed up, synchronized, passed to an `AiRequest`, or used by the
context assembler. New sends use the actual current reader snapshot and clear the
excursion. A malformed source cannot erase the original return position. Book or
content changes invalidate the capability. Explicit all-content viewing continues
to require the separate existing `BookViewAuthorization`; source-return state does
not grant access to unread content.


## Transport-attempt observation boundary (2026-11-29)

The existing `AiRequestGateway` owns the only transport loop. Its optional
synchronous metadata observer receives a start and terminal status only after
preflight and context assembly succeed. It carries request/workload, actual
provider/model, book/task IDs, ordinal, partial-output presence and structured
HTTP status/retry eligibility when actually exposed, never a provider config,
key, endpoint, prompt, response, source or exception text. Validation rejection
before transport is not a failed provider attempt. Observer persistence failure
must not retry, cancel, replace or fail a model request. Observer Exceptions and
AssertionErrors are isolated; fatal VM/runtime Errors are not swallowed. Android
executes the ordered observer and transport loop on IO, with cancellation terminal
writes performed inline, without an asynchronous queue. Cancellation and partial
output retain the existing no-retry behavior.

Android stores bounded local attempt metadata through the existing native AI
workspace; it does not modify token accounting, task checkpoints, backup/sync
formats or authorization. Every gateway invocation gets its own opaque local
trace ID so a resumed request with the same stable request ID is not collapsed
with a prior execution. Terminal state replaces its matching start idempotently;
a process interrupted after start remains unfinished, never inferred successful
or failed. Health totals describe retained observations only, not historical
coverage or model billing. Failed/cancelled/unfinished token usage remains unknown
when the provider did not report it. Unknown root/row fields, versions or statuses
are unreadable and retained unchanged; later writes cannot drop future data.
The existing reported/estimated/mixed usage
projection and its failure/retry/pricing gaps continue to be shown separately.

## Native AI outline projection (C1, 2026-11-30)

The reader contents entry opens the existing book-material workspace in outline
mode. `ReadingOutlineProjector` is a pure projection of the same safe Wiki
materials, not a generator or a new stored artifact kind. It reuses
`BookWikiProjector.visible`, including exact chapter/character boundaries. Chapter
headings and known Wiki concept leaves retain their original IDs and sources;
unknown kinds stay stored and are not interpreted. Local search, opening this
mode and returning from a source never register an AI request.

Generation uses the existing Wiki scope selector, explicit confirmation,
`NativeBookGenerationService`, task scheduler, checkpoint and Evidence validation.
Viewing all results still requires the existing per-book ephemeral view grant.
Source clicks use `NativeBookSourceResolver` and the existing QueryBack route.
The workspace owns outline mode, local query and scroll state across temporary
source visits. The consumed entry request is saveable so Activity recreation
does not replay an earlier outline command over a later material-mode choice.
The list is not composed against an empty loading projection, which preserves
the retained viewport while a fresh safe projection loads; no permission or full-book view grant is persisted by outline navigation.

## Native mystery decision extension (December 3, 2026)

`MysteryReaderDecision` is a reader judgment, not an Artifact status or a model inference. It carries a versioned portable payload with a known resolution ID and exact progress/cursor boundary; the read-only `MysteryThreadProjector` must gate this state independently from the earlier mystery source. Revealing an event never implicitly resolves a mystery. Unknown metadata stays opaque.

`NativeReadingActions.setMysteryResolution` reuses the authorized mutation boundary, checks the displayed material against the actual saved cursor and exact Evidence, and writes the v22 Artifact payload plus journal atomically. Resolve/reopen require explicit confirmation. Undo keeps the existing conflict/hash/30-day checks and updates the restored Artifact timestamp monotonically so portable sync cannot resurrect the abandoned decision. It never restores other devices' action journals or moves reading progress. No database migration or parallel model pipeline is introduced.

ATLAS optional response-local IDs and mystery references are validated both at parse and action boundaries. A reference must identify a mystery in that same response and story scope; persisted links use stable artifact IDs. Legacy output without these fields remains valid. That original increment covered response-local links; the following extension adds explicit references to previously persisted mysteries.


### Explicit stable mystery references — December 3 extension

ATLAS clue/event output may add `existingMysteryRefs: [{"version": 1, "id": "original-artifact-id"}]`. These are separate from response-local IDs. Unknown versions/fields, duplicate targets and combined reference counts above12 are rejected; an arbitrary string or matching title is never a link or permission grant. Other task kinds cannot use these fields.

`NativeGenerationMysteryCatalog` is the reusable read-only adapter for this boundary. It captures at most12 entries/3200 characters from the intersection of the current confirmed task chapters, the reader's actual saved/captured boundary, and the same work/arc. Candidates must be known active v22 artifacts without tombstones, and their exact source/Evidence must still resolve. The catalog is supplied as ordinary bounded context through `AiContextAssembler`; gateway preflight recaptures it and rejects stale context. Whole-book generation permission does not widen this catalog to unread mysteries in this increment.

Parsing validates the versioned IDs against that frozen catalog through shared `StableMysteryReferences`. `NativeReadingActions.applyGenerated` revalidates the original running task/revision/source and recaptures the catalog inside the existing transaction before writes. Changed, foreign-book, out-of-scope or unknown targets fail closed without checkpoint advancement. Persistent `mysteryIds` contain original artifact IDs, so existing projection/ZIP/delta/undo formats remain applicable; the referenced mystery is not rewritten. No database version, task payload version, provider path, automatic semantic merge or reader-triggered request is added. Legacy task grants keep READ_BOUNDARY semantics; unknown payloads and paused tasks remain inert.

The [stable-reference acceptance](../../android/validation/2026-12-03/mystery-stable-reference/acceptance.md) separates core/native contract tests, four-language UI checks and complete-suite results. The new cross-chapter integration test uses an injected executor plus actual validator/assembler/actions and does not by itself prove real HTTP transport or provider quality. Unread target linking and full novel-quality acceptance remain open.


## Native explicit preference adoption — December3 extension

Implemented and covered by [the frozen explicit-use acceptance](../../android/validation/2026-12-03/preference-adoption/acceptance.md): core401, each flavor JVM303 passed/1 skipped; API31 FullOcr and API34 Standard each98 focused,7 actual UI,10 reader passed/1 skipped, and the complete625-case default suite553 passed/72 conditional skips/zero failures. These are bounded results, not C5/M6 completion. This extension reuses
ReaderPreferenceContext, NativeReadingActions and the sole AiRequestGateway.
NativeAiStore holds a device-local, default-off reading-preference gate. Transport,
backup or restoring a confirmed register cannot enable that gate. This is explicit
preference use, not behavioral collection; there is no new observation writer.

The native settings surface offers explanationDepth choices with a separate approval,
reset, rejection and30-day conflict-safe undo through the existing global action
boundary. The displayed expectation includes both state and retained reset fences;
an intervening sync/reset makes a stale approval fail. Read projections are validated
under the shared library gate and never interpret old plain/opaque values as prompts.

AiContextAssembler accepts a typed ReaderPreferenceContext supplier independent of
request/UI fields. Only explicitly authorized registered reading.chat/reading.explain
without generation authorization consult it. The supplier is re-read for every
transport attempt. Only confirmed supported winning registers contribute fixed
presentation hints; candidates, rejected/reset records, unknown values and
interruptionTolerance contribute none. Source/history filtering, roles, explicit
send requirements, generation authorization and spoiler scopes are unchanged.

PreparedAiRequest and AiTransportAttempt expose the exact sorted adoptedPreferenceKeys
that contributed to that prepared prompt. The existing private attempt journal stores
only those keys, not their values, source witnesses, user text or prompts. Old version1
rows without the optional field remain readable as empty; invalid arrays and a changed
key list within the same attempt are rejected. Diagnostic failures cannot authorize,
reroute, retry or stop an otherwise valid request.


## M7 custom Skills: configured core and iOS local increment (2026-12-03)

This section records the current shared-workspace source boundary, not final test
results or M7 acceptance. It extends `ReadingSkillRegistry`, `SkillCodec`,
`SkillImportPreview`, `InkflowCoreApi` and the existing request gateway; iOS does
not introduce another decoder, registry, prompt assembler or provider pipeline.

### Immutable configured facade and exact gateway guard

`InkflowCoreApi.withStoredReadingSkills(storedDefinitions)` validates storage
through `SkillCodec.decodeStored` and returns a new facade with its own registry
and `AiContextAssembler`. The original facade remains unchanged. Catalog lookup,
preview, merge, export and request preparation use that configured registry.
`previewReadingSkills` uses the shared bounded codec and conflict preview;
`mergeReadingSkills(preview, overwrite)` returns portable custom definitions for
platform confirmation/storage without mutating the facade or writing files.
`exportReadingSkill` uses the same JSON/Markdown codec. Import is limited to
64 KiB UTF-8 and 16,000 instruction characters per skill; stored definitions have
a separate 2 MiB limit. Invalid, unsupported or future storage is rejected.

`prepareReadingRequest` captures the exact `ReadingSkill` definition alongside
the immutable request. `InkflowCoreApi.execute` requires the gateway assembler's
registry entry to equal that complete definition, including its schema version
and metadata, before entering `AiRequestGateway.execute`. Matching only the ID
is insufficient: a missing or changed definition fails before transport rather
than silently substituting `reading.general` or different instructions. This is
a guard on facade-prepared execution, not a new rule for every direct gateway
caller. A platform gateway can use `requestAssembler()` from the configured
facade to retain the same registry during reassembly; provider routing,
preflight, observers, authorization, retries and usage stay with the gateway.

### iOS preview, confirmation, copies, export and local store

The SharedCore reader's context panel owns `NativeSkillStore`; its
`SharedCoreBridge` retains an immutable configured core. The custom Skills sheet
accepts pasted JSON or constrained Markdown text, shows title/ID/summary/full
instructions and conflict notice, and requires explicit confirmation. Preview,
cancel, opening the sheet and selecting a method have no storage or model side
effects. Editing the pasted input invalidates its preview; cancellation,
replacement or a failed preview cannot leave an older confirmation active.

Confirmation re-reads current disk definitions, revalidates the captured input
against that registry and calls the shared merge with `overwrite = false`.
Built-in IDs become custom copies; conflicting custom IDs receive unique copy
IDs. Existing methods are never replaced by this UI. Only portable custom
method definitions/metadata are atomically written to Application Support at
`NativeReadingSkills/skills.json`, in a directory excluded from device backups.
The store publishes the new configured bridge only after the write succeeds,
so subsequent explicit local Prepare uses the saved definitions. Malformed,
future, oversized or invalid UTF-8 storage is preserved with an error; a failed
reload/confirmation retains the previously working in-memory registry.

Custom methods can be exported as shared-codec JSON or Markdown into selectable
text and the system share sheet. Exports contain method data only, not provider
configuration/credentials, conversations, book text, task grants or reading
state. Built-in display names use the four interface languages without changing
IDs or user-authored names/instructions. Source-only builds expose no substitute
Skill implementation and cannot import or prepare requests.

### Limits of this increment

The subsequent December 3 file-input increment adds explicit system Files selection
of UTF-8 JSON/Markdown/text up to 64 KiB, including BOM bytes. Coordinated reads
run off the main actor, preserve the source and only fill the editor; existing
shared-codec preview and explicit confirmation remain separate. Cancellation or
dismissal suppresses stale results. See the [scoped file-input validation](../../ios-native/validation/2026-12-03/skill-files/acceptance.md)
for source/binary provenance, retained failures, actual system font checks and limits.

The iOS increment has no WiFi Skill import, existing-method editing
or overwrite UI, persisted global defaults or per-book bindings, Skill ZIP backup
or WebDAV synchronization, or provider configuration/sending. The picker is
transient and starts at `reading.general`; persisting definitions does not
persist a selection or binding. Shared APIs and Android synchronization features
do not establish those iOS capabilities. Skill metadata grants no tools,
provider choice, mutation authority, generation scope or unread access. Explicit
Prepare remains local and uses the existing captured reading/UTF-16/spoiler
checks; ordinary reading, preview, confirmation and export never send a request.


## Chapter self-test output gate — December 3 prerequisite

`ChapterSelfTestContract.parse` is a pure, bounded model-output gate over a trusted
frozen `ChapterSelfTestSource`. It reuses `ReadingEvidenceResolver`; validates
three choice questions, purpose coverage, 3–5 answers plus one unsure exit,
source identity and exact read-safe chunk boundaries; and rejects the entire
output on malformed, future or unverifiable data. The [contract](chapter-self-test-contract.md)
defines v1 and the explicitly missing v22 adapter.

This does not register a native coach request or enable the coach Agent. No
transport, automatic reading trigger, task executor, mutation writer or grading
UI is added. Future integration must extend the existing workload/context,
single scheduler, per-attempt source preflight, authorized transaction/undo and
spoiler-safe projection. A parser result conveys no write or unread authority.
The [validation record](../../android/validation/2026-12-03/chapter-self-test/acceptance.md)
separates 20 targeted / 437 complete JVM tests, both Android JVM suites and native
Kotlin compilation from still-unverified platform integration/model quality.

## Unified Reading Agent & Local Markdown Memory (2026-12-03)

Interactive reading now consolidates chat, selection explanation, chapter summary,
character/outline mapping, note synthesis, chapter self-test, and Reading Skills into
one `reading.agent` workload executed through `ReadingAgentLoop` (`:core`) and
`NativeAiGateway.executeAgentTurn`:

- **Multi-step native tool calling**: `NativeAiClient` implements `AgentTurnTransport`
  for OpenAI-compatible `delta.tool_calls` and Anthropic `tool_use`/`input_json_delta`
  SSE streams, with a single automatic fallback when an endpoint rejects `tools`.
  `AgentBridgeContract` and `ReadingAgentToolCatalog.toMcpToolsListJson` reserve
  MCP-compatible schemas for future external Codex/Claude/MCP bridge adapters.
- **Sandboxed local tools**: `NativeReadingToolExecutor` exposes 9 registered tools.
  Read tools (`get_reading_context`, `read_chapter_slice`, `search_book`, `read_memory`,
  `search_notes`) strictly enforce the captured reading boundary unless an explicit
  per-book `BookViewAuthorization` is active. Write-capable tools (`propose_memory_update`,
  `propose_note_save`, `generate_chapter_quiz`, `propose_batch_organization`) only emit
  interactive confirmation cards and never mutate storage silently.
- **Hierarchical local Markdown memory**: `NativeLocalMemoryStore` stores per-book
  Markdown sections (`overview`, `characters`, `concepts`, `questions`, `reflections`)
  in existing SQLite v22 `tb_reading_memory_documents` via `NativeReadingActions.saveMemoryDocument`
  (transactional, 30-day conflict-safe undo, WebDAV `ReadingAgentDelta` & ZIP compatible),
  aggregates legacy Wiki/Story Atlas/user notes read-only, and persists global reader
  memory atomically to `filesDir/reading_memory/global_memory.md` (<= 32 KiB UTF-8).
  Conversations inject only a compact `<local_memory_index>` (<= 900 chars) and fetch
  full bodies on demand via `read_memory`. Ordinary reading and opening the Book Memory
  view remain zero-model-call.
