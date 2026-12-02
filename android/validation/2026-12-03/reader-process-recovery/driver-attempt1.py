#!/usr/bin/env python3
"""Isolated emulator cold-open recovery after terminating a still-resumed reader.

This deliberately does not claim Android task SavedState restoration or a two-hour gate.
Only UUID-owned synthetic data is created. No credentials, user source, or physical device.
"""
import argparse
import json
import pathlib
import re
import subprocess
import sys
import time
import unittest
import uuid

from run_reader_stability import Adb, RUNNER, TEST, prove


def validate(before, after, boundary):
    prove(before['status'] == 'ready_for_active_process_stop' and
          before['readerActiveAtCheckpoint'] is True, 'reader_was_not_active_at_stop')
    prove(after['status'] == 'passed', 'recovery_stage_failed')
    prove(boundary['forceStopSucceeded'] and boundary['pidAbsent'], 'unproved_process_stop')
    prove((before['pid'], before['processStartTicks']) != (after['pid'], after['processStartTicks']), 'same_process')
    for row in (before, after):
        prove(str(uuid.UUID(row['readerSessionId'])) == row['readerSessionId'], 'invalid_reader_identity')
        prove(row['syntheticSource'] is True and row['preferencesEnabled'] is True and
              row['passiveProfileUnchanged'] is True, 'passive_collection_or_gate')
        prove(row['requestCount'] == 0 and row['usageUnchanged'] is True and
              row['canaryCalibrated'] is True, 'model_side_effect')
        prove(row['turnCount'] > 0 and row['activeReadingMs'] > 0 and
              row['forwardChapterCrossings'] > 0 and row['backwardChapterCrossings'] > 0 and
              row['backgroundRestores'] > 0, 'reading_or_background_not_exercised')
    prove(before['readerSessionId'] != after['readerSessionId'] and
          after['newColdOpenIdentity'] is True, 'cold_open_reused_old_reader')
    prove(after['processRestoreMatched'] is True and
          before['checkpointAnchorDigest'] == after['expectedAnchorDigest'] == after['restoredAnchorDigest'],
          'exact_cold_open_anchor_mismatch')
    return dict(status='passed', activeProcessStop=True, coldOpenNewReaderIdentity=True,
                exactAnchorRestored=True, betaEnabledPassiveCollection=0, modelRequests=0,
                taskSavedStateRestorationCovered=False, meetsTwoHourGate=False)


