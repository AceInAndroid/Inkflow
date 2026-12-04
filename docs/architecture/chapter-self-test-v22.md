# Bounded ChapterSelfTest v22 adapter

December 3, 2026. This is a pure Android storage adapter for the shared
`ChapterSelfTestContract`, plus targeted JVM tests. It is one M5 building block,
not coach completion or authorization to enable a production coach. The adapter
has no provider, scheduler, SQL, page, grading, mastery or synchronization API.
It changes no existing source, table or dependency. Other integration work in the
shared workspace is outside this document's validation claim.

The required native AI contract, AI system map, AI architecture, feature map and
root DESIGN were consulted, together with
[`chapter-self-test-contract.md`](chapter-self-test-contract.md). Candidate
validation remains exclusively in the existing core contract; storage does not
introduce another candidate validator or Evidence resolver.

## API and authority

`android/app/src/main/kotlin/com/aceinandroid/inkflow/ai/NativeChapterSelfTestCodec.kt`
contains an internal, side-effect-free object:

```kotlin
encode(
    quiz: ChapterSelfTest,
    source: ChapterSelfTestSource,
    answersByOptionId: Map<String, List<String>> = emptyMap(),
    updatedAt: Long = 0,
): Row

decode(row: Row, recapturedSource: ChapterSelfTestSource?): Decoded
```

`Row` carries `id`, `bookId`, `chapterHref`, nullable `chapterTitle`, nullable raw
`questions`/`answers` JSON strings, nullable `mastery`, Boolean `completed` and
`updatedAt`. These map to the existing v22 `tb_reading_quizzes` columns, with
`completed` represented as 0/1 by the eventual SQL adapter. Encoding creates
`id = "chapter-self-test:<bookId>:<attemptId>"`, initializes `completed = false`
and `mastery = null`, and uses the supplied timestamp. An attempt identifies one
bounded quiz; a later attempt must have a new attempt ID. This adapter does not
replace old attempts or acquire a database lock.

`Decoded` is either:

- `Verified(raw, quiz, answersByOptionId)`: core-validated content and mapped stable
  selections. The exact input `Row` remains available as `raw`.
- `Opaque(raw, classification)`: raw columns only; no typed candidate or mapped
  answers. Classifications are `LEGACY`, `FUTURE`, `MALFORMED`,
  `SOURCE_UNAVAILABLE` and `INVALID`.

The caller must supply a genuinely recaptured source from the actual book,
chapter, bounded chunk and current safe reader/task boundary. The codec cannot
recapture the document, prove user authorization or detect revoked task grants.
Before a write, the existing authorized mutation/action boundary must recapture
and validate the source again inside its transaction. A successful decode is
neither write authority nor proof of model provenance, answer quality or mastery.
No chunk is represented as coverage of the full chapter.

## Exact legacy-compatible storage shape

`questions` remains a JSON **array of question maps**, never a root envelope.
Every encoded map has these fields:

| Field | JSON type and meaning |
| --- | --- |
| `id` | Core stable question ID |
| `question` | Core question text |
| `options` | Array of exact option **text strings** in display order |
| `correct` | Array of exact correct option **text strings** in core key order |
| `multiple` | Boolean mirror of `kind == "multiple_choice"` |
| `sourceProgress` | Number, exactly resolved Evidence progress |
| `visibleFromProgress` | Number, exactly the same conservative source boundary |
| `sourceChapterRef` | Exact trusted chapter href |
| `inkflow.chapterSelfTest` | Additive namespaced metadata object, explicitly version 1 |

Progress values are numeric JSON values, never metadata strings. This adapter
does not infer visibility from `completed`, `mastery`, a chapter name or the
legacy `authorizedChapterProcessing` flag. It does not add that flag; source and
write authorization must come from the native authority boundary.

The metadata object's complete v1 field set is:

