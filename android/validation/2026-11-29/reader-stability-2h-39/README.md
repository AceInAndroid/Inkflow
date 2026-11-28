# Continuous-reading run39 — failed acceptance

The installed build identity and original numerical reports are preserved unchanged.
Both measured UI stages finished, with 7,202,304ms active reading, 5,035 real turns,
118 background restores, one verified force-stop/new-process restore, no model
requests, no recorded crashes/ANRs, and peak total PSS242,954KiB.

**The overall host gate failed** (`invalid_memory_or_requests`): 219 native heap
samples returned0. Positive PSS and successful reading do not establish valid
native heap measurements. No sample was removed or rewritten; this run does not
pass the complete two-hour acceptance gate. Investigate the collector before a
fresh matching-build smoke and formal run. This is emulator API31 evidence,
not physical-device, final-source, TTS, Bluetooth or E-INK validation.
