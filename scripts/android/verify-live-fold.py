#!/usr/bin/env python3
"""Score on a disposable Android foldable, requiring physical hinge and app receipts."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import runpy
import struct
import subprocess
import time
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
RUN = runpy.run_path(str(ROOT / "scripts/validation/kmp-live-handoff.py"))
PKG = RUN["PACKAGE"]
POSTURES = {
    "open": ("OPENED", ["unfold"], 180),
    "half": ("HALF_OPENED", ["posture", "2"], 90),
    "closed": ("CLOSED", ["fold"], 0),
}


def transition(device, dest, stage, mode):
    expected, command, degrees = POSTURES[mode]
    device.guard()
    device.adb("emu", *command)
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        time.sleep(.7)
        # On API 31 the state is printed even when the optional argument is absent.
        raw = subprocess.run(["adb", "-s", device.serial, "shell", "cmd", "device_state", "state"],
                             text=True, capture_output=True, timeout=10).stdout
        hinge = device.adb("emu", "sensor", "get", "hinge-angle0")
        (dest / (stage + "-state.txt")).write_text(raw + "\n" + hinge + "\n")
        angle = re.search(r"hinge-angle0\s*=\s*([\d.]+)", hinge)
        if (angle and abs(float(angle.group(1)) - degrees) <= 30 and
                re.search(r"Committed state:.*?name='" + expected + "'", raw)):
            device.adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
            device.adb("shell", "wm", "dismiss-keyguard")
            time.sleep(1.5)
            print(stage, expected, angle.group(1), flush=True)
            return dict(posture=expected, angle=float(angle.group(1)))
    raise RuntimeError("Unconfirmed fold on " + stage + ", inspect the device state receipt")


def pull(device, dest, scene):
    for ext in ("png", "xml") if scene != "decision" else ("png",):
        name = scene + "." + ext
        data = subprocess.check_output(["adb", "-s", device.serial, "exec-out", "run-as", PKG,
                                        "cat", "cache/live-" + name], timeout=20)
        if ext == "png":
            if not data.startswith(b"\x89PNG\r\n\x1a\n"):
                raise RuntimeError("Missing " + scene)
            width, height = struct.unpack(">II", data[16:24])
        elif b"<hierarchy" not in data:
            raise RuntimeError("Missing hierarchy " + scene)
        (dest / name).write_bytes(data)
    return [width, height]


def score(device, dest, case, stages, receipts):
    log = dest / (case + ".log")
    runner = PKG + ".test/androidx.test.runner.AndroidJUnitRunner"
    with log.open("w") as stream:
        proc = subprocess.Popen(["adb", "-s", device.serial, "shell", "am", "instrument", "-w",
                                 "-e", "class", "cc.baseballmaster.scorekeeper.LiveScoringFlowTest#" + case,
                                 "-e", "isolatedLiveAvd", "yes", "-e", "liveFold", "yes", runner],
                                stdout=stream, stderr=subprocess.STDOUT)
        try:
            for name, mode in stages:
                deadline = time.monotonic() + 110
                while proc.poll() is None and time.monotonic() < deadline:
                    request = subprocess.run(["adb", "-s", device.serial, "shell", "run-as", PKG,
                                              "cat", "cache/live-request"], capture_output=True, text=True, timeout=10)
                    if request.stdout.strip() == name:
                        receipts[name] = transition(device, dest, name, mode)
                        device.adb("shell", "run-as", PKG, "touch", "cache/live-" + name + "-ok")
                        break
                    time.sleep(.5)
                else:
                    raise RuntimeError("Missing request for " + name + ", see " + str(log))
            if proc.wait(timeout=120) != 0 or "OK (1 test)" not in log.read_text():
                raise RuntimeError("UI test failed, see " + str(log))
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", default="7.6in Foldable")
    args = parser.parse_args()
    os.environ.setdefault("ANDROID_HOME", str(Path.home() / "Library/Android/sdk"))
    os.environ.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
    os.environ["PATH"] = os.environ["ANDROID_HOME"] + "/platform-tools:" + os.environ["PATH"]
    dest = ROOT / "output/validation/1.0.0/kmp-live/fold" / uuid4().hex[:8]
    dest.mkdir(parents=True)
    print(dest, flush=True)
    apk = ROOT / "output/cache/android/build/app/outputs/apk"
    packages = {PKG: apk / "debug/app-debug.apk", PKG + ".test": apk / "androidTest/debug/app-debug-androidTest.apk"}
    receipts = {}
    result = dict(model=args.model, sha256={k: sha256(v.read_bytes()).hexdigest() for k, v in packages.items()},
                  postures=receipts, passed=False)
    with RUN["emulator"](dest, packages, model=args.model) as device:
        try:
            result["api"] = device.adb("shell", "getprop", "ro.build.version.sdk")
            receipts["ready"] = transition(device, dest, "ready", "open")
            score(device, dest, "scoreWalkUndoRedoAndWildPitch",
                  [("half-open", "half"), ("folded", "closed"), ("unfolded", "open"),
                   ("folded-again", "closed")], receipts)
            device.guard()
            device.adb("shell", "am", "force-stop", PKG)
            score(device, dest, "continueAfterProcessRestart", [("unfolded-after-restart", "open")], receipts)
            sizes = {k: pull(device, dest, k) for k in list(receipts) +
                     ["walk", "undo", "redo", "decision", "wild", "reopened", "next"]}
            result["screens"] = sizes
            if not (sizes["ready"] == sizes["unfolded"] == sizes["next"] and
                    sizes["folded"] == sizes["walk"] == sizes["reopened"] and
                    sizes["folded"][0] < sizes["ready"][0]):
                raise RuntimeError("Expected actual outer/inner display transition")
            result["passed"] = True
            print(sizes, flush=True)
        except Exception:
            try:
                pull(device, dest, "failure")
            except Exception:
                pass
            raise
        finally:
            (dest / "summary.json").write_text(json.dumps(result, indent=2) + "\n")
            (dest / "device.log").write_text(device.adb("logcat", "-d", "-s", "BMLive:I") + "\n")


if __name__ == "__main__":
    main()
