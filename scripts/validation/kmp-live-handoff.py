#!/usr/bin/env python3
"""Exercise the prebuilt scoring app against a fresh in-memory service for every round.

python3 scripts/validation/kmp-live-handoff.py MANIFEST --group apple
python3 scripts/validation/kmp-live-handoff.py MANIFEST --group phone --group pad
python3 scripts/validation/kmp-live-handoff.py MANIFEST --group android

Without --group run all nine rounds. Only the two devices created for one group
are alive together. No build, existing device, public service or real team is used.
"""
import argparse
from contextlib import contextmanager, ExitStack
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import signal
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
APPLE = Path(__file__).with_name("verify-scheduled-scoring.py").resolve()
MODELS = {"phone": "iPhone-17-Pro", "pad": "iPad-Pro-11-inch-M5-12GB"}
PACKAGE = "cc.baseballmaster.scorekeeper.preview"
MIXED = ("default", "android-writer", "same-play")
GROUPS = {"apple": ("phone-scores", "pad-scores"), "phone": MIXED, "pad": MIXED, "android": ("second-android",)}
STANDARD = "testV314LiveScoringOnTwoSimulators"
SAME_PLAY = "testV320AndroidSamePlayHandoff"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def redact(text):
    # All credentials issued by the fixtures are token_urlsafe(32). A driver
    # timeout can echo an adb command line, including its instrumentation args.
    text = re.sub(r"(?<![\w-])[A-Za-z0-9_-]{43}(?![\w-])", "[redacted]", text)
    return re.sub(r"(?i)(Bearer\s+|(?:fixtureToken|BM314_DEVICE)[\s=:,'\"]+)[\w-]+", r"\1[redacted]", text)


def checked(command, *, timeout=90, **kwargs):
    result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            timeout=timeout, **kwargs)
    if result.returncode:
        raise RuntimeError(redact(result.stdout[-1200:]) or f"{command[0]} failed")
    return result.stdout.strip()


def apple_inputs(manifest):
    data = plistlib.loads(manifest.read_bytes())
    targets = [t for c in data.get("TestConfigurations", []) for t in c["TestTargets"]] or list(data.values())
    target = next(t for t in targets if isinstance(t, dict) and t.get("BlueprintName") == "BaseballMasterTests")
    host = Path(target["TestHostPath"].replace("__TESTROOT__", str(manifest.parent))).resolve(strict=True)
    bundle = Path(target["TestBundlePath"].replace("__TESTHOST__", str(host))
                  .replace("__TESTROOT__", str(manifest.parent))).resolve(strict=True)
    binary = host / "BaseballMaster.debug.dylib"
    if not binary.exists():
        binary = host / "BaseballMaster"
    if b"ScoringKitLiveScoring" not in binary.read_bytes():
        raise RuntimeError("The simulator host must link the regular KMP scoring engine")
    return host, {"manifest": digest(manifest), "app": digest(binary), "unit": digest(bundle / "BaseballMasterTests")}


@contextmanager
def simulator(kind, host, out):
    name = "BM-LiveHandoff-" + kind + "-" + uuid4().hex[:8]
    device = checked(["xcrun", "simctl", "create", name,
                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[kind],
                      "com.apple.CoreSimulator.SimRuntime.iOS-26-2"]).splitlines()[-1]
    try:
        log = checked(["xcrun", "simctl", "bootstatus", device, "-b"], timeout=300)
        (out / f"{kind}-boot.log").write_text(redact(log) + "\n")
        # Preinstall both hosts before either participant begins the handshake.
        checked(["xcrun", "simctl", "install", device, host], timeout=150)
        yield device
    finally:
        try:
            subprocess.run(["xcrun", "simctl", "shutdown", device], capture_output=True, timeout=90)
        finally:
            checked(["xcrun", "simctl", "delete", device])


def emulator_port():
    devices = checked(["adb", "devices"])
    for port in range(5554, 5586, 2):
        if re.search(rf"^emulator-{port}\s", devices, re.M):
            continue
        with socket.socket() as console, socket.socket() as adb:
            try:
                console.bind(("127.0.0.1", port))
                adb.bind(("127.0.0.1", port + 1))
            except OSError:
                continue
            return port
    raise RuntimeError("No free pair of emulator ports")


def stop(process, sig=signal.SIGTERM):
    if process.poll() is not None:
        return
    try:
        os.killpg(process.pid, sig)
        process.wait(timeout=20)
    except ProcessLookupError:
        process.wait()
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.wait()


