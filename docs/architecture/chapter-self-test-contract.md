# Bounded chapter self-test output contract

December 3, 2026. This is an M5 prerequisite: a shared-core parsing and Evidence
validation extension, with 20 targeted JVM contracts and all 437 shared-core JVM tests passing.
It does not deliver the reading coach. The coach remains disabled; no workload,
shared enum, provider, prompt, scheduler executor, storage writer, grading flow,
reading-event trigger or platform UI is added.

## Existing boundaries and the missing extension

The native AI contract, AI system map, AI architecture, feature map, root DESIGN
and `docs/todo/ai-active-reading-coach.md` require explicit user initiation, bounded
chapter input, three short choice questions with 3–5 answers plus an unsure exit,
recall/structure/reflection coverage, exact source Evidence
and authorized undoable writes. Existing `ReadingChunker`, `readingContentHash`
and `ReadingEvidenceResolver` already provide chunk identity, invalidation and
source matching. `NativeBookGenerationService.parse` is Android-only and accepts
Wiki/Atlas material schemas, not self-test questions. `SkillCodec` is a bounded
Skill interchange codec; its JSON reader is file-private and its schema does not
accept quiz objects. Neither is a compatible self-test output decoder.

`ChapterSelfTestContract.parse(output, source)` supplies that missing pure gate.
Its narrow internal `ChapterSelfTestJson` follows the strict Skill reader's
conventions without changing Skill interchange/storage or introducing dependencies.
It accepts complete JSON only, rejecting fences, prose, duplicate keys, trailing
content, invalid Unicode, excessive nesting (>8), excessive value count (>256),
and output over 32 KiB UTF-8. Failure throws `IllegalArgumentException`; there is
no partial result, JSON repair, coercion, automatic retry or model call.

## Version 1 wire shape

All displayed fields below are required; unknown fields at any object level and
unknown versions/kinds fail closed. This is a generation envelope, not a v22 row.
The `questions` array contains **exactly three** objects of this form, with distinct
question IDs:

```json
{
  "schemaVersion": 1,
  "kind": "chapter_self_test",
  "bookId": 7,
  "attemptId": "attempt-1",
  "chapterHref": "chapter/one",
  "chapterContentHash": "<readingContentHash of complete chapter>",
  "chunkId": "<supplied ReadingChunk.id>",
  "questions": [
    {
      "id": "q1",
      "kind": "single_choice",
      "purpose": "recall",
      "question": "Which claim does the chapter support?",
      "options": [
        {"id": "a", "kind": "answer", "text": "A short supported choice"},
        {"id": "b", "kind": "answer", "text": "A short alternative"},
        {"id": "c", "kind": "answer", "text": "Another short alternative"},
        {"id": "u", "kind": "unsure", "text": "Not sure"}
      ],
      "correct": ["a"],
      "evidence": "A short quote present in the frozen source chunk."
    }
  ]
}
```

The example shows one question template; submitting it with only one question
fails. A valid envelope adds `q2` and `q3` with distinct question text and purposes
`structure` and `reflection`.

- Question kinds are `single_choice` and `multiple_choice`; option kinds are
  `answer` and `unsure`. Unsupported future/free-text kinds are not downgraded.
- Each question requires an explicit `purpose`: exactly one each of `recall`
  (content reproduction), `structure` (key claims or argument structure), and
  `reflection` (connections or critique) across the three questions. Unknown,
  missing, malformed or duplicate purposes fail closed; purpose does not depend
  on array order or question ID. This checks declared categories structurally,
  not whether the question actually fulfills that purpose.
- Each question has **3–5 `answer` options plus exactly one `unsure` exit**,
  for **4–6 options total**. The exit
  label can be localized; its structural kind supplies its meaning and it cannot
  appear in `correct`. No option is preselected and no user answer is generated.
- Question text is nonblank and at most 240 UTF-16 code units; option text is
  nonblank and at most 120. Both are single-line. Quotes are at most 600 code
  units, may contain source whitespace, and must meet the existing resolver's
  minimum of four non-whitespace characters after normalization/wrapper removal.
- Question/option local IDs and the caller's attempt ID use
  `[A-Za-z0-9][A-Za-z0-9._-]{0,63}` without trimming/coercion. Question IDs are unique
  in the envelope; option IDs are unique within a question. Reusing `a` across
  questions is valid. Duplicate option labels after case, spacing and full-width
  ASCII normalization are rejected. Question text must also be distinct across
  the three questions under that same display normalization.
- `correct` is a nonempty unique list of existing answer option IDs; single choice
  requires exactly one. These are validated model-proposed answer references,
  not authoritative grading, proof of mastery or an evaluation of user answers.
- Returned question IDs are scoped by book, attempt, whole-chapter hash, chunk ID
  and question local ID; returned option IDs add their option local ID. Reordering
  does not change identity or break correct references. A regenerated attempt or
  changed source gets new identities. Callers must allocate and retain attempt
  IDs; the parser does not guess identity from display text or array position.

## Frozen source and spoiler gate

`ChapterSelfTestSource` is trusted reader/task input and must never be constructed
from the model's source claims. It carries the book/attempt, complete chapter
text/hash, chapter index/title, one actual `ReadingChunker` result, captured
`ReadingContextSnapshot` and verified book progress at the **chunk end**. The
model envelope must echo book, attempt, href, chapter hash and chunk ID exactly.

The whole-chapter fingerprint must match the supplied text, including any suffix
outside this chunk. The chunk's original UTF-16 range, content and content hash
must agree with that chapter; the slice must be valid Unicode and no longer than
6000 code units. The exact chapter/read-offset boundary must be known. A source
chapter must precede the captured current chapter, or its **entire chunk** must
end at/before the captured read offset. A same-chapter read offset beyond the
chapter text is invalid. Finite chunk-end progress must be in [0, captured
readingProgress]; integer percentages never authorize additional text.

