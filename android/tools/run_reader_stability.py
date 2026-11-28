#!/usr/bin/env python3
"""Explicit host-driven real reader stages. Never reads book text, CFIs, model keys or raw log output."""
import argparse
import fcntl
import json
import math
import pathlib
import re
import shlex
import subprocess
import sys
import tempfile
import time
import unittest
import uuid

TEST = "com.aceinandroid.inkflow.NativeReaderStabilityAcceptanceTest"
RUNNER = "com.aceinandroid.inkflow.NativeReaderStabilityRunner"


class EvidenceFailure(RuntimeError):
    pass


def prove(condition, category):
    if not condition:
        raise EvidenceFailure(category)


def validate(stages, boundaries, exits, duration, memory_mib):
    """Only measured source/key intervals count, never requested duration or host elapsed time."""
    prove(len(stages) >= 2 and len(boundaries) == len(stages) - 1, "missing_process_boundary")
    total = 0
    samples = []
    for index, stage in enumerate(stages):
        prove(stage["stageIndex"] == index and stage["status"] == "passed", "stage_failed")
        active = stage["activeReadingMs"]
        prove(active >= stage["targetActiveMs"] > 0 and stage["turnCount"] > 0, "incomplete_reading")
        prove(active <= stage["turnCount"] * 5000, "unproved_idle_time")
        prove(stage["endElapsedMs"] - stage["startElapsedMs"] >= active, "invalid_clock_evidence")
        prove(stage["forwardChapterCrossings"] > 0 and stage["backwardChapterCrossings"] > 0
              and stage["distinctChapters"] >= 2, "no_bidirectional_chapter_reading")
        prove(stage["backgroundRestores"] > 0 and stage["requestCount"] == 0
              and stage["usageUnchanged"] is True and stage["canaryCalibrated"] is True, "restore_or_model_invariant")
        if index:
            before = stages[index - 1]
            boundary = boundaries[index - 1]
            prove(boundary["forceStopSucceeded"] and boundary["pidAbsent"], "unproved_force_stop")
            prove((stage["pid"], stage["processStartTicks"]) != (before["pid"], before["processStartTicks"]), "same_process")
            prove(stage["processRestoreMatched"] is True and
                  stage["expectedAnchorDigest"] == before["checkpointAnchorDigest"] == stage["restoredAnchorDigest"], "anchor_restore_mismatch")
        previous_elapsed = -1
        previous_active = -1
        prove(len(stage["samples"]) >= 2, "missing_memory_samples")
        for sample in stage["samples"]:
            prove(sample["elapsedMs"] >= previous_elapsed and sample["activeReadingMs"] >= previous_active, "nonmonotonic_samples")
            prove(sample["totalPssKiB"] > 0 and sample["nativeHeapBytes"] > 0 and sample["requestCount"] == 0, "invalid_memory_or_requests")
            prove(sample["totalPssKiB"] <= memory_mib * 1024, "pss_budget_exceeded")
            previous_elapsed, previous_active = sample["elapsedMs"], sample["activeReadingMs"]
            samples.append(sample)
        total += active
    prove(exits["exitHistoryComplete"] is True, "incomplete_exit_history")
    prove(exits["crashCount"] == 0 and exits["anrCount"] == 0, "crash_or_anr")
    prove(total >= duration * 1000, "duration_not_measured")
    return {
        "status": "passed" if total >= 7200000 and duration >= 7200 else "smoke_passed_below_2h",
        "meetsTwoHourGate": total >= 7200000 and duration >= 7200,
        "activeReadingMs": total, "requestedSeconds": duration,
        "turnCount": sum(s["turnCount"] for s in stages),
        "requestCount": sum(s["requestCount"] for s in stages),
        "backgroundRestores": sum(s["backgroundRestores"] for s in stages),
        "processRestores": len(boundaries), "crashCount": exits["crashCount"], "anrCount": exits["anrCount"],
        "peakPssKiB": max(s["totalPssKiB"] for s in samples),
        "peakNativeHeapBytes": max(s["nativeHeapBytes"] for s in samples),
        "pssBudgetMiB": memory_mib,
        "stageMemory": [{"firstPssKiB": s["samples"][0]["totalPssKiB"], "lastPssKiB": s["samples"][-1]["totalPssKiB"],
                         "firstNativeHeapBytes": s["samples"][0]["nativeHeapBytes"],
                         "lastNativeHeapBytes": s["samples"][-1]["nativeHeapBytes"]} for s in stages],
    }


