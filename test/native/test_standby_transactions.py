"""Exercise the actual embedded firmware scripts in a disposable host sandbox.

No ADB, root, device paths, or Android runtime are used. Android-only metadata
commands are stubs; their real behavior remains an explicit device test gap.
Run: python3 -m unittest discover -s test/native -v
"""

import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import tempfile
import textwrap
import unittest


class StandbyTransactionsTest(unittest.TestCase):
    names = ("standby.png", "standby_charge.png", "standby_lowpower.png")
    adapter = (
        Path(__file__).resolve().parents[2]
        / "android/app/src/main/kotlin/com/anxcye/anx_reader/device_desktop/DeviceDesktopBridge.kt"
    )

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="anx-standby-")
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.stage = self.root / "private stage's"
        self.target = self.root / "misc"
        self.bin = self.root / "bin"
        for path in (self.stage, self.target, self.bin):
            path.mkdir()
        for name in ("chown", "restorecon"):
            self.tool(name, "exit 0\n")
        self.tool(
            "cp",
            'case "$*" in *".anx-standby_charge.png"*)\n'
            '  if [ -n "${FAIL_COPY_ONCE:-}" ] && [ ! -f "$FAIL_COPY_ONCE" ]; then\n'
            '    touch "$FAIL_COPY_ONCE"; exit 77\n'
            "  fi;; esac\n"
            'exec /bin/cp "$@"\n',
        )
        if not shutil.which("sha256sum"):
            shasum = shutil.which("shasum")
            if not shasum:
                self.skipTest("Host needs sha256sum or shasum")
            self.tool("sha256sum", f'exec {shlex.quote(shasum)} -a 256 "$@"\n')
        self.env = {
            **os.environ,
            "PATH": str(self.bin) + os.pathsep + os.environ["PATH"],
        }
        (self.target / self.names[0]).write_text("original-normal")
        (self.target / self.names[1]).write_text("original-charge")
        self.artwork("first")

    def tool(self, name, body):
        path = self.bin / name
        path.write_text("#!/bin/sh\n" + body)
        path.chmod(0o755)

    def artwork(self, version):
        for name in self.names:
            (self.stage / name).write_text(version + "-" + name)

    def run_script(self, method, fail_copy=False, token=""):
        source = self.adapter.read_text()
        chunk = source.split("private fun " + method + "(", 1)[1]
        chunk = chunk.split("\n    private fun ", 1)[0]
        match = re.search(r'wallpaperRoot\("""\n(.*?)\n\s*"""\.trimIndent\(\)\)', chunk, re.S)
        self.assertIsNotNone(match, "Embedded transaction script is missing")
        script = textwrap.dedent(match.group(1))
        script = script.replace("${'$'}", "$")
        script = script.replace("$WALLPAPER_NAMES", " ".join(self.names))
        script = script.replace("d=$dir", "d=" + shlex.quote(str(self.stage)))
        script = script.replace("token=$capture", "token=" + shlex.quote(token))
        script = script.replace("/data/misc/", str(self.target) + "/")
        self.assertNotIn("/data/misc", script)
        env = dict(self.env)
        if fail_copy:
            env["FAIL_COPY_ONCE"] = str(self.root / "injected_failure")
        return subprocess.run(
            ["/bin/sh", "-c", script], env=env, capture_output=True, text=True
        )

    def apply(self):
        result = self.run_script("applyStandby")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_repeated_apply_keeps_the_first_original_baseline(self):
        self.apply()
        self.artwork("second")
        self.apply()
        self.assertEqual(
            (self.stage / "original" / self.names[0]).read_text(), "original-normal"
        )
        self.assertTrue((self.stage / "original/standby_lowpower.png.absent").exists())

    def test_failed_apply_rolls_back_all_three_files_and_keeps_baseline(self):
        self.apply()
        self.artwork("failed")
        result = self.run_script("applyStandby", fail_copy=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("previous files restored", result.stderr)
        for name in self.names:
            self.assertEqual((self.target / name).read_text(), "first-" + name)
        self.assertEqual(
            (self.stage / "original" / self.names[0]).read_text(), "original-normal"
        )

    def test_restore_removes_previously_absent_override(self):
        self.apply()
        result = self.run_script("restoreStandby")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.target / self.names[0]).read_text(), "original-normal")
        self.assertEqual((self.target / self.names[1]).read_text(), "original-charge")
        self.assertFalse((self.target / self.names[2]).exists())

    def test_failed_restore_rolls_back_all_three_files(self):
        self.apply()
        result = self.run_script("restoreStandby", fail_copy=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("previous files restored", result.stderr)
        for name in self.names:
            self.assertEqual((self.target / name).read_text(), "first-" + name)

    def test_damaged_original_backup_refuses_apply_and_restore(self):
        self.apply()
        (self.stage / "original" / self.names[0]).write_text("corruption")
        for method in ("applyStandby", "restoreStandby"):
            self.assertNotEqual(self.run_script(method).returncode, 0)
        for name in self.names:
            self.assertEqual((self.target / name).read_text(), "first-" + name)

    def test_incomplete_initial_backup_is_rebuilt_without_stale_absence_marks(self):
        partial = self.stage / "original"
        partial.mkdir()
        (partial / "standby.png.absent").touch()
        pending = self.stage / "original.pending"
        pending.mkdir()
        (pending / "standby_charge.png.absent").touch()
        self.apply()
        self.assertFalse((partial / "standby.png.absent").exists())
        self.assertEqual((partial / self.names[0]).read_text(), "original-normal")

    def test_unexpected_target_symlink_is_rejected_without_changes(self):
        (self.target / self.names[0]).unlink()
        external = self.root / "external"
        external.write_text("keep")
        (self.target / self.names[0]).symlink_to(external)
        result = self.run_script("applyStandby")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Unexpected wallpaper symlink", result.stderr)
        self.assertEqual(external.read_text(), "keep")

    def test_restore_without_backup_refuses_without_changes(self):
        result = self.run_script("restoreStandby")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("No original standby backup", result.stderr)
        self.assertEqual((self.target / self.names[0]).read_text(), "original-normal")

    def test_rotation_baseline_is_separate_and_survives_multiple_changes(self):
        self.apply()
        (self.target / self.names[2]).unlink()
        self.artwork("rotation-first")
        result = self.run_script("applyStandby", token="cycle-a")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.artwork("rotation-second")
        self.apply()
        self.assertNotEqual(self.run_script("restoreStandby", token="stale").returncode, 0)
        result = self.run_script("restoreStandby", token="cycle-a")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.target / self.names[0]).read_text(), "first-standby.png")
        self.assertFalse((self.target / self.names[2]).exists())
        self.assertEqual(self.run_script("restoreStandby").returncode, 0)
        self.assertEqual((self.target / self.names[0]).read_text(), "original-normal")

    def test_failed_rotation_write_keeps_the_first_wallpaper(self):
        self.apply()
        self.artwork("rotation-first")
        result = self.run_script("applyStandby", fail_copy=True, token="cycle-a")
        self.assertIn("previous files restored", result.stderr)
        for name in self.names:
            self.assertEqual((self.target / name).read_text(), "first-" + name)
        self.assertEqual(self.run_script("restoreStandby", token="cycle-a").returncode, 0)


class StandbyRotationTest(unittest.TestCase):
    def test_production_queue_across_controller_recreation_and_wake_events(self):
        compiler = os.environ.get("KOTLINC") or shutil.which("kotlinc")
        bundled = Path("/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc")
        if not compiler and bundled.is_file():
            compiler = str(bundled)
        if not compiler:
            self.skipTest("Set KOTLINC to run native rotation coverage")
        with tempfile.TemporaryDirectory(prefix="anx-rotation-") as directory:
            jar = Path(directory) / "rotation.jar"
            result = subprocess.run([
                compiler, str(StandbyTransactionsTest.adapter.with_name("StandbyRotation.kt")),
                str(Path(__file__).with_name("StandbyRotationHarness.kt")),
                "-include-runtime", "-d", str(jar),
            ], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            result = subprocess.run(["java", "-jar", str(jar)], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