```text
version: 1
kind: "chapter_self_test"
bookId: integer
attemptId: string
chapterHref: string
chapterContentHash: string
chunkId: string
chapterIndex: integer
chapterTitle: string
chunkContentHash: string
chunkStartOffset: integer
chunkEndOffset: integer
pipelineVersion: string
localId: string                    // core question local ID
questionKind: string               // single_choice / multiple_choice
purpose: string                    // recall / structure / reflection
options: [{id: string, localId: string, kind: string}]
evidence: {
  chapterHref: string, chapterTitle: string, exactText: string,
  startOffset: integer, endOffset: integer, sourceProgress: number,
  chunkId: string, contentHash: string, chapterIndex: integer
}
```

Each metadata option corresponds positionally to the legacy option text at the
same index; its `id` is the complete stable option ID. `kind` retains
`answer`/`unsure` semantics independently of the translated label. Offsets are
original UTF-16 offsets. Only resolved exact Evidence text is stored, not the
whole chapter/chunk or the original model response. The hashes are the existing
core fingerprints for identity/invalidation, not cryptographic attestations or
Evidence by themselves.

`answers` remains a JSON object from complete stable question ID to an array of
exact option **text strings**. New native UI selections use stable option IDs.
Encode maps IDs to text; decode maps text back to IDs. Neither direction trims,
coerces, guesses by index, sorts, drops, grades or repairs a selection. Unknown
question/option references, duplicate selections, more than one single-choice
selection and unsure mixed with another option reject the entire known-v1
record. A standalone unsure selection is allowed. Omitted question keys and
explicit empty arrays both remain unanswered; their distinction is preserved.

Existing Dart `ChapterQuiz.fromDb/toDb` reads/writes a list of maps and text-valued
answers; its choice UI uses `question['id']`, `options`, `multiple`, `correct` and
`selected.contains(optionText)`. The additive object leaves that shape intact.
An old UI can still create mixed unsure selections for multiple choice; a later
native reload conservatively returns opaque rather than repairing those answers.
Unknown fields within the explicitly owned v1 question/metadata schema fail
closed; an intentional schema extension needs a reviewed version change.

## Validation and reload

Encode accepts only the existing core candidate type. It reconstructs the
canonical core wire schema, invokes `ChapterSelfTestContract.parse` against the
supplied source, and compares the candidate's wire fields, stable identities and
resolved Evidence to the reparsed result. It then writes legacy mirrors plus
metadata, maps answers, and requires a complete successful decode before
returning the row. No unvalidated JSON/provider output is an encode input.

Decode first applies the bounded strict storage JSON grammar. With complete v1
metadata and a recaptured source, it reconstructs the exact canonical core wire:
root schema/kind/book/attempt/chapter/hash/chunk identity, local question IDs,
kinds/purposes/text, local option IDs/kinds/text, local correct IDs and exact
Evidence quote. It invokes the same core parser; three-question/purpose rules,
normalized duplicate detection, answer keys, source boundaries and quote
resolution all belong to that parser. It then checks:

- Row identity, book, chapter href and title against the reparsed source.
- Exact legacy question/option/correct text, IDs and Boolean kind mirror, so a
  core parser's text normalization cannot silently repair a stored mirror.
- Numeric source/visibility progress and chapter reference against Evidence.
- The complete metadata maps against maps regenerated from the core result and
  recaptured source, including all repeated identities, option stable/local IDs,
  Evidence fields, source chapter/index/title/hash and chunk range/hash/pipeline.
- Exact text-to-stable-ID answer mappings and selection constraints.

The canonical wire preserves core semantics and resolved source slices; it does
not preserve the original model output's JSON formatting, quote wrappers or
pre-resolution spelling. Some core candidates may conservatively fail storage
if reparsing their exact resolved quote exceeds the core's 600-character quote
limit or changes the resolved slice. They are rejected without returning a row.
Encode can compare only identities/Evidence exposed by the core candidate;
source provenance and pipeline freshness beyond those fields remain the source
resolver's responsibility. On reload the separately persisted pipeline/range
metadata is checked exactly.

