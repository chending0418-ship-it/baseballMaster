#!/usr/bin/env python3
"""Short, offline Android Room regression measurement on an isolated API 31 AVD.

    python3 scripts/android/benchmark-live-scoring.py prepare
    python3 scripts/android/benchmark-live-scoring.py run <printed-folder>
    python3 scripts/android/benchmark-live-scoring.py report <same-folder>

Prepare builds the two committed versions outside ordinary APK directories.
Run installs a single shared test APK and alternates app revisions ABBA / BAAB.
No private data, shared emulator or physical device is used.

The production repository writes a pitch and undo to Room. Reopening measures
Room open, read and decode after closing the previous connection, with the app
process still alive. History.draft replays all 27 commands. History.preview
checks a missed pitching change immediately before an existing lineup edit.
raw-ms.csv includes each warmup (iteration <= 0). Only the 48 positive samples
per version enter the median and nearest-rank p95. No outliers are removed.
"""
import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import shutil
import statistics
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "output/validation/1.0.0/android-latency"
PROBE = ROOT / "scripts/android/benchmark/RepositoryLatencyTest.kt"
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
BASELINE = "d05ccb49b6a8779c78231f83da748d38f5f5424a"
APP = "cc.baseballmaster.scorekeeper.preview"
IMAGE = "system-images;android-31;default;arm64-v8a"
SEQUENCE = ("baseline", "candidate", "candidate", "baseline",
            "candidate", "baseline", "baseline", "candidate")
METRICS = ("pitch", "reopen", "replay", "preview", "undo")


def capture(*args, **kwargs):
    return subprocess.check_output(args, text=True, **kwargs).strip()


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n")


def prepare(candidate, baseline):
    OUTPUT.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="run-", dir=OUTPUT))
    print(out, flush=True)
    versions = {label: capture("git", "rev-parse", "--verify", "--end-of-options", ref + "^{commit}", cwd=ROOT)
                for label, ref in (("baseline", baseline), ("candidate", candidate))}
    # Archive committed sources. The instrumentation file only goes into the disposable copy.
    env = dict(os.environ, GRADLE_USER_HOME=os.environ.get(
        "GRADLE_USER_HOME", str(ROOT / "output/cache/android/gradle-user")))
    with tempfile.TemporaryDirectory(dir=out, prefix="prepare-") as staging:
        for label, version in versions.items():
            folder = Path(staging) / label
            folder.mkdir()
            files = ["android", "scripts/android/gradle.sh", "shared/scoring-engine/src/commonMain",
                     "shared/scoring-engine/src/jvmMain", "contracts/statistics-c/season.json"]
            tasks = [":app:assembleDebug"]
            if label == "candidate":
                tasks.append(":app:assembleDebugAndroidTest")
            archive = Path(staging) / "source.tar"
            subprocess.run(["git", "archive", "-o", archive, version, "--", *files], cwd=ROOT, check=True)
            subprocess.run(["tar", "-xf", archive], cwd=folder, check=True)
            if label == "candidate":
                target = folder / "android/app/src/androidTest/java/cc/baseballmaster/scorekeeper"
                shutil.copy2(PROBE, target / PROBE.name)
            with (out / (label + ".log")).open("w") as stream:
                subprocess.run(["scripts/android/gradle.sh", "--offline", "--max-workers=1",
                                "--console", "plain", *tasks], cwd=folder, env=env, check=True,
                               stdout=stream, stderr=subprocess.STDOUT, timeout=600)
            apk = folder / "output/cache/android/build/app/outputs/apk"
            shutil.copy2(apk / "debug/app-debug.apk", out / (label + ".apk"))
            if label == "candidate":
                shutil.copy2(apk / "androidTest/debug/app-debug-androidTest.apk", out / "probe.apk")
    meta = {"versions": versions, "apks": {f.name: sha(f) for f in sorted(out.glob("*.apk"))},
            "probe": sha(PROBE), "sequence": SEQUENCE, "image": IMAGE, "cores": 2, "memory_mb": 2048,
            "warmup_per_group": 8, "measured_per_group": 12}
    write_json(out / "build.json", meta)
    print(json.dumps(meta, indent=2))


