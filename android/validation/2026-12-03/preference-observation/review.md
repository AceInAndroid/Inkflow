# Independent source review — M6 accepted-send observation

Read-only review of the current uncommitted core/native/UI changes found no
concrete actionable correctness or security issue. It checked acceptance after
preflight/assembly, once-per-request observation, exact active book/reader UUID,
Beta checks inside the mutation gate, candidate/confirmed separation, local-only
portable filters and pruning of only four known profile journal kinds. Passive
UI handlers do not enter the gateway. This is source review, not execution proof.

Residual gaps: manual-handle UUID regression does not prove real configuration
recreation/process death; predicate gate-change test is not a real concurrent
setter race; one accepted send per UI fixture does not establish three real
reader sessions through candidate approval to confirmed prompt adoption.
Parent execution evidence and retained failures are in acceptance.md.


Parent follow-up: the existing production-navigation lifecycle test already exercises actual
ActivityScenario.recreate() with UUID preservation and library reopening with a distinct UUID.
It passed on both API31/API34 in attempt3 (8 pass/1 unrelated opt-in skip each).
This closes the previously overlooked configuration-recreation execution gap; process death
and the complete three-session promotion UI flow remain open. See acceptance.md for hashes
and retained preceding failures.