def instrument_args(adb, args):
    command = ['am', 'instrument', '-w', '-r', '-e', 'class', TEST + '#readStage']
    for key, value in args.items():
        command += ['-e', key, str(value)]
    return adb.prefix + ['shell', *command, adb.package + '.test/' + RUNNER]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--output', required=True, type=pathlib.Path)
    config = parser.parse_args()
    prove(re.fullmatch(r'emulator-[0-9]+', config.serial) is not None, 'emulator_only')
    config.output.mkdir(parents=True, exist_ok=False)
    adb = Adb(config.adb, config.serial, 'com.aceinandroid.inkflow')
    run_id = str(uuid.uuid4())
    common = dict(exerciseReaderStability='true', stabilityRunId=run_id, probeReaderSessions='true',
                  syntheticSource='true', stageSeconds='10', turnIntervalMs='250', backgroundEverySeconds='3')
    result = dict(status='failed', runId=run_id, taskSavedStateRestorationCovered=False, meetsTwoHourGate=False)
    installed = adb.installed_hashes()
    child = None
    try:
        stage0name = f'reader-stability-{run_id}-stage-0.json'
        with (config.output / 'active-stage.log').open('wb') as raw:
            child = subprocess.Popen(instrument_args(adb, common | dict(stageIndex='0', stopAtActiveCheckpoint='true')),
                                     stdout=raw, stderr=subprocess.STDOUT)
            deadline = time.monotonic() + 200
            ready = None
            while time.monotonic() < deadline:
                try:
                    row = adb.private_json(stage0name)
                    if row['status'] == 'ready_for_active_process_stop':
                        ready = row
                        break
                    prove(row['status'] != 'failed', 'active_stage_reported_failure')
                except (RuntimeError, json.JSONDecodeError):
                    if child.poll() is not None:
                        raise RuntimeError('active_stage_ended_before_ready')
                prove(child.poll() is None, 'active_stage_ended_before_stop')
                time.sleep(.25)
            prove(ready is not None, 'active_checkpoint_timeout')
            (config.output / 'before-stop.json').write_text(json.dumps(ready, indent=2) + '\n')
            prove(adb.installed_hashes() == installed, 'installed_build_changed')
            # Bind termination to this test's still-live process; never accept an already-ended stage.
            live = adb.shell('pidof', adb.package).split()
            prove(str(ready['pid']) in live and child.poll() is None, 'active_pid_not_alive')
            boundary = adb.force_stop()
            child.wait(timeout=15)
            boundary.update(terminatedPid=ready['pid'], adbReturnCode=child.returncode,
                            activeCheckpointVerified=True)
        (config.output / 'boundary.json').write_text(json.dumps(boundary, indent=2) + '\n')
        prove(adb.installed_hashes() == installed, 'installed_build_changed')
        with (config.output / 'recovery-stage.log').open('wb') as raw:
            recovery = subprocess.run(instrument_args(adb, common | dict(stageIndex='1')),
                                      stdout=raw, stderr=subprocess.STDOUT, timeout=200)
        raw = (config.output / 'recovery-stage.log').read_text()
        prove(recovery.returncode == 0 and 'OK (1 test)' in raw and 'FAILURES!!!' not in raw and
              'INSTRUMENTATION_FAILED' not in raw and 'shortMsg=' not in raw, 'recovery_instrumentation_failed')
        after = adb.private_json(f'reader-stability-{run_id}-stage-1.json')
        (config.output / 'after-recovery.json').write_text(json.dumps(after, indent=2) + '\n')
        result.update(validate(ready, after, boundary))
        prove(adb.installed_hashes() == installed, 'installed_build_changed')
    except Exception as error:
        result.update(status='failed', exceptionCategory=type(error).__name__, reason=str(error))
    finally:
        if child is not None and child.poll() is None:
            adb.force_stop()
            child.wait(timeout=15)
        try:
            adb.force_stop()
            ledger = adb.private_json(f'reader-stability-{run_id}-bootstraps.json')
            (config.output / 'ownership.json').write_text(json.dumps(ledger, indent=2) + '\n')
            adb.clean(run_id, ledger['roots'])
            result['ownedFixtureCleaned'] = True
        except Exception as error:
            result.update(status='failed', cleanupExceptionCategory=type(error).__name__)
        result['installedApkSha256'] = installed
        (config.output / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
        print(json.dumps(result), flush=True)
    return 0 if result['status'] == 'passed' else 1


class ValidationTests(unittest.TestCase):
    def evidence(self):
        before = dict(status='ready_for_active_process_stop', readerActiveAtCheckpoint=True, pid=1,
                      processStartTicks=1, readerSessionId=str(uuid.uuid4()), syntheticSource=True,
                      preferencesEnabled=True, passiveProfileUnchanged=True, requestCount=0,
                      usageUnchanged=True, canaryCalibrated=True, turnCount=10, activeReadingMs=10000,
                      forwardChapterCrossings=1, backwardChapterCrossings=1, backgroundRestores=1,
                      checkpointAnchorDigest='exact')
        after = before | dict(status='passed', pid=2, processStartTicks=2, readerSessionId=str(uuid.uuid4()),
                              newColdOpenIdentity=True, processRestoreMatched=True,
                              expectedAnchorDigest='exact', restoredAnchorDigest='exact')
        return before, after, dict(forceStopSucceeded=True, pidAbsent=True)

    def test_accepts_only_bounded_cold_open_claim(self):
        result = validate(*self.evidence())
        self.assertFalse(result['taskSavedStateRestorationCovered'])
        self.assertFalse(result['meetsTwoHourGate'])

    def test_rejects_identity_model_profile_and_anchor_failures(self):
        for key, value in [('readerSessionId', 'not-reader'), ('requestCount', 1), ('preferencesEnabled', False),
                           ('passiveProfileUnchanged', False), ('restoredAnchorDigest', 'wrong'),
                           ('newColdOpenIdentity', False), ('backgroundRestores', 0),
                           ('canaryCalibrated', False), ('processRestoreMatched', False)]:
            with self.subTest(key=key):
                before, after, boundary = self.evidence()
                after[key] = value
                with self.assertRaises((RuntimeError, ValueError)):
                    validate(before, after, boundary)

    def test_rejects_graceful_exit_or_reused_process_and_session(self):
        for scenario in ('inactive', 'same_process', 'same_reader', 'no_stop'):
            before, after, boundary = self.evidence()
            if scenario == 'inactive': before['readerActiveAtCheckpoint'] = False
            if scenario == 'same_process': after.update(pid=before['pid'], processStartTicks=before['processStartTicks'])
            if scenario == 'same_reader': after['readerSessionId'] = before['readerSessionId']
            if scenario == 'no_stop': boundary['pidAbsent'] = False
            with self.subTest(scenario=scenario), self.assertRaises(RuntimeError):
                validate(before, after, boundary)


if __name__ == '__main__':
    if sys.argv[1:] == ['--self-test']:
        unittest.main(argv=[sys.argv[0]], verbosity=2)
    else:
        sys.exit(main())