def run(out, model):
    build = json.loads((out / "build.json").read_text())
    require(build["probe"] == sha(PROBE) and list(SEQUENCE) == build["sequence"], "Changed probe or sequence")
    for name in ("baseline.apk", "candidate.apk", "probe.apk"):
        require(sha(out / name) == build["apks"][name], f"Changed {name}")
    require(not (out / "device.json").exists(), "Use a fresh output folder for each device run")
    port = 5586
    serial = f"emulator-{port}"
    adb = SDK / "platform-tools/adb"
    require(serial not in capture(adb, "devices"), f"{serial} is in use")
    manager = sorted((SDK / "cmdline-tools").glob("*/bin/avdmanager"))[-1]
    avd = f"ScoreLatency-{os.getpid()}"
    env = dict(os.environ, JAVA_HOME=os.environ.get(
        "JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
    with tempfile.TemporaryDirectory(dir=out, prefix="avd-") as directory, (out / "emulator.log").open("w") as log:
        env["ANDROID_AVD_HOME"] = directory
        subprocess.run([manager, "create", "avd", "-n", avd, "-k", IMAGE, "-d", model],
                       input="no\n", text=True, check=True, env=env, stdout=log, stderr=log)
        emulator = subprocess.Popen([SDK / "emulator/emulator", "-avd", avd, "-port", str(port),
            "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot", "-cores", "2",
            "-memory", "2048", "-gpu", "swiftshader"], env=env, stdout=log, stderr=log)
        try:
            def device(*args, timeout=60):
                require(emulator.poll() is None, "Test emulator exited")
                return capture(adb, "-s", serial, *args, timeout=timeout)

            def isolated():
                require(device("emu", "avd", "name").splitlines()[0].strip() == avd, "Unexpected device")

            for _ in range(120):
                try:
                    if device("shell", "getprop", "sys.boot_completed", timeout=5) == "1":
                        break
                except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                    pass
                time.sleep(1)
            isolated()
            require(device("shell", "getprop", "sys.boot_completed") == "1", "Test emulator failed to boot")
            device("shell", "cmd", "connectivity", "airplane-mode", "enable")
            device("shell", "svc", "wifi", "disable")
            require(device("shell", "settings", "get", "global", "airplane_mode_on") == "1", "Not offline")
            props = {key: device("shell", "getprop", key) for key in (
                "ro.build.fingerprint", "ro.product.cpu.abi", "ro.build.version.sdk")}
            require(props["ro.build.version.sdk"] == "31" and props["ro.product.cpu.abi"] == "arm64-v8a", props)
            write_json(out / "device.json", dict(properties=props, model=model, size=device("shell", "wm", "size"), host=platform.machine(),
                                                 system=platform.platform(), script_sha256=sha(Path(__file__)),
                                                 emulator=capture(SDK / "emulator/emulator", "-version")))
            # Avoid benchmarking the initial boot's background compilation.
            time.sleep(10)
            for group, label in enumerate(SEQUENCE, 1):
                isolated()
                prefix = f"{group}-{label}"
                print(prefix, flush=True)
                with (out / (prefix + ".log")).open("w") as stream:
                    for package, filename in ((APP, label + ".apk"), (APP + ".test", "probe.apk")):
                        result = device("install", "-t", str(out / filename))
                        require("Success" in result, result)
                        path = device("shell", "pm", "path", package).splitlines()[0].removeprefix("package:")
                        installed = device("shell", "sha256sum", path).split()[0]
                        require(installed == build["apks"][filename], f"Wrong installed {filename}")
                        print(package, installed, file=stream)
                    print(capture("uptime"), file=stream)
                    result = device("shell", "am", "instrument", "-w", "-e", "isolatedBenchmarkGroup", str(group),
                                    "-e", "class", "cc.baseballmaster.scorekeeper.RepositoryLatencyTest",
                                    APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=130)
                    print(result, capture("uptime"), file=stream)
                    require("OK (1 test)" in result, result)
                    csv_data = device("exec-out", "run-as", APP, "cat", f"cache/repository-latency-{group}.csv")
                    (out / (prefix + ".csv")).write_text(csv_data + "\n")
                    isolated()
                    for package in (APP + ".test", APP):
                        require("Success" in device("uninstall", package), f"Failed to uninstall {package}")
        finally:
            if emulator.poll() is None:
                emulator.terminate()
                try:
                    emulator.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    emulator.kill()
                    emulator.wait(timeout=10)
    report(out)


def report(out):
    samples = []
    for group, label in enumerate(SEQUENCE, 1):
        with (out / f"{group}-{label}.csv").open() as stream:
            rows = list(csv.DictReader(stream))
        require([int(row["iteration"]) for row in rows] == list(range(-7, 13)), f"Incomplete group {group}")
        for row in rows:
            values = {metric: int(row[metric + "_ns"]) / 1_000_000 for metric in METRICS}
            require(all(ms > 0 for ms in values.values()), f"Invalid timing in {group}")
            samples.append(dict(group=group, version=label, iteration=int(row["iteration"]), **values))
    with (out / "raw-ms.csv").open("w") as stream:
        writer = csv.DictWriter(stream, fieldnames=samples[0])
        writer.writeheader()
        writer.writerows(samples)
    summary = {}
    for label in ("baseline", "candidate"):
        selected = [row for row in samples if row["iteration"] > 0 and row["version"] == label]
        require(len(selected) == 48, f"Incomplete {label}")
        summary[label] = {"n": len(selected)}
        for metric in METRICS:
            times = sorted(row[metric] for row in selected)
            medians = [statistics.median(row[metric] for row in selected if row["group"] == group)
                       for group, variant in enumerate(SEQUENCE, 1) if variant == label]
            summary[label][metric] = dict(p50=statistics.median(times), p95=times[math.ceil(len(times) * .95) - 1],
                                          group_medians=medians)
    summary["percent_change"] = {metric: {
        key: 100 * (summary["candidate"][metric][key] / summary["baseline"][metric][key] - 1)
        for key in ("p50", "p95")} for metric in METRICS}
    write_json(out / "summary-ms.json", summary)
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prep = commands.add_parser("prepare")
    prep.add_argument("--candidate", default="HEAD")
    prep.add_argument("--baseline", default=BASELINE)
    for command in ("run", "report"):
        sub = commands.add_parser(command)
        sub.add_argument("output", type=Path)
        if command == "run":
            sub.add_argument("--model", choices=["pixel_5", "7.6in Foldable"], default="pixel_5")
    args = parser.parse_args()
    if args.command == "prepare":
        prepare(args.candidate, args.baseline)
    else:
        destination = args.output.resolve()
        require(destination.parent == OUTPUT.resolve() and destination.name.startswith("run-"), "Invalid benchmark output")
        if args.command == "run":
            run(destination, args.model)
        else:
            report(destination)
