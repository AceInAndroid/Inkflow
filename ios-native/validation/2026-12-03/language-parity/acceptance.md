# M7 iOS automatic language parity — 2026-12-03

Aligned the native Swift resolver with the approved Android language contract.
Manual choice remains first and device-local; automatic resolution uses region,
then explicit IANA zone/legacy alias, then ordered raw OS language tags, then
English. Trim/case/underscore normalization is consistent. Singapore region and
zone no longer imply Chinese; they continue to subsequent evidence. Known region
still wins against a conflicting zone. UTC offsets and broad zone prefixes never
select a language. No interface strings, provider requests, backup or reader state
were added.

Fresh verification:

- Foundation **78 passed, 0 failed, 0 skipped**, including AppPreferences8,
  InterfaceLanguage7 and external-import9. Whole host suite1.432s test time.
- Resolver tests enumerate all approved aliases and normalized variants, region
  conflicts, unsupported SG with known/unknown zones, unknown prefixes/offsets,
  raw language ordering, every manual choice across changes and preference reload.
- Independent mechanical cross-source checker confirms **12 region mappings and
  138 zone mappings identical**: Chinese13, Japanese2, Korean2, English121.
  `python3 ios-native/validation/2026-12-03/language-parity/check_parity.py`
  reproduces `parity-results.json` and fails on missing/extra/different mappings.
- Source-only iOS app/XCTest compile and link passed with the locked ZIPFoundation
  dependency. Log states no runtime tests executed. Source hashes are retained.

No simulator was booted for this increment. This validates resolution rules,
preference persistence on the host and iOS compilation, not real Settings changes,
foreground/time-zone notifications, visual localization or physical-device UI.
The external TXT UI report retains its own earlier frozen snapshot. SharedCore
runtime and broader M7 AI/iPad/Skill/backup parity remain incomplete.
