"""Production Kotlin adapter + real transaction scripts in a host sandbox.

Requires kotlinc (PATH, KOTLINC, or Android Studio bundled compiler) and Java.
No Android device, su, global settings, network or firmware operations.
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


class WifiSleepPolicyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        compiler = os.environ.get("KOTLINC") or shutil.which("kotlinc")
        bundled = Path("/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc")
        if not compiler and bundled.is_file():
            compiler = str(bundled)
        if not compiler:
            raise unittest.SkipTest("Set KOTLINC to run native Wi-Fi transaction coverage")
        cls.compiled = tempfile.TemporaryDirectory(prefix="anx-wifi-kotlin-")
        cls.addClassCleanup(cls.compiled.cleanup)
        cls.jar = str(Path(cls.compiled.name) / "tests.jar")
        repo = Path(__file__).resolve().parents[2]
        built = subprocess.run([
            compiler, str(repo / "android/app/src/main/kotlin/com/anxcye/anx_reader/device_desktop/AocWifiSleepControls.kt"),
            str(Path(__file__).with_name("WifiSleepHarness.kt")), "-include-runtime", "-d", cls.jar,
        ], capture_output=True, text=True)
        if built.returncode:
            raise RuntimeError(built.stdout + built.stderr)

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="anx-wifi-state-")
        self.addCleanup(self.tmp.cleanup)
        self.directory = Path(self.tmp.name)
        self.backup = self.directory / "no_backup/original.properties"
        self.bin = self.directory / "bin"
        self.bin.mkdir()
        (self.directory / "policy").write_text("1")
        (self.directory / "delay").write_text("2147483647")
        # Tool simulator can fail writes and silently lose a write (readback failure).
        script = f"#!{sys.executable}\n" + '''import os, sys
from pathlib import Path
d = Path(os.environ["WIFI_SANDBOX"])
name, args = Path(sys.argv[0]).name, sys.argv[1:]
with (d / "calls").open("a") as log:
    log.write(name + " " + " ".join(args) + "\\n")
if name == "id":
    print("0"); sys.exit(0)
key = "policy" if name == "settings" else "delay"
path = d / key
if name == "getprop" or (name == "settings" and args[0] == "get"):
    print(path.read_text()); sys.exit(0)
value = "null" if name == "settings" and args[0] == "delete" else args[-1]
if name == "setprop" and (d / "fail_once").exists():
    (d / "fail_once").unlink(); sys.exit(77)
if name == "setprop" and (d / "lose_once").exists():
    (d / "lose_once").unlink(); sys.exit(0)
if name == "setprop" and (d / "fail_all").exists():
    sys.exit(78)
path.write_text(value)
'''
        for name in ("id", "settings", "getprop", "setprop"):
            tool = self.bin / name
            tool.write_text(script)
            tool.chmod(0o755)
        self.env = {**os.environ, "PATH": str(self.bin) + os.pathsep + os.environ["PATH"],
                    "WIFI_SANDBOX": str(self.directory)}

    def run_adapter(self, action, *args, ok=True, firmware="test-firmware"):
        result = subprocess.run(["java", "-jar", self.jar, str(self.backup), firmware, action, *map(str, args)],
                                env=self.env, capture_output=True, text=True)
        if ok:
            self.assertEqual(result.returncode, 0, result.stderr)
        else:
            self.assertNotEqual(result.returncode, 0)
        return result

    def state(self):
        return tuple((self.directory / key).read_text() for key in ("policy", "delay"))

    def test_constructor_does_not_request_root(self):
        self.run_adapter("construct")
        self.assertFalse((self.directory / "calls").exists())

    def test_read_does_not_write_or_create_backup(self):
        self.assertIn("hasOriginal=false", self.run_adapter("read").stdout)
        self.assertEqual(self.state(), ("1", "2147483647"))
        self.assertFalse(self.backup.exists())

    def test_first_baseline_survives_multiple_calls_and_process_restarts(self):
        self.run_adapter("apply", 300000)
        self.assertEqual(self.state(), ("1", "300000"))
        original = self.backup.read_bytes()
        self.run_adapter("apply", 3600000)
        self.assertEqual(original, self.backup.read_bytes())
        self.run_adapter("restore")
        self.assertEqual(self.state(), ("1", "2147483647"))
        self.assertFalse(self.backup.exists())

    def test_connected_standby_disables_the_native_sleep_timer(self):
        self.run_adapter("apply", 2147483647)
        self.assertEqual(self.state(), ("2", "2147483647"))

    def test_invalid_delay_is_rejected_before_root(self):
        for delay in (-1, 0, 5000, 301000):
            self.run_adapter("apply", delay, ok=False)
        self.assertFalse((self.directory / "calls").exists())

    def test_failed_second_write_rolls_back_and_retains_original(self):
        (self.directory / "policy").write_text("0")
        (self.directory / "fail_once").touch()
        result = self.run_adapter("apply", 300000, ok=False)
        self.assertIn("previous configuration restored", result.stderr)
        self.assertEqual(self.state(), ("0", "2147483647"))
        self.assertTrue(self.backup.exists())

    def test_silent_write_loss_fails_verification_and_rolls_back(self):
        (self.directory / "policy").write_text("0")
        (self.directory / "lose_once").touch()
        self.run_adapter("apply", 300000, ok=False)
        self.assertEqual(self.state(), ("0", "2147483647"))

    def test_failed_restore_keeps_backup_and_restores_pre_operation_state(self):
        self.run_adapter("apply", 300000)
        (self.directory / "fail_once").touch()
        self.run_adapter("restore", ok=False)
        self.assertEqual(self.state(), ("1", "300000"))
        self.assertTrue(self.backup.exists())
        self.run_adapter("restore")
        self.assertEqual(self.state(), ("1", "2147483647"))

    def test_unset_values_are_preserved_on_restore(self):
        (self.directory / "policy").write_text("null")
        (self.directory / "delay").write_text("")
        self.assertIn("delayWasUnset=true", self.run_adapter("read").stdout)
        self.run_adapter("apply", 600000)
        self.run_adapter("restore")
        self.assertEqual(self.state(), ("null", ""))

    def test_missing_corrupt_or_cross_firmware_backup_refuses_writes(self):
        self.run_adapter("restore", ok=False)
        self.run_adapter("apply", 300000)
        self.run_adapter("restore", firmware="other-firmware", ok=False)
        self.run_adapter("apply", 600000, firmware="other-firmware", ok=False)
        self.backup.write_text("version=invalid")
        self.run_adapter("restore", ok=False)
        self.run_adapter("apply", 600000, ok=False)
        self.assertEqual(self.state(), ("1", "300000"))

    def test_backup_failure_prevents_system_changes(self):
        self.backup.parent.mkdir()
        self.backup.with_suffix(".properties.pending").mkdir()
        self.run_adapter("apply", 300000, ok=False)
        self.assertEqual(self.state(), ("1", "2147483647"))


if __name__ == "__main__":
    unittest.main()