class Adb:
    def __init__(self, binary, serial, package):
        self.prefix = [binary, "-s", serial]
        self.package = package

    def run(self, *arguments, timeout=30):
        result = subprocess.run(self.prefix + list(arguments), capture_output=True, timeout=timeout)
        # Raw command output can contain source/exception strings. Never echo it on failure.
        prove(result.returncode == 0, "adb_command_failed")
        return result.stdout.decode("utf-8", errors="replace")

    def shell(self, *arguments):
        return self.run("shell", shlex.join(arguments))

    def private_json(self, name):
        prove(re.fullmatch(r"reader-stability-[a-z0-9-]+\.json", name) is not None, "unsafe_report_name")
        return json.loads(self.run("exec-out", "run-as", self.package, "cat", "cache/" + name))

    def instrument(self, method, arguments, heartbeat=None):
        command = ["am", "instrument", "-w", "-r", "-e", "class", TEST + "#" + method]
        for key, value in arguments.items():
            command += ["-e", key, str(value)]
        command += [self.package + ".test/" + RUNNER]
        # Temporary, never exported. Runner normally emits only safe failures; do not trust platform output.
        with tempfile.TemporaryFile() as output:
            child = subprocess.Popen(self.prefix + ["shell", shlex.join(command)], stdout=output, stderr=subprocess.STDOUT)
            start = time.monotonic()
            budget = max(240, int(arguments.get("stageSeconds", 1)) * 3 + 180)
            try:
                while child.poll() is None:
                    if time.monotonic() - start > budget:
                        raise EvidenceFailure("host_stage_timeout")
                    if heartbeat:
                        heartbeat()
                    # A short host poll. The actual reading loop lives in instrumentation.
                    try:
                        child.wait(timeout=2)
                    except subprocess.TimeoutExpired:
                        pass
                prove(child.returncode == 0, "instrumentation_process_failed")
                output.seek(0)
                raw = output.read()
                prove(b"OK (1 test)" in raw and b"FAILURES!!!" not in raw and
                      b"INSTRUMENTATION_FAILED" not in raw and b"INSTRUMENTATION_RESULT: shortMsg=" not in raw,
                      "instrumentation_failed")
            finally:
                if child.poll() is None:
                    child.terminate()
                    try:
                        child.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        child.kill()
                        child.wait()

    def installed_hashes(self):
        hashes = []
        for package in (self.package, self.package + ".test"):
            paths = self.shell("pm", "path", package).splitlines()
            prove(len(paths) == 1 and paths[0].startswith("package:/data/app/"), "unexpected_installed_apk")
            value = self.shell("sha256sum", paths[0].removeprefix("package:")).split()[0]
            prove(re.fullmatch(r"[0-9a-f]{64}", value) is not None, "invalid_apk_hash")
            hashes.append(value)
        return hashes

    def force_stop(self):
        self.shell("am", "force-stop", self.package)
        # pidof exits 1 when absent; use a shell conditional and accept no empty-command error.
        pids = self.shell("sh", "-c", "pidof " + shlex.quote(self.package) + " || true").strip()
        prove(not pids, "force_stop_left_process_alive")
        return {"forceStopSucceeded": True, "pidAbsent": True}

    def clean(self, run_id, bootstraps):
        # Restrict cleanup to this UUID's fixture and bootstraps explicitly attested by its reports.
        roots = ["reader-stability-fixture-" + run_id] + sorted(set(bootstraps))
        for root in roots:
            prove(re.fullmatch(r"reader-stability-(fixture|bootstrap)-[0-9a-f-]{36}", root) is not None, "unsafe_cleanup_root")
            # Scope is private target data. No input/report files, user preferences, jobs or databases.
            command = "rm -rf -- cache/" + root + " shared_prefs/" + root + "-*"
            self.shell("run-as", self.package, "sh", "-c", command)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--package", default="com.aceinandroid.inkflow")
    parser.add_argument("--duration", type=int, default=7200, help="Total verified active seconds, not wall time")
    parser.add_argument("--stages", type=int, default=2)
    parser.add_argument("--turn-interval-ms", type=int, default=1000)
    parser.add_argument("--background-every", type=int, default=60)
    parser.add_argument("--max-pss-mib", type=int, default=1024)
    parser.add_argument("--output", type=pathlib.Path, required=True)
    config = parser.parse_args()
    prove(config.duration >= config.stages >= 2 and config.stages <= 16 and config.duration <= 86400, "invalid_duration_or_stages")
    prove(250 <= config.turn_interval_ms <= 2000 and 1 <= config.background_every <= 300 and config.max_pss_mib > 0, "invalid_budgets")
    prove(re.fullmatch(r"[A-Za-z0-9_.]+", config.package) is not None, "invalid_package")
    prove(re.fullmatch(r"[A-Za-z0-9_.:-]+", config.serial) is not None, "invalid_serial")
    config.output.mkdir(parents=True, exist_ok=True)
    run_id = str(uuid.uuid4())
    adb = Adb(config.adb, config.serial, config.package)
    stages, boundaries, bootstraps = [], [], []
    exits = None
    final = {"status": "failed", "meetsTwoHourGate": False, "runId": run_id}
    # Only coordinates concurrent copies of THIS script. Parent still owns device scheduling.
    lock_path = pathlib.Path(tempfile.gettempdir()) / ("inkflow-reader-stability-" + config.serial.replace(":", "_") + ".lock")
    with lock_path.open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        installed_hashes = adb.installed_hashes()
        since = int(adb.shell("date", "+%s").strip()) * 1000
        common = {"exerciseReaderStability": "true", "stabilityRunId": run_id}
        pending_error = None
        try:
            print(json.dumps({"runId": run_id, "requestedSeconds": config.duration,
                              "meetsTwoHourGate": False}), flush=True)
            # The caller must install final app/test APKs and provision the source privately beforehand.
            for index in range(config.stages):
                prove(adb.installed_hashes() == installed_hashes, "installed_build_changed")
                seconds = config.duration // config.stages + (index < config.duration % config.stages)
                if index:
                    boundaries.append(adb.force_stop())
                last_notice = [0.0]
                def heartbeat():
                    if time.monotonic() - last_notice[0] >= 30:
                        try:
                            progress = adb.private_json(f"reader-stability-{run_id}-stage-{index}.json")
                            safe = {key: progress.get(key) for key in ("stageIndex", "status", "activeReadingMs", "turnCount", "requestCount")}
                            print(json.dumps(safe), flush=True)
                        except (RuntimeError, json.JSONDecodeError):
                            pass  # No report yet: opening is bounded by the instrumentation step deadline.
                        last_notice[0] = time.monotonic()
                adb.instrument("readStage", common | {"stageIndex": index, "stageSeconds": seconds,
                    "turnIntervalMs": config.turn_interval_ms, "backgroundEverySeconds": config.background_every}, heartbeat)
                report = adb.private_json(f"reader-stability-{run_id}-stage-{index}.json")
                stages.append(report)
                bootstraps.append(report["bootstrap"])
                (config.output / f"stage-{index}.json").write_text(json.dumps(report, indent=2) + "\n")
            adb.force_stop()
            adb.instrument("reportProcessExits", common | {"sinceEpochMs": since})
            exits = adb.private_json(f"reader-stability-{run_id}-exits.json")
            bootstraps.append(exits["bootstrap"])
            (config.output / "process-exits.json").write_text(json.dumps(exits, indent=2) + "\n")
            final = validate(stages, boundaries, exits, config.duration, config.max_pss_mib) | {"runId": run_id}
        except (Exception, KeyboardInterrupt) as error:
            pending_error = error
            final["exceptionCategory"] = type(error).__name__
            if isinstance(error, EvidenceFailure):
                final["failureCode"] = str(error)
            # Copy only the numeric/status-only stage report even if instrumentation failed.
            try:
                report = adb.private_json(f"reader-stability-{run_id}-stage-{len(stages)}.json")
                bootstraps.append(report["bootstrap"])
                (config.output / f"stage-{len(stages)}-failed.json").write_text(json.dumps(report, indent=2) + "\n")
            except Exception:
                pass
        finally:
            try:
                adb.force_stop()
                if exits is None:
                    try:
                        adb.instrument("reportProcessExits", common | {"sinceEpochMs": since})
                        exits = adb.private_json(f"reader-stability-{run_id}-exits.json")
                        bootstraps.append(exits["bootstrap"])
                        (config.output / "process-exits.json").write_text(json.dumps(exits, indent=2) + "\n")
                    except Exception as error:
                        final["exitProbeExceptionCategory"] = type(error).__name__
                final["exitEvidenceAvailable"] = exits is not None
                if exits is not None:
                    final["crashCount"] = exits["crashCount"]
                    final["anrCount"] = exits["anrCount"]
                adb.force_stop()  # Exit probe is a new instrumentation process too.
                ledger = adb.private_json(f"reader-stability-{run_id}-bootstraps.json")
                bootstraps.extend(ledger["roots"])
                adb.clean(run_id, bootstraps)
                final["ownedFixtureCleaned"] = True
            except Exception as error:
                final.update(status="failed", meetsTwoHourGate=False, cleanupExceptionCategory=type(error).__name__)
                pending_error = pending_error or error
            final["forceStopBoundaries"] = boundaries
            final["installedApkSha256"] = installed_hashes
            (config.output / "result.json").write_text(json.dumps(final, indent=2) + "\n")
            print(json.dumps(final), flush=True)
        if pending_error:
            return 1
    return 0