Consequently a safe quote cannot validate an input chunk that contains an unread
tail. Long chapters need a bounded, safe chunk selected through the existing
chunker; this gate does not merge chapter-wide quiz batches or read additional
text. A partial current-chapter chunk can be made from its verified read prefix,
with offsets still addressing the unchanged original chapter. An unread chapter
or unknown exact boundary fails even if another workflow has whole-book/view-all
authorization. This prerequisite defines no unread self-test authorization mode.

Each question's quote passes through the existing `ReadingEvidenceResolver` with
only that chunk, chapter text/title, chapter index and trusted progress. Exact and
deterministically normalized matches produce the original `exactText`, offsets,
chunk ID/hash and source progress. Fabrication, too-short/truncated quotations,
cross-chunk matches and mismatched chapter/source claims reject the entire quiz.
There are no model-supplied offsets, progress values, CFI or replacement quotes.
These fingerprints are existing deterministic invalidation identities, not
cryptographic authentication or substitutes for exact Evidence.

The parser can validate only supplied input. A platform/task adapter must verify
book identity, chunk provenance and actual current document/cursor against the
frozen source; recapture before accepting a delayed response and again within
the mutation transaction. If the source changes after parsing, discard/revalidate
the candidate. Merely keeping an old in-memory source cannot detect a later disk
edit or revoked task. Exact quotes prove source traceability, not the truth of
model explanations, answer keys or distractors; content-quality and topic-coverage
acceptance remain separate. Future projections must retain and recheck Evidence
and conservative visibility boundaries when the reader moves backward.

## Explicit Flutter/v22 adapter boundary

Inspected legacy sources are `lib/models/reading_coach.dart`,
`lib/dao/reading_coach.dart`, `lib/dao/database.dart`,
`lib/service/ai/reading_coach_policy.dart`,
`lib/service/ai/reading_practice_ai_service.dart` and
`lib/service/ai/reading_practice_projection.dart`.

Existing v22 `tb_reading_quizzes` has `id`, `book_id`, `chapter_href`,
`chapter_title`, JSON-text `questions`/`answers`, nullable `mastery`, `completed`
and `updated_at`. Flutter `ChapterQuiz.questions` is an unversioned list of maps;
`answers` maps question ID to selected **option text strings**. The legacy parser
accepts a fenced/unfenced array of three `{id, question, options: [string],
correct: [option text], multiple: boolean}` objects, with the Chinese unsure label.
The legacy generation service appends `sourceProgress: 1.0`,
`visibleFromProgress: 1.0`, `sourceChapterRef` and
`authorizedChapterProcessing: true`; it does not resolve exact quotes. Neither
that Boolean nor conservative progress metadata is exact source Evidence.

This new envelope cannot be inserted into `questions`, nor can stable option IDs
be inserted into legacy text-valued `answers`, without an explicit adapter and
compatibility decision. No storage codec, migration or adapter is implemented here.
A future adapter must preserve legacy records unchanged/opaque, distinguish the
new version, retain stable IDs plus exact resolved Evidence/source hashes and
visibility, and explicitly map/validate `kind` versus `multiple` and ID-based
versus text-based answer references. The adapter must also account for the new
explicit purpose categories, normalized question uniqueness and 3–5 answers plus
one exit; a legacy 3–5-total-options record does not establish this contract.
An old record lacking verifiable Evidence
must not be silently promoted to a newly validated result. The local table's
current full-backup coverage does not establish a new incremental sync format.

## Remaining M5 integration and validation

1. Register the native workload/output contract in the existing request gateway
   and context assembler with frozen source, explicit confirmation, provider
   identity, budgets and task/session/attempt correlation. The old Flutter
   workload name alone does not register a native request. Do not add a private
   provider client or use a generic chat request to evade registration.
2. Extend the existing scheduler/task lifecycle, paused restoration and
   authorization/source revalidation. At most one correction may use the same
   provider and same frozen safe input, then this exact parser again; failure
   retains previous attempts, answers and checkpoints. This parser performs zero
   retries and owns no transport state.
3. Implement the reviewed v22 adapter and authorized mutation/action transaction,
   conflict-safe 30-day undo, failure preservation and any separately approved
   sync/backup compatibility. Do not overwrite an old attempt during regeneration.
4. Add spoiler-safe domain projection and source navigation revalidation before
   UI. Submission, feedback/three-level mastery, answer revision/history,
   localization/E-INK zero-keyboard acceptance and manual retry remain unimplemented.
   Ordinary reading/opening/restoring must remain model-free; keep coach disabled
   until those gates have evidence.
5. Run `ChapterSelfTestContractTest` in the existing core commonTest suite, then
   applicable core/platform integration checks. Tests cover valid output, stable
   IDs, 3–5 answers plus one unsure exit, purpose coverage, normalized question/option
   uniqueness, unknown schemas/kinds/purposes, malformed/oversized JSON,
   answer references, exact/normalized Evidence, cross-chunk/unread sources,
   changed chapter fingerprints, corrupt chunks and UTF-16 boundaries. The leader ran the 20 targeted JVM contracts and all 437 shared-core JVM tests;
   all passed without skips. Both Android flavors report 303 passing JVM tests and
   one existing skip each; iOS arm64 device/simulator Kotlin compilation also passed.
   APK/device and Swift integration, real model quality, authorized
   writes and coach UI remain unimplemented and unverified. See the
   [scoped validation record](../../android/validation/2026-12-03/chapter-self-test/acceptance.md).
