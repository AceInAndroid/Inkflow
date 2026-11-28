# Opt-in native real-book reading stability acceptance

This harness is device work scheduled by the parent after its final build. It is
not run by ordinary CI, cron or automation. Do not run alongside model, QueryBack,
menu, narration or auto-reading tests on the same device: the host deliberately
force-stops the target package between stages. No device execution is implied by
compilation or the host self-tests below.

## Inputs and build

The parent provisions **only** the authorized EPUB at the target application's
private `cache/validation-book.epub`. The harness never reads `local-ai-validation.json`,
real provider settings or real credentials. It imports the book with `BookStore.import`
into its own persistent fixture. It retains the original input for the parent's
cleanup. It does not require a source path or key in instrumentation arguments.

Use API 31 or later (the exit-history probe needs API 30). Install the parent's
final matching standard app APK and the newly built test APK:

```sh
cd android
./gradlew :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest
adb -s DEVICE install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
adb -s DEVICE install -r app/build/outputs/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk
```

The added androidTest manifest preserves `androidx.test.runner.AndroidJUnitRunner`
and adds `com.aceinandroid.inkflow.NativeReaderStabilityRunner`. Only the host script
selects the latter. This runner isolates the Application before startup recovery,
then replaces the initial detached MainActivity composition with the real
`ReaderScreen`. It fails if the original content was already attached. The reader
receives `LocalContext provides fixture` **and** `LocalActivity provides actualActivity`.
The test never substitutes another reader renderer or a fake paging implementation.
Application bootstrap files, no-backup files, databases and preferences are scoped
as well, so application services do not inherit the user's sync/model configuration.
Fixture sync defaults are verified disabled; the harness never cancels global jobs
or starts narration/sync services.

## Host validation and short device smoke

From the repository root, run the host gate's focused regression tests without a device:

```sh
python3 android/tools/run_reader_stability.py --self-test
```

After the parent reserves a device, a short **real UI smoke** is:

```sh
python3 android/tools/run_reader_stability.py \
  --serial DEVICE --duration 30 --stages 2 \
  --background-every 3 --turn-interval-ms 500 \
  --output /tmp/inkflow-reader-stability-smoke
```

A successful short run reports `status=smoke_passed_below_2h` and
`meetsTwoHourGate=false`. It proves the apparatus, not the final two-hour requirement.
A stage may exceed the requested short duration to prove both chapter directions
and a background/restore. Missing source pages, timeouts and source/CFI mismatches
fail. The host has an independent bounded stage deadline.

## Formal continuous-reading run

After smoke succeeds and the final build is installed, schedule this explicitly:

```sh
python3 android/tools/run_reader_stability.py \
  --serial DEVICE --duration 7200 --stages 2 \
  --background-every 60 --turn-interval-ms 1000 \
  --max-pss-mib 1024 \
  --output /tmp/inkflow-reader-stability-2h
```

The default is two stages each requiring at least 3,600 seconds of **verified
active reading**, with a real host `am force-stop`, confirmed process absence,
and a fresh instrumentation runner between them. `--stages` may be 2–16;
`--duration` is cumulative verified active seconds. The installed app and test APK
SHA-256 values are checked before every stage and recorded, so an intervening
installation cannot silently join evidence from different builds.

Before timing a stage, the harness sends one real non-paging TAB, requires the
actual decor to be in keyboard mode and focused, and verifies the unchanged exact
page/CFI and zero requests. This setup key has a separate diagnostic record and
earns no active reading time. It is never a retry of a paging input. Each reading
action then injects actual PAGE_DOWN/PAGE_UP down/up events through
Instrumentation into MainActivity. The test observes native paged source semantics,
page number, chapter identity and the persisted CFI; it resolves the CFI back to
an exact original UTF-16 character offset and checks that the displayed Text is
an exact source slice containing that character. It never uses EditableText's
whole-chapter content as visible-page evidence. After a key, the persisted anchor
must equal the new visible page start. Both forward and backward chapter crossings
are mandatory in every stage.

