#!/usr/bin/env python3
"""Check tournament selection from the live home screen on a fresh Android AVD."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import runpy
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
FOLD = runpy.run_path(str(ROOT / "scripts/android/verify-live-fold.py"))
PKG = FOLD["PKG"]


def run(layout):
    model = "7.6in Foldable" if layout == "fold" else "pixel_5"
    dest = ROOT / "output/validation/1.0.0/stats-live" / ("home-" + layout + "-" + uuid4().hex[:8])
    dest.mkdir(parents=True)
    print(dest, flush=True)
    apk = ROOT / "output/cache/android/build/app/outputs/apk"
    packages = {PKG: apk / "debug/app-debug.apk", PKG + ".test": apk / "androidTest/debug/app-debug-androidTest.apk"}
    result = dict(model=model, sha256={k: sha256(v.read_bytes()).hexdigest() for k, v in packages.items()},
                  screens={}, passed=False)
    with FOLD["RUN"]["emulator"](dest, packages, model=model) as device:
        try:
            if layout == "fold":
                result["posture"] = FOLD["transition"](device, dest, "home", "open")
            device.guard()
            log = device.adb("shell", "am", "instrument", "-w", "-e", "class",
                             "cc.baseballmaster.scorekeeper.AllSeasonGamesTest", "-e", "isolatedSeasonAvd", "yes",
                             PKG + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=165)
            (dest / "home.log").write_text(log + "\n")
            if "OK (1 test)" not in log:
                raise RuntimeError(log[-1200:])
            for scene in ("all-games", "destination"):
                result["screens"][scene] = FOLD["pull"](device, dest, scene)
            result["passed"] = True
            print(result["screens"], flush=True)
        except Exception:
            try:
                FOLD["pull"](device, dest, "failure")
            except Exception:
                pass
            raise
        finally:
            (dest / "summary.json").write_text(json.dumps(result, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", choices=("phone", "fold", "both"), default="both")
    args = parser.parse_args()
    os.environ.setdefault("ANDROID_HOME", str(Path.home() / "Library/Android/sdk"))
    os.environ.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
    os.environ["PATH"] = os.environ["ANDROID_HOME"] + "/platform-tools:" + os.environ["PATH"]
    for device_type in ("phone", "fold") if args.device == "both" else [args.device]:
        run(device_type)
