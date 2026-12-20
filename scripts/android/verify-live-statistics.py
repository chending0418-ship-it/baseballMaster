#!/usr/bin/env python3
"""Verify shared statistics and tournament edits on disposable phone and foldable AVDs."""
import argparse
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import time
from contextlib import ExitStack
from tempfile import TemporaryDirectory
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
FOLD = runpy.run_path(str(ROOT / "scripts/android/verify-live-fold.py"))
PKG = FOLD["PKG"]
SCENES = ("filter", "cup", "tournament", "player", "team-cups", "reopened")


def exercise(device, dest, layout, case, scenes, receipts):
    log = dest / (case + ".log")
    runner = PKG + ".test/androidx.test.runner.AndroidJUnitRunner"
    device.guard()
    with log.open("w") as stream:
        proc = subprocess.Popen(["adb", "-s", device.serial, "shell", "am", "instrument", "-w",
                                 "-e", "class", "cc.baseballmaster.scorekeeper.SeasonLiveFlowTest#" + case,
                                 "-e", "isolatedSeasonAvd", "yes", "-e", "seasonLayout", layout, runner],
                                stdout=stream, stderr=subprocess.STDOUT)
        try:
            for scene in scenes if layout == "fold" else ():
                for action, mode in (("close", "closed"), ("open", "open")):
                    name = action + "-" + scene
                    deadline = time.monotonic() + 150
                    while proc.poll() is None and time.monotonic() < deadline:
                        request = subprocess.run(["adb", "-s", device.serial, "shell", "run-as", PKG,
                                                  "cat", "cache/live-request"], capture_output=True,
                                                 text=True, timeout=10)
                        if request.stdout.strip() == name:
                            receipts[name] = FOLD["transition"](device, dest, name, mode)
                            device.adb("shell", "run-as", PKG, "touch", "cache/live-" + name + "-ok")
                            break
                        time.sleep(.6)
                    else:
                        raise RuntimeError("Missing request for " + name + ", see " + str(log))
            if proc.wait(timeout=200) != 0 or "OK (1 test)" not in log.read_text():
                raise RuntimeError("UI test failed, see " + str(log))
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)


def run(layout, many_cups=False):
    model = "7.6in Foldable" if layout == "fold" else "pixel_5"
    dest = ROOT / "output/validation/1.0.0/stats-live" / (layout + "-" + uuid4().hex[:8])
    dest.mkdir(parents=True)
    print(dest, flush=True)
    apk = ROOT / "output/cache/android/build/app/outputs/apk"
    packages = {PKG: apk / "debug/app-debug.apk", PKG + ".test": apk / "androidTest/debug/app-debug-androidTest.apk"}
    sizes = {}
    postures = {}
    result = dict(model=model, sha256={}, postures=postures, screens=sizes, passed=False,
                  load_before=os.getloadavg())
    with ExitStack() as stack:
        # Keep the pair stable while the emulator boots, even if Gradle starts another build.
        work = Path(stack.enter_context(TemporaryDirectory(prefix="apks-", dir=dest)))
        packages = {key: shutil.copy2(path, work / path.name) for key, path in packages.items()}
        device = stack.enter_context(FOLD["RUN"]["emulator"](dest, packages, model=model))
        try:
            result["api"] = device.adb("shell", "getprop", "ro.build.version.sdk")
            # Read the installed packages after the driver's offline install and digest checks.
            for package in packages:
                path = device.adb("shell", "pm", "path", package).splitlines()[0].removeprefix("package:")
                result["sha256"][package] = device.adb("shell", "sha256sum", path).split()[0]
            if layout == "fold":
                postures["ready"] = FOLD["transition"](device, dest, "ready", "open")
            if many_cups:
                exercise(device, dest, layout, "manyCupsAndMergePreview", (), postures)
                for scene in ("many-closed", "many-open", "many-end", "many-chosen", "target-preview"):
                    sizes[scene] = FOLD["pull"](device, dest, scene)
                result["passed"] = True
                print(sizes, flush=True)
                return
            exercise(device, dest, layout, "statisticsAndTournaments", SCENES[:-1], postures)
            device.guard()
            device.adb("shell", "am", "force-stop", PKG)
            exercise(device, dest, layout, "reopenAfterProcessStop", SCENES[-1:], postures)
            prefix = "fold-open-" if layout == "fold" else "android-"
            for scene in (*SCENES, "teams", "day", "contacts", "transfer", "other-team-created", "team-switched",
                          "cup-menu", "merge-team", "merge-player"):
                sizes[prefix + scene] = FOLD["pull"](device, dest, prefix + scene)
            if layout == "fold":
                for scene in SCENES:
                    outer = "fold-cover-" + scene
                    sizes[outer] = FOLD["pull"](device, dest, outer)
                    if sizes[outer][0] >= sizes[prefix + scene][0]:
                        raise RuntimeError("Expected outer/inner display transition: " + scene)
            for kind in ("team", "player"):
                data = subprocess.check_output(["adb", "-s", device.serial, "exec-out", "run-as", PKG,
                                                "cat", "cache/live-" + kind + ".pdf"], timeout=20)
                if not data.startswith(b"%PDF-"):
                    raise RuntimeError("Missing " + kind + " report")
                (dest / (prefix + kind + ".pdf")).write_bytes(data)
            result["passed"] = True
            print(sizes, flush=True)
        except Exception:
            try:
                FOLD["pull"](device, dest, "failure")
            except Exception:
                pass
            try:
                device.guard()
                (dest / "input-dispatch.txt").write_text(device.adb("shell", "dumpsys", "activity", "lastanr") + "\n")
            except Exception:
                pass
            raise
        finally:
            result["load_after"] = os.getloadavg()
            (dest / "summary.json").write_text(json.dumps(result, indent=2) + "\n")
            (dest / "device.log").write_text(device.adb("logcat", "-d", "-s", "BMSeason:I", "AndroidRuntime:E") + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", choices=["phone", "fold", "both"], default="both")
    parser.add_argument("--many-cups", action="store_true", help="Scroll 24 tournaments and verify the merge preview target")
    args = parser.parse_args()
    os.environ.setdefault("ANDROID_HOME", str(Path.home() / "Library/Android/sdk"))
    os.environ.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
    os.environ["PATH"] = os.environ["ANDROID_HOME"] + "/platform-tools:" + os.environ["PATH"]
    for layout in ("phone", "fold") if args.device == "both" else [args.device]:
        run(layout, args.many_cups)


if __name__ == "__main__":
    main()