The diagnostic revision additionally records the first/latest hardware key's
real Window callback and reader-handler invocation/Boolean result, without
reinjecting an event or overriding the returned consumption. Page waits retain
at most eight recent numeric observations, at most four visible semantic
candidates each, and fixed mismatch reasons. Raw chapter titles, body text,
CFIs, file paths and credentials never enter these reports. Expected chapter
matching still removes the entire known title before parsing the page suffix;
the last-comma suffix is used only to describe unrelated candidates. The
30-second timeout,150ms stability requirement and every existing source/position
acceptance condition remain unchanged. A killed/hung process can leave only the
last flushed report; diagnostics do not turn absent evidence into a pass.

The initial isolated anchor is near the end of a chapter with at least 1,000 real
characters and an adjacent chapter with at least 200. The test traverses the
following contiguous text region and reverses at its ends. A blank or image-only
spine item ends that region because it cannot prove a character position. The
safe stage report states `sourceRegionChapters` and `distinctChapters`; this is an
endurance traversal, not a claim to traverse every chapter of the book.

The loop paces real keys by repeatedly validating the still-visible source. It
credits an interval only after a successful, source-verified page turn, and only
if the interval is at most five seconds. Long stalls, startup, background time,
process downtime and host polling do not count. Polling sleeps alone earn no
reading time. The host checks the measured sum rather than wall time or requested
duration; insufficient measured time cannot pass the two-hour gate.

Periodically the test sends HOME, verifies the Activity actually loses focus and
leaves RESUMED, then resumes the existing Activity. It requires the **same original
CFI, chapter and exact character offset** after each resume. This is background
lifecycle coverage only. Process-recovery evidence comes separately from host
force-stop and the next stage: its PID/start-ticks pair must differ, and its
restored anchor digest must match the previous private checkpoint. Activity
recreation is not used as process-death evidence.

## Evidence and cleanup

Each stage configures a calibrated loopback canary only in its isolated fixture
and isolated Application bootstrap. A random disposable value serves as its dummy
key. The listener counts connections without reading or logging headers or bodies;
its one calibration connection is excluded. Any subsequent connection or change
to fixture/bootstrap AI accounting fails ordinary-reading acceptance. No live
model is called to test the canary. This proves zero transport to the configured
fixture providers; it does not instrument arbitrary third-party network stacks.

Private target-cache outputs retained for the parent:

- `reader-stability-<UUID>-stage-<N>.json`: source-verified turn counts, chapter
  crossings, active duration, uptime/elapsed clocks, PSS KiB, native heap bytes,
  background restores, process identity, opaque anchor digests and request counts.
  Memory samples are saved about every 30 active seconds and at exit, also on failure.
- `reader-stability-<UUID>-exits.json`: Android historical exit reason codes,
  timestamps and stage PIDs; no descriptions, traces or raw logcat. Java/native
  crashes and ANRs fail the host gate. A saturated, incomplete history also fails.
- `reader-stability-<UUID>-bootstraps.json`: ownership-only bootstrap cleanup ledger.

The host exports these safe stage/exit statistics and `result.json` to `--output`.
It does not export the EPUB, screenshots, raw CFI, private manifest, model output,
raw instrumentation output or raw logcat. `result.json` includes per-stage first
and last PSS/native-heap values, overall peaks and the explicit PSS budget.
The budget is a resource envelope, not a proof that every possible leak is absent.
The exit probe sees Android's recorded crash/ANR history for the actual stage PIDs;
it is not a replacement for a stack-trace investigation after failure.

`cache/reader-stability-fixture-<UUID>/manifest.json` privately binds book hash,
book identity, exact CFI/offset, selected source region and next-stage sequence.
Its BookStore and scoped preferences survive process stops. Preferences are
synchronously flushed before checkpointing. After copying safe evidence, the host
force-stops and removes only that UUID's fixture and bootstrap roots explicitly
listed in its ownership ledger, plus their scoped preference files. Original
`validation-book.epub`, `local-ai-validation.json`, reports and all user library
and preference files remain. A cleanup/probe failure is reported as a validation
gap/failure, never converted into final acceptance.

No two-hour device claim may be made until the formal host run returns
`meetsTwoHourGate=true` with all stages, process boundaries, source restores,
zero-request checks and crash/ANR evidence present. A device smoke must be reported
separately from host self-tests, compilation and a formal run.