class Android:
    def __init__(self, process, name, serial):
        self.process, self.name, self.serial = process, name, serial

    def adb(self, *args, timeout=30):
        return checked(["adb", "-s", self.serial, *args], timeout=timeout)

    def guard(self):
        if self.process.poll() is not None or self.adb("emu", "avd", "name", timeout=8).splitlines()[0] != self.name:
            raise RuntimeError(f"Disposable AVD ownership check failed for {self.serial}")

    def install(self, apks):
        self.guard()
        self.adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
        self.adb("shell", "svc", "wifi", "disable")
        if self.adb("shell", "settings", "get", "global", "airplane_mode_on") != "1":
            raise RuntimeError("Airplane mode not enabled")
        for package, path in apks.items():
            self.guard()
            self.adb("install", "-t", "-r", path, timeout=150)
            installed = self.adb("shell", "pm", "path", package).splitlines()[0].removeprefix("package:")
            if self.adb("shell", "sha256sum", installed).split()[0] != digest(path):
                raise RuntimeError(f"Installed APK mismatch for {package}")

    def reset(self):
        for package in (PACKAGE, PACKAGE + ".test"):
            self.guard()
            self.adb("shell", "am", "force-stop", package)
            self.guard()
            if self.adb("shell", "pm", "clear", package) != "Success":
                raise RuntimeError(f"Cannot reset test package {package}")
        self.guard()


@contextmanager
def emulator(out, apks, model="pixel_5", system="system-images;android-31;default;arm64-v8a"):
    sdk = Path(os.environ["ANDROID_HOME"])
    manager = sorted((sdk / "cmdline-tools").glob("*/bin/avdmanager"))[-1]
    port = emulator_port()
    name = "bm-handoff-" + uuid4().hex[:10]
    with TemporaryDirectory(prefix="avd-", dir=out) as home, (out / f"avd-{port}.log").open("w") as log:
        env = dict(os.environ, ANDROID_AVD_HOME=home)
        checked([manager, "create", "avd", "-n", name, "-k", system, "-d", model], input="no\n", env=env)
        process = subprocess.Popen([sdk / "emulator/emulator", "-avd", name, "-port", str(port),
                                    "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot",
                                    "-memory", "2048", "-cores", "2", "-gpu", "swiftshader"],
                                   env=env, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                                   start_new_session=True)
        try:
            device = Android(process, name, f"emulator-{port}")
            deadline = time.monotonic() + 240
            while time.monotonic() < deadline and process.poll() is None:
                try:
                    if device.adb("shell", "getprop", "sys.boot_completed", timeout=5) == "1":
                        break
                except (RuntimeError, subprocess.TimeoutExpired):
                    pass
                time.sleep(1)
            else:
                raise RuntimeError(f"AVD failed to boot, see {log.name}")
            device.install(apks)
            yield device
        finally:
            stop(process)


def drive(argv, raw, dest):
    # Neither driver receives --production. Keep ephemeral manifests and
    # xcresults (which may embed test credentials) out of the retained logs.
    proc = subprocess.Popen([sys.executable, "-B", *argv, "--output-dir", raw], cwd=ROOT,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, start_new_session=True)
    try:
        text, _ = proc.communicate(timeout=480)
    finally:
        stop(proc, signal.SIGINT)
    (dest / "driver.log").write_text(redact(text))
    return proc.returncode


