# Native fragment self-test and integrated AI verification

Date: December 4, 2026 (Asia/Shanghai). Source commit: `bcc921ac2d8a11d3a96220d45792879a5827c46e`.

## Scope and delivery limit

The fragment self-test executor extends the existing scheduler, registered gateway,
read-boundary grant, exact Evidence checks, v22 quiz storage and authorized undo
journal. It covers the first bounded fragment of one completed narrative chapter.
Exercise UI, answer-saving action and coach activation are not delivered by this
increment. No source, task or grant is treated as whole-chapter coverage.

The shared checkout acquired an integration commit during validation. That commit
also contains unified-agent, tool-streaming and Markdown-memory work. The final
checks below apply to that actual combined commit. The earlier isolated snapshot
covers only the self-test increment and is recorded separately, without implying
acceptance of the later combined commit. No commit was rewritten or split after
it appeared. Source hashes are in `source-manifest.json`.

## Final results

| Check | Result |
| --- | --- |
| Shared core JVM | 451 tests passed, zero failures/errors/skips |
| Android standard JVM | 318 passed, one assumption skip, zero failures/errors |
| Android fullOcr JVM | 318 passed, one assumption skip, zero failures/errors |
| AndroidTest Kotlin compilation | standard and fullOcr succeeded |
| Legacy Flutter codec/projection compatibility | 8 passed, zero failures |

Both Android JVM suites skip the existing WebDAV HTTPS interoperability case
because a disposable authenticated local HTTPS server was not provisioned. This
is excluded from passed counts. All three JVM Test tasks were actually executed
with up-to-date checks disabled, one worker, and production sources unchanged.
`integrated-build.log`, `integrated-tests-fresh.log`, `flutter-compatibility.log`
and `summary.json` retain commands/results and exact counts.

Commands, from `android/`:

```sh
./gradlew :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest :app:compileStandardDebugAndroidTestKotlin :app:compileFullOcrDebugAndroidTestKotlin --max-workers=2 --console=plain
./gradlew :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest --max-workers=1 --no-configuration-cache -I /tmp/inkflow-force-tests.gradle --console=plain
```

The temporary init script only sets `outputs.upToDateWhen { false }` for Gradle
`Test` tasks. It adds no dependency and changes no production or test source.
Flutter tests, from the repository root:

```sh
flutter test test/models/chapter_self_test_v22_compatibility_test.dart test/models/reading_coach_test.dart test/service/ai/reading_practice_projection_test.dart --reporter expanded
```

## Earlier failures retained

The first isolated snapshot mistakenly included unified-agent preference-test
expectations without that workload. Its sole core assertion failure was resolved
by staging only the self-test fixture change. No production behavior was changed.
The corrected isolated snapshot ran 442 core tests successfully; each Android
suite had one four-second timeout in the unchanged megabyte CSS preview case,
one WebDAV assumption skip, and no other failure. Those parallel-run failures
remain in `isolated-attempt1.log`, `isolated-attempt2.log` and the isolated section
of `summary.json`. The final integrated runs above passed the CSS case without
changing it or increasing its timeout. The timing sensitivity has not been
investigated here.

## Not covered

No API31/API34 instrumented execution, APK assembly, strict lint, private EPUB,
live-model request, physical-device operation or new long-reading session was
performed for this verification. Instrumented compilation does not establish
SQLite transaction, undo, checkpoint or UI behavior on a device. Whole-book
quality, listening, two-hour reading stability and M0–M7 delivery gates are not
established by this record. The earlier emulator attempt reported in the ongoing
implementation failed for disk space; no prior instrumented result is reused as
current acceptance.
