"""Host orchestration regressions; all ADB and subprocess calls are mocked.

Run with:
    python3 -m unittest discover -s android/tools -p test_reader_process_recovery.py -v
"""
import contextlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

# Support both direct execution and unittest's module/path invocation.
sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_reader_process_recovery as recovery


class ProcessRecoveryHostTests(unittest.TestCase):
    APK_HASHES = ['a' * 64, 'b' * 64]
    BOOTSTRAP = 'reader-stability-bootstrap-33333333-3333-4333-8333-333333333333'

    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='reader-process-recovery-test-')
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.output = self.directory / 'output'
        self.stdout = io.StringIO()
        self.before = dict(
            status='ready_for_active_process_stop', readerActiveAtCheckpoint=True,
            pid=101, processStartTicks=100, checkpointHeartbeat=1,
            activeProcessCheckElapsedMs=10000,
            readerSessionId='11111111-1111-4111-8111-111111111111',
            syntheticSource=True, preferencesEnabled=True, passiveProfileUnchanged=True,
            requestCount=0, usageUnchanged=True, canaryCalibrated=True,
            turnCount=10, activeReadingMs=10000, forwardChapterCrossings=1,
            backwardChapterCrossings=1, backgroundRestores=1,
            checkpointAnchorDigest='exact-anchor',
        )
        self.stopped = self.before | dict(checkpointHeartbeat=2, activeProcessCheckElapsedMs=10100)
        self.after = self.before | dict(
            status='passed', pid=202, processStartTicks=200,
            readerSessionId='22222222-2222-4222-8222-222222222222',
            newColdOpenIdentity=True, processRestoreMatched=True,
            expectedAnchorDigest='exact-anchor', restoredAnchorDigest='exact-anchor',
        )
        self.stage0_reads = 0
        self.child = mock.Mock(name='active_instrumentation')
        self.child.returncode = None
        self.child.poll.side_effect = lambda: self.child.returncode
        self.child.wait.side_effect = self.finish_active_child
        self.child.terminate.side_effect = self.terminate_active_child
        self.adb = mock.Mock(spec=recovery.Adb)
        self.adb.prefix = ['mock-adb', '-s', 'emulator-5554']
        self.adb.package = 'com.aceinandroid.inkflow'
        self.adb.installed_hashes.return_value = self.APK_HASHES
        self.adb.private_json.side_effect = self.private_json
        self.adb.shell.side_effect = self.shell
        self.adb.force_stop.return_value = dict(forceStopSucceeded=True, pidAbsent=True)
        self.popen = mock.Mock(return_value=self.child)
        self.run_recovery = mock.Mock(side_effect=self.successful_recovery)

    def finish_active_child(self, timeout=None):
        self.child.returncode = 0
        return 0

    def terminate_active_child(self):
        self.child.returncode = -15

    def private_json(self, name):
        if name.endswith('-stage-0.json'):
            self.stage0_reads += 1
            # Distinct snapshots are essential: the device can fail after the host reads ready.
            return dict(self.before if self.stage0_reads == 1 else self.stopped)
        if name.endswith('-stage-1.json'):
            return dict(self.after)
        if name.endswith('-bootstraps.json'):
            return {'roots': [self.BOOTSTRAP]}
        raise AssertionError(f'Unexpected report read: {name}')

    def shell(self, *arguments):
        if arguments == ('pidof', self.adb.package):
            return str(self.before['pid'])
        if arguments == ('cat', '/proc/uptime'):
            return '10.200 0.000\n'
        raise AssertionError(f'Unexpected shell command: {arguments!r}')

    def successful_recovery(self, command, *, stdout, stderr, timeout):
        stdout.write(b'OK (1 test)\n')
        return subprocess.CompletedProcess(command, 0)

    def run_host(self):
        with contextlib.ExitStack() as stack:
            stack.enter_context(mock.patch.object(recovery, 'Adb', return_value=self.adb))
            stack.enter_context(mock.patch.object(recovery.subprocess, 'Popen', self.popen))
            stack.enter_context(mock.patch.object(recovery.subprocess, 'run', self.run_recovery))
            stack.enter_context(mock.patch.object(recovery.tempfile, 'gettempdir', return_value=str(self.directory)))
            stack.enter_context(mock.patch.object(sys, 'argv', [
                'run_reader_process_recovery.py', '--serial', 'emulator-5554',
                '--output', str(self.output),
            ]))
            stack.enter_context(contextlib.redirect_stdout(self.stdout))
            exit_code = recovery.main()
        # An exception escaping main, a missing result, or stdout disagreeing with disk all fail.
        result = json.loads((self.output / 'result.json').read_text())
        self.assertEqual(json.loads(self.stdout.getvalue()), result)
        return exit_code, result

    def assert_failed(self, exit_code, result, *, interrupted=False):
        self.assertEqual(exit_code, 130 if interrupted else 1)
        self.assertEqual(result['status'], 'interrupted' if interrupted else 'failed')
        self.assertFalse(result['taskSavedStateRestorationCovered'])
        self.assertFalse(result['meetsTwoHourGate'])

    def assert_cleanup_error(self, result, step, exception_type):
        self.assertIn(dict(step=step, exceptionCategory=exception_type.__name__), result['cleanupErrors'])

    def test_success_requires_final_hash_and_owned_cleanup(self):
        exit_code, result = self.run_host()
        self.assertEqual(exit_code, 0)
        self.assertEqual(result['status'], 'passed')
        self.assertFalse(result['taskSavedStateRestorationCovered'])
        self.assertFalse(result['meetsTwoHourGate'])
        self.assertTrue(result['ownedFixtureCleaned'])
        self.assertEqual(self.adb.installed_hashes.call_count, 4)
        self.assertEqual(self.stage0_reads, 2)
        self.adb.clean.assert_called_once_with(result['runId'], [self.BOOTSTRAP])
        stopped = json.loads((self.output / 'stopped-checkpoint.json').read_text())
        self.assertEqual(stopped['checkpointHeartbeat'], 2)
        self.run_recovery.assert_called_once()

    def test_ready_followed_by_failed_report_is_persisted_as_failure(self):
        self.stopped['status'] = 'failed'
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assertEqual(result['reason'], 'reader_failed_after_ready')
        self.assertEqual(self.stage0_reads, 2)
        self.run_recovery.assert_not_called()
        self.adb.clean.assert_called_once_with(result['runId'], [self.BOOTSTRAP])

    def test_stale_post_stop_heartbeat_is_persisted_as_failure(self):
        self.stopped['activeProcessCheckElapsedMs'] = 8000
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assertEqual(result['reason'], 'stale_active_checkpoint')
        self.run_recovery.assert_not_called()

    def test_changed_post_stop_reader_identity_is_persisted_as_failure(self):
        self.stopped['readerSessionId'] = self.after['readerSessionId']
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assertEqual(result['reason'], 'checkpoint_identity_changed')
        self.run_recovery.assert_not_called()

    def test_keyboard_interrupt_at_final_hash_is_persisted_as_interrupted(self):
        self.adb.installed_hashes.side_effect = [
            self.APK_HASHES, self.APK_HASHES, self.APK_HASHES, KeyboardInterrupt(),
        ]
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result, interrupted=True)
        self.assertEqual(result['exceptionCategory'], 'KeyboardInterrupt')
        self.assertTrue((self.output / 'after-recovery.json').is_file())
        self.assertEqual(self.adb.installed_hashes.call_count, 4)
        self.assertTrue(result['ownedFixtureCleaned'])

    def test_cleanup_stop_error_prevents_success_and_live_fixture_deletion(self):
        self.adb.force_stop.side_effect = [self.adb.force_stop.return_value, RuntimeError('stop failed')]
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assertEqual(self.adb.installed_hashes.call_count, 4)
        self.assert_cleanup_error(result, 'force_stop', RuntimeError)
        self.assertIn('owned_cleanup', [error['step'] for error in result['cleanupErrors']])
        self.adb.clean.assert_not_called()
        self.assertNotIn('ownedFixtureCleaned', result)

    def test_cleanup_stop_timeout_is_persisted_without_deleting_live_fixture(self):
        self.adb.force_stop.side_effect = [
            self.adb.force_stop.return_value, subprocess.TimeoutExpired('mock-adb', 30),
        ]
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assert_cleanup_error(result, 'force_stop', subprocess.TimeoutExpired)
        self.adb.clean.assert_not_called()

    def test_cleanup_stop_interrupt_is_persisted_without_deleting_live_fixture(self):
        self.adb.force_stop.side_effect = [self.adb.force_stop.return_value, KeyboardInterrupt()]
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result, interrupted=True)
        self.assert_cleanup_error(result, 'force_stop', KeyboardInterrupt)
        self.adb.clean.assert_not_called()

    def assert_wait_failure_persisted(self, error):
        # The boundary wait fails first, leaving the local ADB child alive for cleanup's wait.
        self.child.wait.side_effect = error
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result, interrupted=isinstance(error, KeyboardInterrupt))
        self.assertEqual(self.child.wait.call_count, 2)
        self.assert_cleanup_error(result, 'wait', type(error))
        self.child.terminate.assert_called_once()
        self.run_recovery.assert_not_called()
        # The device stop succeeded independently of the local ADB wait.
        self.adb.clean.assert_called_once_with(result['runId'], [self.BOOTSTRAP])

    def test_cleanup_wait_timeout_is_persisted_as_failure(self):
        self.assert_wait_failure_persisted(subprocess.TimeoutExpired('mock-adb', 15))

    def test_cleanup_wait_error_is_persisted_as_failure(self):
        self.assert_wait_failure_persisted(OSError('wait failed'))

    def test_cleanup_wait_interrupt_is_persisted_as_interrupted(self):
        self.assert_wait_failure_persisted(KeyboardInterrupt())

    def test_recovery_timeout_is_persisted_as_failure(self):
        self.run_recovery.side_effect = subprocess.TimeoutExpired('mock-adb', 200)
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assertEqual(result['exceptionCategory'], 'TimeoutExpired')
        self.assertTrue(result['ownedFixtureCleaned'])
        self.adb.clean.assert_called_once_with(result['runId'], [self.BOOTSTRAP])

    def test_owned_cleanup_error_prevents_success(self):
        self.adb.clean.side_effect = RuntimeError('owned cleanup failed')
        exit_code, result = self.run_host()
        self.assert_failed(exit_code, result)
        self.assertEqual(self.adb.installed_hashes.call_count, 4)
        self.assertIn('owned_cleanup', [error['step'] for error in result['cleanupErrors']])
        self.assertNotIn('ownedFixtureCleaned', result)


if __name__ == '__main__':
    unittest.main(verbosity=2)