def exercise(group, case, inputs, ios_out, android_out):
    manifest, driver, apple, robots = inputs
    if group == "apple":
        scorer = case.split("-")[0]
        lineup = "pad" if scorer == "phone" else "phone"
        argv = [APPLE, manifest, apple[lineup], apple[scorer], "--handoff"]
        logs = {"lineup": ios_out, "scorer": ios_out}
    else:
        for device in robots:
            device.reset()
        argv = [driver, manifest, apple.get(group, "unused"), robots[0].serial]
        if group == "android":
            argv += ["--second-android", robots[1].serial]
            logs = {"lineup": android_out, "writer": android_out}
        else:
            if case != "default":
                argv += ["--" + case]
            logs = {"ios": ios_out, "android": android_out}
    for dest in set(logs.values()):
        dest.mkdir(parents=True)
    dest = next(iter(logs.values()))
    with TemporaryDirectory(dir=dest, prefix=".private-") as tmp:
        raw = Path(tmp) / "results"
        code = drive(argv, raw, dest)
        results = {}
        for role, folder in logs.items():
            path = raw / f"{role}.log"
            log = redact(path.read_text(errors="replace")) if path.is_file() else ""
            (folder / path.name).write_text(log)
            if folder == ios_out:
                method = SAME_PLAY if case == "same-play" else STANDARD
                passed = f"{method}]' passed" in log and "TEST EXECUTE SUCCEEDED" in log
                if group == "apple":
                    passed = passed and "BM330_HANDOFF_OK" in log
                elif case == "same-play":
                    passed = passed and "BM330_MIXED_OK" in log
            else:
                passed = "OK (1 test)" in log and "FAILURES!!!" not in log
            results[role] = passed
        return {"passed": code == 0 and all(results.values()), "driverExit": code, "participants": results}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("manifest", type=Path, help="Prebuilt BaseballMasterTests arm64 simulator xctestrun")
    parser.add_argument("--android-root", type=Path, default=ROOT.parent / "baseball-scorekeeper-android")
    parser.add_argument("--group", action="append", choices=GROUPS, help="Repeat to select more than one device pair")
    parser.add_argument("--round", action="append", choices=sorted({c for cases in GROUPS.values() for c in cases}),
                        help="Limit selected groups to these rounds")
    parser.add_argument("--dry-run", action="store_true", help="Show the plan without starting devices or services")
    args = parser.parse_args()
    plan = {g: [c for c in GROUPS[g] if not args.round or c in args.round] for g in args.group or GROUPS}
    plan = {g: cases for g, cases in plan.items() if cases}
    if not plan:
        parser.error("No matching rounds")
    if args.dry_run:
        print(json.dumps(plan, indent=2))
        return
    os.umask(0o077)
    for key in ("BM_PRODUCTION_ACCEPTANCE", "BM314_PUBLIC", "BM314_DEVICE", "BM320_SAMEPLAY", "BM330_TRANSFER"):
        os.environ.pop(key, None)
    os.environ["NO_PROXY"] = os.environ["no_proxy"] = "127.0.0.1,localhost,::1"
    manifest = args.manifest.resolve(strict=True)
    android_root = args.android_root.resolve()
    stamp = time.strftime("%Y%m%d-%H%M%S-") + uuid4().hex[:6]
    ios_dir = ROOT / "output/validation/3.3.0/kmp-live/handoff" / stamp
    android_dir = android_root / "output/validation/1.0.0/kmp-live/handoff" / stamp
    summary = {"id": stamp, "service": "loopback", "plan": plan, "rounds": []}
    destinations = []
    driver = android_root / "scripts/android/verify-scheduled-lineup.py"
    if set(plan) - {"android"}:
        host, summary["apple"] = apple_inputs(manifest)
        destinations.append(ios_dir)
    if set(plan) - {"apple"}:
        if "--output-dir" not in driver.read_text():
            parser.error("Update the Android loopback driver to support --output-dir")
        apk = android_root / "output/cache/android/build/app/outputs/apk"
        apks = {PACKAGE: apk / "debug/app-debug.apk", PACKAGE + ".test": apk / "androidTest/debug/app-debug-androidTest.apk"}
        summary["android"] = {pkg: digest(path) for pkg, path in apks.items()}
        os.environ.setdefault("ANDROID_HOME", os.environ.get("ANDROID_SDK_ROOT", str(Path.home() / "Library/Android/sdk")))
        os.environ.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
        os.environ["PATH"] = os.environ["ANDROID_HOME"] + "/platform-tools:" + os.environ["PATH"]
        destinations.append(android_dir)

    def save():
        for root in destinations:
            pending = root / "summary.tmp"
            pending.write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n")
            pending.replace(root / "summary.json")

    for root in destinations:
        root.mkdir(parents=True)
        print(root, flush=True)
    save()
    for group, cases in plan.items():
        ios, android = ios_dir / group, android_dir / group
        apple, robots = {}, []
        print("Starting", group, flush=True)
        try:
            with ExitStack() as stack:
                if group != "android":
                    ios.mkdir()
                    for model in MODELS if group == "apple" else [group]:
                        apple[model] = stack.enter_context(simulator(model, host, ios))
                if group != "apple":
                    android.mkdir()
                    for _ in range(2 if group == "android" else 1):
                        robots.append(stack.enter_context(emulator(android, apks)))
                for case in cases:
                    start = time.monotonic()
                    print(group, case, flush=True)
                    try:
                        result = exercise(group, case, (manifest, driver, apple, robots), ios / case, android / case)
                    except Exception as error:
                        result = {"passed": False, "error": redact(str(error))}
                    result.update(group=group, case=case, seconds=round(time.monotonic() - start, 1))
                    summary["rounds"].append(result)
                    save()
                    print(json.dumps(result, ensure_ascii=False), flush=True)
        except BaseException as error:
            summary.update(passed=False, interruptedGroup=group, error=redact(str(error)))
            save()
            raise
    summary["passed"] = all(row["passed"] for row in summary["rounds"])
    save()
    return 0 if summary["passed"] else 1


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    sys.exit(main())