class GateTests(unittest.TestCase):
    def evidence(self, active=3600000):
        def stage(index):
            sample = {"elapsedMs": 0, "activeReadingMs": 0, "totalPssKiB": 1000, "nativeHeapBytes": 1000, "requestCount": 0}
            return dict(stageIndex=index, status="passed", activeReadingMs=active, targetActiveMs=active,
                        turnCount=math.ceil(active / 1000), startElapsedMs=0, endElapsedMs=active + 1000,
                        forwardChapterCrossings=1, backwardChapterCrossings=1, distinctChapters=2,
                        backgroundRestores=1, requestCount=0, usageUnchanged=True, canaryCalibrated=True, pid=index + 1,
                        processStartTicks=index + 100, processRestoreMatched=index > 0,
                        expectedAnchorDigest="anchor", restoredAnchorDigest="anchor", checkpointAnchorDigest="anchor",
                        samples=[sample, sample | {"elapsedMs": active, "activeReadingMs": active}])
        return [stage(0), stage(1)], [{"forceStopSucceeded": True, "pidAbsent": True}], {"crashCount": 0, "anrCount": 0, "exitHistoryComplete": True}

    def test_two_hours_require_measured_reading(self):
        stages, boundaries, exits = self.evidence()
        self.assertTrue(validate(stages, boundaries, exits, 7200, 1024)["meetsTwoHourGate"])
        stages[1]["activeReadingMs"] -= 1
        stages[1]["targetActiveMs"] -= 1
        with self.assertRaises(RuntimeError):
            validate(stages, boundaries, exits, 7200, 1024)

    def test_smoke_cannot_satisfy_gate(self):
        self.assertEqual("smoke_passed_below_2h", validate(*self.evidence(10000), 20, 1024)["status"])

    def test_reject_missing_restart_anchor_or_zero_model_evidence(self):
        for field, value in (("pid", 1), ("processRestoreMatched", False), ("restoredAnchorDigest", "wrong"),
                             ("requestCount", 1), ("backwardChapterCrossings", 0), ("backgroundRestores", 0), ("canaryCalibrated", False)):
            with self.subTest(field=field):
                stages, boundaries, exits = self.evidence()
                stages[1][field] = value
                if field == "pid":
                    stages[1]["processStartTicks"] = stages[0]["processStartTicks"]
                with self.assertRaises(RuntimeError):
                    validate(stages, boundaries, exits, 7200, 1024)

    def test_reject_crash_anr_stall_or_resource_limit(self):
        for kind in ("crash", "anr", "force_stop", "stall", "memory", "exit_history"):
            stages, boundaries, exits = self.evidence()
            if kind == "crash": exits["crashCount"] = 1
            if kind == "anr": exits["anrCount"] = 1
            if kind == "exit_history": exits["exitHistoryComplete"] = False
            if kind == "force_stop": boundaries[0]["pidAbsent"] = False
            if kind == "stall": stages[1]["turnCount"] = 1
            if kind == "memory": stages[1]["samples"][0]["totalPssKiB"] = 2 * 1024 * 1024
            with self.subTest(kind=kind), self.assertRaises(RuntimeError):
                validate(stages, boundaries, exits, 7200, 1024)


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]], verbosity=2)
    else:
        try:
            sys.exit(main())
        except Exception as error:
            # Never forward adb/platform exception messages or raw subprocess output.
            print(json.dumps({"status": "failed", "meetsTwoHourGate": False,
                              "exceptionCategory": type(error).__name__}), file=sys.stderr)
            sys.exit(1)