Valid JSON question arrays without the namespace are `LEGACY`; old records are
never upgraded from completion/mastery. Any recognized integer version greater
than 1 is `FUTURE`, including mixed known/future arrays. Missing/mixed/noninteger
v1 discriminators or malformed column shapes are `MALFORMED`. A minimally
recognized complete v1 discriminator set without a supplied source is
`SOURCE_UNAVAILABLE`. Other known-v1 semantic/source/mirror/mapping failures are
`INVALID`. No opaque outcome normalizes or overwrites its original nullable raw
strings; malformed or excessive raw data remains available for preservation.
No write-back/migration of opaque records is implemented.

## Bounds

The private storage grammar exists because core's narrow JSON reader is internal
and accepts integer-only model fields. It parses storage structure and numbers,
not candidate semantics. It uses no Android `org.json` methods and therefore
runs in the existing plain JVM/JUnit setup without a dependency or Android mock.

- `questions`: at most 65,536 UTF-8 bytes and 65,536 UTF-16 code units.
- `answers`: at most 16,384 UTF-8 bytes and 16,384 UTF-16 code units.
- Per column: at most 2,048 JSON values and nesting depth 10 (root depth zero).
- Strict complete JSON only: duplicate object keys, trailing content/commas,
  comments, single quotes, invalid escapes/control characters, unpaired
  surrogates, leading-zero numbers, overflowing integers and nonfinite numbers
  are rejected. There is no JSON repair.
- Core reparse independently retains its existing 32 KiB output limit, three
  questions, 3–5 answer options plus one unsure option per question, exact
  source/Evidence checks and text limits. The chunk limit remains 6,000 chars.

Oversized inputs are classified opaque before recursive parsing. Limits also
apply to encode through its final decode; an excessive output cannot be returned
as a newly verified row. No truncation is performed.

## Synthetic fixture and bounded evidence

`android/app/src/test/resources/chapter-self-test-v22.json` is a synthetic v22 row
whose `questions` and `answers` are JSON **strings**, with numeric progress inside
those strings. It includes one multiple-choice question and a standalone unsure
selection. Source text is:

```text
Read evidence supports careful reasoning. Another claim needs a clear example.
```

The fixture uses book 7, attempt `attempt-1`, chapter `chapter/one`, chapter index
2, title `One`, the default `ReadingChunker` pipeline and a fully read 78-UTF-16
chunk at book progress 0.4. It contains no real book, user or provider data. Its
serialized question/answer columns are checked exactly against codec encoding.
It is shared for the leader's separate actual Dart model/UI-compatible test.

Fresh validation for this adapter on December 3, 2026:

```text
./gradlew :app:testStandardDebugUnitTest \
  --tests com.aceinandroid.inkflow.NativeChapterSelfTestCodecTest \
  --max-workers=1 -Dorg.gradle.jvmargs=-Xmx1536m
BUILD SUCCESSFUL; 13 tests; 0 failures; 0 errors; 0 skips
```

XML evidence is in
`android/app/build/test-results/testStandardDebugUnitTest/TEST-com.aceinandroid.inkflow.NativeChapterSelfTestCodecTest.xml`
(timestamp `2026-12-03T02:08:37.798Z`). An isolated Kotlin 2.2.20/JUnit 4.13.2
run against the freshly compiled core JVM artifact also passed all 13 tests.
An earlier Gradle attempt stopped on a concurrent incomplete service reference;
the later successful targeted task supersedes that compile failure.

The tests cover exact core/Evidence roundtrip, fixture serialization, empty
answers, legacy/future/malformed/source-unavailable classifications, tampered
metadata/mirrors, changed identities/hash/chunks/cursor, strict correct keys and
answer mappings, Unicode/UTF-16 Evidence, numeric/byte/depth/node bounds and raw
preservation. They prove JVM adapter behavior, not Flutter runtime compatibility,
production writes/undo, scheduler correctness, device UI, model quality, complete
chapter coverage or full M5 delivery. Actual Dart roundtrip, instrumentation,
full suites/builds and integration acceptance belong to the leader's separate
work; this adapter task does not claim or run them. Existing local backup scope
is unchanged; no new incremental sync format is defined.
