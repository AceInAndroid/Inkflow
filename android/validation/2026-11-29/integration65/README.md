# Final native reader and completion integration65

Date:2026-11-29. This records the frozen source/APK pair in `build.json`,
not a claim to complete M4, M5 or M7. APK hashes were compared with the installed
packages after each device suite. Source artifacts and credentials stay private.

## Broad build

From `android/`:

```sh
./gradlew :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest :app:assembleStandardDebug :app:assembleFullOcrDebug :app:assembleStandardDebugAndroidTest :app:assembleFullOcrDebugAndroidTest :app:lintStandardDebug :app:lintFullOcrDebug --console=plain
```

BUILD SUCCESSFUL in33s: core294, standard JVM300 and fullOcr JVM300; no
failures/errors/skips. Each strict lint report has136warnings and6hints, no
errors or missing translations. Four-language validation:897English base keys,
zero missing/extra/duplicate/format errors in Chinese/Japanese/Korean. Host
stability gate self-tests passed4/4. No lint or translation exemption was added.

## Device results

| Suite | Device / flavor | Passed | Skipped | Failed | Seconds |
| --- | --- | ---: | ---: | ---: | ---: |
| Full default352 | API31 emulator-5582 / standard |312|40|0|401.733|
| Full default352 | API34 emulator-5584 / fullOcr |316|36|0|435.228|
| Explicit completion UI9 | API31 / standard |9|0|0|46.609|
| Completion UI9 + preview2, plus disabled fragment4 | API34 / fullOcr |11|4|0|70.958|
| Explicit fragment renderer4 | API34 / fullOcr |4|0|0|8.401|

`api31-full.json` and `api34-full.json` retain every test status. Default skips
include opt-in service/real-book/endurance/preview/UI suites and actual platform
conditions, not passed capabilities. The combined API34 opt-in invocation omitted
`exerciseFragmentRenderer=true`; its four skips are retained in `api34-optin.json`.
The subsequent correctly enabled four-test run is independently recorded in
`api34-fragments.json`. Together the explicit invocations executed all9completion
UI and6fragment/original-preview cases, with zero failures.

The completion action14 and projection6 cases passed in both full-order suites.
They cover actual v22 transactions, authorization, conflict-safe30day undo,
future sync time, conservative visibility, strict unknown data preservation,
actual EPUB CFI, different receiving local book IDs, incremental tombstone
non-revival, native ZIP restoration, every card source, rewind and future statuses.
UI cases use synthetic TXT, not the user's EPUB; their canary positive controls
are separate from zero application requests. Exact completion reports are in
`../book-completion/`.

## Retained earlier failures and limitations

Integration55 API31's original3QueryBack failures remain in `../integration55/`.
A refreshed accessibility-node lookup fixed the fixture; all three now passed in
this matching full-order run. Build60 completion UI's8pass/1failure report remains
in `../book-completion/`; the final editor-focus/readback/summary assertions passed
in all9cases. These are corrected fixture failures, not deleted history.

The original2hour39 reading gate failed its native allocated-memory validity
requirement. Integration55 also had an unresolved first-hardware-turn smoke timeout;
two unchanged-pair smoke reruns passed without establishing its root cause.
Integration65 adds bounded numeric page/dispatch diagnostics; no timeout, retry,
position, memory or duration gate was weakened. Fresh endurance evidence must be
reported separately. Real TTS/Bluetooth/E-INK/foldable, physical WiFi, real WebDAV,
broad visual matrices and full-book completion remain independent gates.
