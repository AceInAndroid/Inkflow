# M7 external TXT delivery and reader protection — 2026-12-03

This increment registers Inkflow as a copy-import destination for local TXT files.
The system handoff and the existing picker share the serial LibraryStore import
boundary, including validation, deduplication, rollback and cancellation. URLs
acquire security scope when received and release it after consumption or removal.
Cancel removes the rest of that picker batch; independent later deliveries remain
queued. No external delivery automatically opens a reader or invokes a model.

The first real iPad run exposed a second-window regression: external delivery
opened a new Library window while the original reader remained in another scene.
The application now intentionally supports a single scene. The source plist,
three app configurations and project generator agree; the final built plist
records UIApplicationSupportsMultipleScenes=false. Tests require the original
reader controls to be hittable, not merely present in an accessibility tree.

## Fresh checks

- Foundation: **76 passed / 0 failed**, including **9 external queue/import tests**.
  `inkflow-dec3-external-txt-foundation-reviewed.log` is the final host run.
- Source-only app plus XCTest compilation/link passed after the final scene fix:
  `source-final-build.log`. This is not a SharedCore runtime test.
- Final external handoff attempt10: **iPhone 1/1, iPad 1/1 passed**, zero skips or
  failures. Xcode 26.4, iOS Simulator 26.4 (23E244), arm64. XCTest case execution
  was 103.450s on iPhone 17 and 93.103s on iPad A16; xcresult wall intervals are
  separately retained in `final-results.json`.
- Both runs used real Files Quick Look → Share → the registered app destination,
  imported 100 synthetic paragraphs, explicitly opened the book, pressed Next
  twice and compared actual page-3 text. A second file delivered while reading
  preserved the frontmost reader and exact text. Duplicate delivery returned
  Already in Library; explicit reopening and actual process termination/relaunch
  restored the same page. Each run records three real handoffs, synthetic text,
  screenshots and test-result summaries alongside this report.
- Six command-stub probes validate fixture ownership/cleanup and shell control
  flow only; these are not six extra UI cases.
- Frozen 28 production/unit files match `source-final.sha256`. Runner and generator
  hashes are in `final-runner.sha256`; regeneration leaves project.pbxproj unchanged.

## Reproduction and retained raw results

```
bash ios-native/scripts/validate_external_txt.sh \
  A67D8438-75A4-49D0-96EA-4A0D433C9489 \
  37385ADC-DA89-4B00-9E67-50285CFAD465
```

The supplied simulators must be booted, synthetic-only, English and have an
initialized Files local provider. The runner uses a unique disposable bundle and
unique display name, stages fixtures without overwriting existing documents and
removes only its claimed files on exit. It does not erase/uninstall existing apps.
The final raw directory is
`/var/folders/sx/688jp_316pdf2_crtd6lnvv80000gn/T/inkflow-external-txt.NE3vYQ`;
xcresults remain there. All final logs, result summaries and synthetic attachments
are retained here. Earlier intermediate derived directories were removed for disk
space; their logs/source snapshots and xcresults remain.

## Prior attempts, preserved without substituting old passes

1. MLVKqL: failed 152.862s, expected display name / More fallback mismatch.
2. TzAt84: failed 203.523s; Files Open With showed No Apps Available. This does not
   prove document-registration incompatibility; the final accepted route is Share.
3. IwVkZK: intentionally stopped (143) after cold handoff/page3 to rebuild the
   batch-cancellation fix; not a completed pass.
4. YVaMyc: failed 41.778s; restored Quick Look obscured the next file.
5. dW8bcG: failed 14.943s; guessed Close label differed from actual identifier.
6. 6fzkDf: failed 31.882s; unique app target outside initial horizontal Share row.
7. xhdZ1j: iPhone passed 90.402s, iPad failed 61.099s and exposed the scene bug.
8. uw8Tiz: intentionally stopped (143); generated built plist still enabled
   multiple scenes despite the source declaration. Project settings were corrected.
9. rG5ufk: iPad passed 92.753s; iPhone failed 31.761s after cell activation left
   Share open. Its exact cause is unproven. Final automation activates the observed
   activityImageView and both devices pass; the failed assertion was not removed.
10. NE3vYQ: final paired pass reported above, no automatic retry in the script.

## Scope and remaining work

Synthetic local TXT only, source-only test hosts, English system UI, two simulator
form factors. No private EPUB or private model credentials were used. This does
not validate iCloud/third-party providers, physical hardware, external EPUB/PDF,
full SharedCore runtime, complete accessibility/localization matrix or iPad AI,
Skill/backup parity. Single-scene behavior is intentional for the present shared
Library/reader model; independent multiple windows are not delivered. M7 and the
overall M0–M7 goal remain incomplete.

## Existing picker regression after queue integration

The unchanged document-picker runner was rerun on the same final production
snapshot: **iPhone 2/2 passed (85.279s), iPad 2/2 passed (80.483s)**, zero failures
or skips. These cover single-page TXT and actual two Next actions to page3 with
relaunch/nonzero-position restoration. Logs and xcresult summaries are retained
with the picker-regression prefix. Raw bundles: `inkflow-picker.r88B1s` in the same
temporary parent as the external results. All four owned fixtures were confirmed
absent from both local providers after EXIT cleanup. Only the two named synthetic
simulators were shut down; their installed apps/data were preserved.
